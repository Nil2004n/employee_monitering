-- Live evidence, minute batches (agent release candidate). PREPARED LOCALLY, NOT APPLIED. Depends on 20261205 (sessions, mon_session_access, mon_can_read), 20261206 (mon_telemetry),
-- 20261207 (screenshots, mon_screenshot_ref, mon_can_read_object) and 20261211 (is_workspace_monitor). 20261213 (live_board) is NOT a prerequisite and may be applied before or after.
-- Adds: one table (evidence_batches), one trigger (a finished session cannot be reopened or re-timed), two read functions (mon_minutes, mon_batches_supported) and CORRECTED versions of
-- mon_telemetry (receipt time = when the samples arrived, not when the session row was created) and mon_screenshot_ref (reports whether the stored object exists).
-- No existing row is changed. Storage policies are NOT changed: the existing evidence_workspace_read policy (mon_can_read_object -> mon_can_read -> is_workspace_monitor) already is the intended scope.
-- A newer client that finds this migration missing gets a clear refusal from mon_batches_supported() (404 from PostgREST) and falls back to the after-clock-out path.

create table if not exists public.evidence_batches (
  id uuid primary key,                                                     -- stable: derived by the agent from (session, minute), so a retry is the same row
  session_id uuid not null references public.work_sessions(id),
  tenant_id uuid not null references public.tenants(id),
  workspace_id uuid not null references public.workspaces(id),
  employee_id uuid not null references public.employees(id),
  minute_start timestamptz not null check (minute_start = date_trunc('minute', minute_start)),   -- UTC minute window [minute_start, minute_start + 1 minute)
  minute_end timestamptz not null,
  counts jsonb not null default '{}'::jsonb,                               -- records per kind whose OBSERVED time falls in the window (numbers only)
  meta jsonb not null default '{}'::jsonb,                                 -- e.g. screenshot_interval_sec; never content
  batch_version int not null default 1,
  created_at timestamptz not null default now(),                           -- SERVER receipt time of the first successful upload of this minute
  updated_at timestamptz not null default now(),
  unique (session_id, minute_start),
  check (minute_end = minute_start + interval '1 minute'),
  check (jsonb_typeof(counts) = 'object' and jsonb_typeof(meta) = 'object' and pg_column_size(counts) < 2000 and pg_column_size(meta) < 2000)
);
create index if not exists evidence_batches_session on public.evidence_batches (session_id, minute_start);
alter table public.evidence_batches enable row level security;
revoke all on table public.evidence_batches from anon, authenticated;
grant select, insert, update on public.evidence_batches to authenticated;
create policy batches_own_read on public.evidence_batches for select to authenticated
  using (exists (select 1 from public.employees e where e.id = evidence_batches.employee_id and e.auth_user_id = auth.uid()));
create policy batches_own_insert on public.evidence_batches for insert to authenticated
  with check (exists (select 1 from public.work_sessions s join public.employees e on e.id = s.employee_id
                      where s.id = evidence_batches.session_id and e.auth_user_id = auth.uid()
                        and s.employee_id = evidence_batches.employee_id and s.workspace_id = evidence_batches.workspace_id and s.tenant_id = evidence_batches.tenant_id));
create policy batches_own_update on public.evidence_batches for update to authenticated
  using (exists (select 1 from public.employees e where e.id = evidence_batches.employee_id and e.auth_user_id = auth.uid()))
  with check (exists (select 1 from public.work_sessions s join public.employees e on e.id = s.employee_id
                      where s.id = evidence_batches.session_id and e.auth_user_id = auth.uid()
                        and s.employee_id = evidence_batches.employee_id and s.workspace_id = evidence_batches.workspace_id and s.tenant_id = evidence_batches.tenant_id));

-- A finished session keeps its final state: a late or retried live update (which carries an open copy of the session) can neither reopen it nor change its start.
create or replace function public.work_sessions_keep_final() returns trigger language plpgsql set search_path = '' as $$
begin
  if old.clock_out_at is not null then
    new.clock_out_at := old.clock_out_at;
    new.clock_in_at := old.clock_in_at;
  end if;
  return new;
end $$;
drop trigger if exists work_sessions_keep_final on public.work_sessions;
create trigger work_sessions_keep_final before update on public.work_sessions for each row execute function public.work_sessions_keep_final();

-- Cheap compatibility probe for newer clients (callable by any signed-in user; reveals nothing).
create or replace function public.mon_batches_supported() returns int language sql stable set search_path = '' as $$ select 1 $$;

-- The minute batches of one session, oldest first, for a caller who may read the session (same rule as every other monitoring read). Times are UTC instants; the page converts them.
-- received_live: the batch reached the server before the session was finished (a batch uploaded after clock-out is not "live").
create or replace function public.mon_minutes(p_session uuid)
returns table (batch_id uuid, minute_start timestamptz, minute_end timestamptz, received_at timestamptz, updated_at timestamptz, counts jsonb, meta jsonb, received_live boolean)
language plpgsql stable security definer set search_path = '' as $$
declare s public.work_sessions;
begin
  if not exists (select 1 from public.mon_session_access(p_session)) then raise exception 'no access to this session' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = p_session;
  return query
    select b.id, b.minute_start, b.minute_end, b.created_at, b.updated_at, b.counts, b.meta,
           (s.clock_out_at is null or b.created_at < s.clock_out_at)
    from public.evidence_batches b
    where b.session_id = p_session and b.tenant_id = s.tenant_id and b.workspace_id = s.workspace_id and b.employee_id = s.employee_id
    order by b.minute_start limit 1500;
end $$;

-- Corrected: the storage object exists (a failed image upload must not be advertised as a usable image).
create or replace function public.mon_screenshot_ref(p_screenshot uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare sc public.screenshots; s public.work_sessions;
begin
  select * into sc from public.screenshots where id = p_screenshot;
  if not found then raise exception 'no access to this image' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = sc.session_id;
  if not found or not public.mon_shot_attributed(sc, s)
     or not exists (select 1 from public.mon_session_access(sc.session_id)) then raise exception 'no access to this image' using errcode = '42501'; end if;
  return jsonb_build_object('object_path', sc.object_path, 'mime_type', coalesce(sc.mime_type, 'image/jpeg'), 'at', sc.at, 'received_at', sc.created_at, 'width_px', sc.width_px, 'height_px', sc.height_px,
                            'object_present', exists (select 1 from storage.objects o where o.bucket_id = 'evidence' and o.name = sc.object_path));
end $$;

create or replace function public.mon_telemetry(p_session uuid, p_buckets int default 96) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; t0 timestamptz; t1 timestamptz; bucket_ms bigint; total int; first_at timestamptz; last_at timestamptz; res jsonb; cpu_un int; mem_un int; rec_first timestamptz; rec_last timestamptz;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  if p_buckets is null or p_buckets < 1 or p_buckets > 240 then raise exception 'buckets must be between 1 and 240' using errcode = '22023'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int, min(x.at), max(x.at), (count(*) filter (where x.cpu_pct is null))::int, (count(*) filter (where x.mem_used_bytes is null))::int
    into total, first_at, last_at, cpu_un, mem_un from public.telemetry_samples x where x.session_id = p_session;
  select min(x.created_at), max(x.created_at) into rec_first, rec_last from public.telemetry_samples x where x.session_id = p_session;
  if total = 0 then
    return jsonb_build_object('state', 'no_records', 'sample_count', 0, 'points', '[]'::jsonb, 'from', s.clock_in_at, 'to', s.clock_out_at, 'received_at', null, 'first_received_at', null, 'is_own', a.is_own);
  end if;
  t0 := least(s.clock_in_at, first_at);
  t1 := greatest(coalesce(s.clock_out_at, last_at), last_at);          -- an open session ends at its last sample: no clock-out is invented
  bucket_ms := greatest(60000, (ceil(extract(epoch from (t1 - t0)) * 1000 / p_buckets / 60000.0) * 60000)::bigint);
  select jsonb_build_object('state', 'ok', 'sample_count', total, 'from', t0, 'to', t1, 'open', s.clock_out_at is null, 'bucket_ms', bucket_ms,
      'first_sample_at', first_at, 'last_sample_at', last_at, 'head_gap_ms', (extract(epoch from (first_at - s.clock_in_at)) * 1000)::bigint,
      'tail_gap_ms', case when s.clock_out_at is null then null else (extract(epoch from (s.clock_out_at - last_at)) * 1000)::bigint end,
      'cpu_unavailable_samples', cpu_un, 'memory_unavailable_samples', mem_un, 'received_at', rec_last, 'first_received_at', rec_first, 'is_own', a.is_own,
      'points', coalesce(jsonb_agg(jsonb_build_object('t', g.bt, 'n', g.n, 'cpu_n', g.cpu_n, 'cpu_avg', g.cpu_avg, 'cpu_max', g.cpu_max,
                                                      'mem_n', g.mem_n, 'mem_used_avg', g.mem_avg, 'mem_total', g.mem_total) order by g.bt), '[]'::jsonb),
      'breaks', coalesce((select jsonb_agg(jsonb_build_object('start', sg.seg_start, 'end', sg.seg_end, 'kind', sg.kind) order by sg.seg_start)
                          from public.mon_session_segments(p_session) sg where sg.kind in ('break', 'interruption')), '[]'::jsonb))
    into res
    from (select t0 + (floor(extract(epoch from (x.at - t0)) * 1000 / bucket_ms) * bucket_ms / 1000.0) * interval '1 second' as bt,
                 count(*) as n, count(x.cpu_pct) as cpu_n, round(avg(x.cpu_pct)::numeric, 2) as cpu_avg, max(x.cpu_pct) as cpu_max,
                 count(x.mem_used_bytes) as mem_n, round(avg(x.mem_used_bytes))::bigint as mem_avg, max(x.mem_total_bytes) as mem_total
          from public.telemetry_samples x where x.session_id = p_session group by 1) g;
  return res;
end $$;


revoke execute on function public.mon_batches_supported(), public.mon_minutes(uuid), public.mon_telemetry(uuid, int), public.mon_screenshot_ref(uuid) from public, anon, authenticated;
grant execute on function public.mon_batches_supported(), public.mon_minutes(uuid), public.mon_telemetry(uuid, int), public.mon_screenshot_ref(uuid) to authenticated;
