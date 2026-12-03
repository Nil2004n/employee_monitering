-- Phase 3b increments D, E, F: private screenshot timeline and object access, log findings, app/domain activity and the app-category rating.
-- PREPARED LOCALLY, NOT APPLIED (needs its own approval and its own hosted-verification packet). Depends on 20261205000000_monitoring_sessions.sql.
-- ONE caller rule for all of it (mon_session_access / mon_can_read): an employee reads their own; a manager reads records of THEIR workspace for current members; nobody else.
-- FAIL CLOSED ON ATTRIBUTION: these tables carry their own tenant, workspace and employee columns; a row is shown ONLY if every one of them equals the session's.
-- A row with a missing or different binding is excluded and counted (`excluded`), never shown, and never grants access to anything else.
-- Read-only SECURITY DEFINER functions with an empty search_path, except ONE added policy on storage.objects (the object read rule below). No table privilege is added.

-- ---------------------------------------------------------------------------------------------------------------
-- Screenshots. Metadata and the image bytes are authorized SEPARATELY: the list never contains a storage path; the path is returned only by
-- mon_screenshot_ref after the same check; and the bytes sit behind a storage policy that re-runs the check on the object name itself.
-- A screenshot row counts only if (1) its tenant, workspace and employee equal the session's AND (2) its object path is exactly where the owner's agent stores it:
-- <owner auth id>/<session id>/<screenshot id>.<ext>. (2) matters because an employee may insert their own screenshot rows with ANY object_path: without it, a row
-- pointing at someone else's object would make that object readable through the rule below.
create or replace function public.mon_shot_attributed(sc public.screenshots, s public.work_sessions) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce(sc.session_id = s.id and sc.employee_id = s.employee_id and sc.workspace_id = s.workspace_id and sc.tenant_id = s.tenant_id, false)
     and exists (select 1 from public.employees e where e.id = s.employee_id and e.auth_user_id is not null
                 and sc.object_path like e.auth_user_id::text || '/' || sc.session_id::text || '/' || sc.id::text || '.%')
$$;

create or replace function public.mon_screenshots(p_session uuid, p_limit int default 24, p_before timestamptz default null) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; items jsonb; excl int; n int;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 48 then raise exception 'limit must be between 1 and 48' using errcode = '22023'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int into excl from public.screenshots sc
   where sc.session_id = p_session and not public.mon_shot_attributed(sc, s);
  select coalesce(jsonb_agg(jsonb_build_object('id', q.id, 'at', q.at, 'width_px', q.width_px, 'height_px', q.height_px, 'bytes', q.bytes, 'mime_type', q.mime_type,
                                               'upload_state', q.upload_state, 'received_at', q.created_at) order by q.at desc), '[]'::jsonb), count(*)::int
    into items, n from (select sc.* from public.screenshots sc
                        where sc.session_id = p_session and public.mon_shot_attributed(sc, s)
                          and (p_before is null or sc.at < p_before) order by sc.at desc limit p_limit + 1) q;
  return jsonb_build_object('items', (select coalesce(jsonb_agg(e), '[]'::jsonb) from (select e from jsonb_array_elements(items) with ordinality t(e, o) where o <= p_limit order by o) z),
                            'more', n > p_limit, 'excluded_unattributed', excl, 'is_own', a.is_own);
end $$;

-- The storage path of ONE screenshot, only for a caller who may read it (attribution checked again).
create or replace function public.mon_screenshot_ref(p_screenshot uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare sc public.screenshots; s public.work_sessions;
begin
  select * into sc from public.screenshots where id = p_screenshot;
  if not found then raise exception 'no access to this image' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = sc.session_id;
  if not found or not public.mon_shot_attributed(sc, s)
     or not exists (select 1 from public.mon_session_access(sc.session_id)) then raise exception 'no access to this image' using errcode = '42501'; end if;
  return jsonb_build_object('object_path', sc.object_path, 'mime_type', coalesce(sc.mime_type, 'image/jpeg'), 'at', sc.at, 'width_px', sc.width_px, 'height_px', sc.height_px);
end $$;

-- The object rule behind Storage: may the caller read the object with this NAME? (also true for the owner's own folder through the existing policy)
create or replace function public.mon_can_read_object(p_name text) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.screenshots sc join public.work_sessions s on s.id = sc.session_id
    where sc.object_path = p_name
      and public.mon_shot_attributed(sc, s)
      and public.mon_can_read(s.workspace_id, s.employee_id))
$$;
-- storage.objects is the table Storage itself consults: one extra permissive SELECT rule on the private `evidence` bucket (the bucket stays private).
drop policy if exists evidence_workspace_read on storage.objects;
create policy evidence_workspace_read on storage.objects for select to authenticated
  using (bucket_id = 'evidence' and public.mon_can_read_object(name));

-- ---------------------------------------------------------------------------------------------------------------
-- Log findings (analysis windows and findings): what was observed, what is inferred, how complete the observation was.
create or replace function public.mon_findings(p_session uuid, p_limit int default 50) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; win jsonb; fnd jsonb; nf int; nw int; ex_w int; ex_f int;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int into ex_w from public.analysis_windows w where w.session_id = p_session
     and not coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false);
  select count(*)::int into ex_f from public.analysis_findings f where f.session_id = p_session
     and not coalesce(f.employee_id = s.employee_id and f.workspace_id = s.workspace_id and f.tenant_id = s.tenant_id, false);
  select count(*)::int, jsonb_build_object('window_count', count(*), 'partial_windows', count(*) filter (where w.partial),
         'observed_ms', coalesce(sum(nullif(w.coverage ->> 'observed_ms', '')::numeric), 0)::bigint, 'window_ms', coalesce(sum(nullif(w.coverage ->> 'window_ms', '')::numeric), 0)::bigint,
         'coverage_avg', round(avg(nullif(w.coverage ->> 'ratio', '')::numeric), 3), 'coverage_min', min(nullif(w.coverage ->> 'ratio', '')::numeric),
         'complete_windows', count(*) filter (where (w.coverage ->> 'complete') = 'true'), 'analysis_versions', coalesce(jsonb_agg(distinct w.analysis_version), '[]'::jsonb),
         'first_window', min(w.window_start), 'last_window', max(w.window_end), 'received_at', min(w.created_at))
    into nw, win from public.analysis_windows w
   where w.session_id = p_session and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false);
  win := win || jsonb_build_object('sources', coalesce((select jsonb_object_agg(k.src, k.states) from (
        select e.key as src, jsonb_object_agg(e.st, e.c) as states from (
          select x.key, (x.value ->> 'state') as st, count(*) as c from public.analysis_windows w, jsonb_each(case when jsonb_typeof(w.coverage -> 'sources') = 'object' then w.coverage -> 'sources' else '{}'::jsonb end) x
          where w.session_id = p_session and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false) group by 1, 2) e(key, st, c)
        group by e.key) k(src, states)), '{}'::jsonb));
  select coalesce(jsonb_agg(jsonb_build_object('rule_id', f.rule_id, 'kind', f.kind, 'dimension', f.dimension, 'severity', f.severity, 'identifier', f.identifier,
           'window_start', f.window_start, 'window_end', f.window_end, 'evidence_quality', f.evidence_quality, 'evidence', f.evidence, 'coverage', f.coverage,
           'explanation', f.explanation, 'limitations', f.limitations, 'received_at', f.created_at) order by f.window_start desc, f.rule_id), '[]'::jsonb), count(*)::int
    into fnd, nf from (select ff.* from public.analysis_findings ff join public.analysis_windows w on w.id = ff.window_id
      where ff.session_id = p_session and coalesce(ff.employee_id = s.employee_id and ff.workspace_id = s.workspace_id and ff.tenant_id = s.tenant_id, false)
        and w.session_id = ff.session_id and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false)
      order by ff.window_start desc, ff.rule_id limit p_limit) f;
  return jsonb_build_object('state', case when nw = 0 then 'no_records' when nf = 0 then 'no_findings' else 'findings' end,
         'windows', win, 'findings', fnd, 'excluded_windows', ex_w, 'excluded_findings', ex_f, 'is_own', a.is_own);
end $$;

-- ---------------------------------------------------------------------------------------------------------------
-- App and domain activity: durations by class, summed over the session's activity windows. Top 20 applications and top 20 domains by observed time.
-- Classes (ACTIVITY_CONTRACT): below_threshold = an input within the idle threshold (NOT an amount of input), idle, unknown (source unsupported/denied/failed), unobserved.
create or replace function public.mon_activity(p_session uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; tot jsonb; apps jsonb; doms jsonb; excl int; nw int;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int into excl from public.activity_windows w where w.session_id = p_session
     and not coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false);
  select count(*)::int, jsonb_build_object('windows', count(*), 'partial_windows', count(*) filter (where w.partial),
      'below_threshold_ms', sum(w.below_threshold_ms), 'idle_ms', sum(w.idle_ms), 'unknown_ms', sum(w.unknown_ms), 'unobserved_ms', sum(w.unobserved_ms),
      'app_unknown_ms', sum(w.app_unknown_ms), 'fully_observed_ms', sum(w.fully_observed_ms), 'browser_domain_unavailable_ms', sum(w.browser_domain_unavailable_ms),
      'idle_enabled', bool_or(w.idle_enabled), 'apps_enabled', bool_or(w.apps_enabled), 'domains_enabled', bool_or(w.domains_enabled), 'idle_threshold_ms', max(w.idle_threshold_ms),
      'sources', jsonb_agg(distinct jsonb_build_object('idle', w.source || ': ' || w.source_state, 'app', w.app_source || ': ' || w.app_source_state)),
      'first_window', min(w.window_start), 'last_window', max(w.window_end), 'received_at', min(w.created_at))
    into nw, tot from public.activity_windows w
   where w.session_id = p_session and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false);
  if nw = 0 then return jsonb_build_object('state', 'no_records', 'excluded_windows', excl, 'is_own', a.is_own); end if;
  select coalesce(jsonb_agg(jsonb_build_object('name', q.k, 'below_threshold_ms', q.b, 'idle_ms', q.i, 'unclassified_ms', q.u) order by q.b + q.i + q.u desc, q.k), '[]'::jsonb) into apps
    from (select e.key as k, sum((e.value ->> 'below_threshold_ms')::bigint) b, sum((e.value ->> 'idle_ms')::bigint) i, sum((e.value ->> 'unclassified_ms')::bigint) u
          from public.activity_windows w, jsonb_each(w.app_ms) e where w.session_id = p_session and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false)
          group by e.key order by sum((e.value ->> 'below_threshold_ms')::bigint + (e.value ->> 'idle_ms')::bigint + (e.value ->> 'unclassified_ms')::bigint) desc, e.key limit 20) q;
  select coalesce(jsonb_agg(jsonb_build_object('name', q.k, 'below_threshold_ms', q.b, 'idle_ms', q.i, 'unclassified_ms', q.u) order by q.b + q.i + q.u desc, q.k), '[]'::jsonb) into doms
    from (select e.key as k, sum((e.value ->> 'below_threshold_ms')::bigint) b, sum((e.value ->> 'idle_ms')::bigint) i, sum((e.value ->> 'unclassified_ms')::bigint) u
          from public.activity_windows w, jsonb_each(w.domain_ms) e where w.session_id = p_session and coalesce(w.employee_id = s.employee_id and w.workspace_id = s.workspace_id and w.tenant_id = s.tenant_id, false)
          group by e.key order by sum((e.value ->> 'below_threshold_ms')::bigint + (e.value ->> 'idle_ms')::bigint + (e.value ->> 'unclassified_ms')::bigint) desc, e.key limit 20) q;
  return jsonb_build_object('state', 'ok', 'totals', tot, 'apps', apps, 'domains', doms, 'excluded_windows', excl, 'is_own', a.is_own);
end $$;

-- The app-category rating of the session (formula activity-rating/1), with its inputs. A missing rating is `no_rating`, never zero; an insufficient one has a null rating.
create or replace function public.mon_rating(p_session uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; r public.activity_ratings; excl int;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int into excl from public.activity_ratings x where x.session_id = p_session
     and not coalesce(x.employee_id = s.employee_id and x.workspace_id = s.workspace_id and x.tenant_id = s.tenant_id, false);
  select x.* into r from public.activity_ratings x where x.session_id = p_session
     and coalesce(x.employee_id = s.employee_id and x.workspace_id = s.workspace_id and x.tenant_id = s.tenant_id, false) order by x.computed_at desc limit 1;
  if not found then return jsonb_build_object('state', 'no_rating', 'excluded_ratings', excl, 'is_own', a.is_own); end if;
  return jsonb_build_object('state', r.status, 'label', r.label, 'rating', r.rating, 'reason', r.reason, 'formula_version', r.formula_version, 'policy_version', r.policy_version,
    'policy_source', r.policy_source, 'role', r.role, 'productive_ms', r.productive_ms, 'neutral_ms', r.neutral_ms, 'unproductive_ms', r.unproductive_ms,
    'uncategorized_ms', r.uncategorized_ms, 'idle_ms', r.idle_ms, 'uncovered_ms', r.uncovered_ms, 'eligible_running_ms', r.eligible_running_ms, 'observed_ms', r.observed_ms,
    'observation_coverage', r.observation_coverage, 'policy_coverage', r.policy_coverage, 'min_observation_coverage', r.min_observation_coverage, 'min_policy_coverage', r.min_policy_coverage,
    'computed_at', r.computed_at, 'received_at', r.created_at, 'excluded_ratings', excl, 'is_own', a.is_own);
end $$;

revoke execute on function public.mon_shot_attributed(public.screenshots, public.work_sessions), public.mon_screenshots(uuid, int, timestamptz), public.mon_screenshot_ref(uuid), public.mon_can_read_object(text), public.mon_findings(uuid, int),
  public.mon_activity(uuid), public.mon_rating(uuid) from public, anon, authenticated;
grant execute on function public.mon_screenshots(uuid, int, timestamptz), public.mon_screenshot_ref(uuid), public.mon_can_read_object(text), public.mon_findings(uuid, int),
  public.mon_activity(uuid), public.mon_rating(uuid) to authenticated;
