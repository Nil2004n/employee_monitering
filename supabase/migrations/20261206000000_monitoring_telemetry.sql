-- Phase 3b increment B+C: CPU/RAM series, probe observations and device context. PREPARED LOCALLY, NOT APPLIED (needs its own approval).
-- Depends on 20261205000000_monitoring_sessions.sql. Same caller rule as the sessions views (mon_session_access / mon_can_read): an employee reads their
-- own; a manager reads records of THEIR workspace for current members; nobody else. telemetry_samples and observations carry no workspace of their
-- own, so they are attributed ONLY through their session, and a session that is not readable under the rule yields nothing.
-- Read-only SECURITY DEFINER functions with an empty search_path; no table policy or client privilege changes.
--  * Missing samples are GAPS (a bucket without samples is simply absent), never zero. A null CPU or memory value is "unavailable" and is never averaged in as zero.
--  * Probe detail is minimised for managers: process NAMES and per-process connections are the employee's own; a manager gets counts, CPU values and interface
--    byte counters only, and LOCATION coordinates are never returned to a manager. An employee sees their own full observations.

create or replace function public.mon_telemetry(p_session uuid, p_buckets int default 96) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; t0 timestamptz; t1 timestamptz; bucket_ms bigint; total int; first_at timestamptz; last_at timestamptz; res jsonb; cpu_un int; mem_un int;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  if p_buckets is null or p_buckets < 1 or p_buckets > 240 then raise exception 'buckets must be between 1 and 240' using errcode = '22023'; end if;
  select * into s from public.work_sessions where id = p_session;
  select count(*)::int, min(x.at), max(x.at), (count(*) filter (where x.cpu_pct is null))::int, (count(*) filter (where x.mem_used_bytes is null))::int
    into total, first_at, last_at, cpu_un, mem_un from public.telemetry_samples x where x.session_id = p_session;
  if total = 0 then
    return jsonb_build_object('state', 'no_records', 'sample_count', 0, 'points', '[]'::jsonb, 'from', s.clock_in_at, 'to', s.clock_out_at, 'received_at', s.created_at, 'is_own', a.is_own);
  end if;
  t0 := least(s.clock_in_at, first_at);
  t1 := greatest(coalesce(s.clock_out_at, last_at), last_at);          -- an open session ends at its last sample: no clock-out is invented
  bucket_ms := greatest(60000, (ceil(extract(epoch from (t1 - t0)) * 1000 / p_buckets / 60000.0) * 60000)::bigint);
  select jsonb_build_object('state', 'ok', 'sample_count', total, 'from', t0, 'to', t1, 'open', s.clock_out_at is null, 'bucket_ms', bucket_ms,
      'first_sample_at', first_at, 'last_sample_at', last_at, 'head_gap_ms', (extract(epoch from (first_at - s.clock_in_at)) * 1000)::bigint,
      'tail_gap_ms', case when s.clock_out_at is null then null else (extract(epoch from (s.clock_out_at - last_at)) * 1000)::bigint end,
      'cpu_unavailable_samples', cpu_un, 'memory_unavailable_samples', mem_un, 'received_at', s.created_at, 'is_own', a.is_own,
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

-- Probe observations of one session, newest first (limit 1..100, keyset on `at`), minimised for managers.
create or replace function public.mon_observations(p_session uuid, p_limit int default 50, p_before timestamptz default null)
returns table (at timestamptz, kind text, status text, source text, detail text, summary jsonb, received_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
declare a record;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query
    select o.at, o.kind, o.status, o.source, left(o.detail, 200),
           case when a.is_own then o.data
                when o.kind = 'processes' then jsonb_build_object('own_process_count', o.data -> 'own_process_count',
                       'top_cpu_pct_of_one_core', coalesce((select jsonb_agg(r -> 'cpu_pct_of_one_core') from jsonb_array_elements(case when jsonb_typeof(o.data -> 'top') = 'array' then o.data -> 'top' else '[]'::jsonb end) r), '[]'::jsonb))
                when o.kind = 'network' then jsonb_build_object('interfaces', coalesce(o.data -> 'interfaces', '[]'::jsonb))
                when o.kind = 'gpu' then jsonb_build_object('gpus', coalesce(o.data -> 'gpus', '[]'::jsonb))
                else '{}'::jsonb end,
           o.created_at
    from public.observations o
    where o.session_id = p_session and (p_before is null or o.at < p_before)
    order by o.at desc, o.id
    limit p_limit;
end $$;

-- Per probe kind: how many observations, with which statuses, and whether the stream stops short of the session's end (stale tail).
create or replace function public.mon_probe_summary(p_session uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; endt timestamptz;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = p_session;
  endt := s.clock_out_at;
  return coalesce((select jsonb_object_agg(q.kind, jsonb_build_object('count', q.n, 'ok', q.ok, 'unsupported', q.uns, 'denied', q.den, 'failed', q.fai,
            'first_at', q.f, 'last_ok_at', q.last_ok, 'last_at', q.l,
            'tail_gap_ms', case when endt is null or q.last_ok is null then null else (extract(epoch from (endt - q.last_ok)) * 1000)::bigint end))
     from (select o.kind, count(*) n, (count(*) filter (where o.status = 'OK'))::int ok, (count(*) filter (where o.status = 'UNSUPPORTED'))::int uns,
                  (count(*) filter (where o.status = 'DENIED'))::int den, (count(*) filter (where o.status = 'FAILED'))::int fai,
                  min(o.at) f, max(o.at) filter (where o.status = 'OK') last_ok, max(o.at) l
           from public.observations o where o.session_id = p_session group by o.kind) q), '{}'::jsonb);
end $$;

-- Devices the person used in THIS workspace: derived only from the sessions recorded here (never the device table at large).
create or replace function public.mon_devices(p_workspace uuid, p_employee uuid)
returns table (hostname text, os text, sessions int, first_session_at timestamptz, last_session_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.mon_can_read(p_workspace, p_employee) then raise exception 'no access to these records' using errcode = '42501'; end if;
  return query
    select coalesce(d.hostname, 'unknown device'), coalesce(d.os, 'unknown'), count(*)::int, min(s.clock_in_at), max(s.clock_in_at)
    from public.work_sessions s join public.workspaces w on w.id = s.workspace_id and w.tenant_id = s.tenant_id
    left join public.devices d on d.id = s.device_id and d.employee_id = s.employee_id
    where s.workspace_id = p_workspace and s.employee_id = p_employee
    group by d.hostname, d.os order by max(s.clock_in_at) desc limit 20;
end $$;

revoke execute on function public.mon_telemetry(uuid, int), public.mon_observations(uuid, int, timestamptz), public.mon_probe_summary(uuid), public.mon_devices(uuid, uuid) from public, anon, authenticated;
grant execute on function public.mon_telemetry(uuid, int), public.mon_observations(uuid, int, timestamptz), public.mon_probe_summary(uuid), public.mon_devices(uuid, uuid) to authenticated;
