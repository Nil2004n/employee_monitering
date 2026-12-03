-- Phase 3b slice 1: workspace-scoped READ access to sessions, breaks and timesheets, for managers and for employees' own records.
-- PREPARED LOCALLY, NOT APPLIED. Applying needs explicit approval (its own hosted-verification packet). Depends on 20261204000000_workspace_hub.sql.
--
-- Access model (smallest explicit rule; hub membership or announcement rights grant NOTHING here):
--   * An employee reads their OWN sessions.
--   * A manager of workspace W reads a session only if the session RECORDS workspace W (work_sessions.workspace_id = W) and its employee is a
--     CURRENT member of W. A manager does not get an employee's other workspaces, their devices, or their history elsewhere.
--   * Peers, same-tenant outsiders, other tenants and anonymous callers get nothing. A workspace or session id that does not exist is answered
--     like one the caller may not read (insufficient_privilege).
--   * No table policy on the older tables is changed and no client privilege is added: everything is exposed through SECURITY DEFINER functions
--     with a fixed empty search_path and an explicit caller check, returning only the fields the page needs (no device or storage ids).
-- What the numbers mean (see supabase/MONITORING_CONTRACT.md): recorded work time = clock-in or resume to break or clock-out, MINUS known
-- interruption gaps; breaks and known gaps are never work; an unfinished session has no invented end (its open time is not counted); an
-- interruption of unknown length is flagged, never silently deducted. All of it is device-reported and owner-editable.

-- ---------------------------------------------------------------------------------------------------------------
-- Workspace timezone: how a "day" is bounded for daily totals. Owner-provisioned; clients have no privilege on this table.
create table if not exists public.workspace_settings (
  workspace_id uuid primary key references public.workspaces(id),
  timezone text not null default 'UTC' check (timezone ~ '^[A-Za-z][A-Za-z0-9_+/-]{0,63}$'),
  updated_at timestamptz not null default now()
);
create or replace function public.workspace_settings_check() returns trigger language plpgsql as $$
begin
  perform now() at time zone new.timezone;       -- raises for an unknown zone
  new.updated_at := now();
  return new;
end $$;
drop trigger if exists workspace_settings_check on public.workspace_settings;
create trigger workspace_settings_check before insert or update on public.workspace_settings for each row execute function public.workspace_settings_check();
alter table public.workspace_settings enable row level security;
revoke all on table public.workspace_settings from anon, authenticated;       -- default deny: read only through the functions below

-- ---------------------------------------------------------------------------------------------------------------
-- Internal helpers (no client may execute them; they are called by the API functions after the caller check).
create or replace function public.mon_tz(p_workspace uuid) returns text
language sql stable security definer set search_path = '' as $$
  select coalesce((select s.timezone from public.workspace_settings s where s.workspace_id = p_workspace), 'UTC')
$$;

-- The one authorization rule: may the caller read employee E's records recorded in workspace W?
create or replace function public.mon_can_read(p_workspace uuid, p_employee uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.employees e
    join public.workspaces w on w.id = p_workspace
    where e.id = p_employee and e.tenant_id = w.tenant_id
      and (e.auth_user_id = auth.uid()                                                    -- own records
           or (public.is_workspace_manager(p_workspace)                                   -- or a manager of the record's workspace ...
               and exists (select 1 from public.workspace_members m
                           where m.workspace_id = p_workspace and m.employee_id = p_employee)))   -- ... and the employee is a current member of it
  )
$$;

-- Session, then its workspace and employee: readable only through the rule above, and only if the session's tenant is the workspace's.
create or replace function public.mon_session_access(p_session uuid)
returns table (workspace_id uuid, employee_id uuid, is_own boolean)
language sql stable security definer set search_path = '' as $$
  select s.workspace_id, s.employee_id,
         exists (select 1 from public.employees e where e.id = s.employee_id and e.auth_user_id = auth.uid())
  from public.work_sessions s
  join public.workspaces w on w.id = s.workspace_id and w.tenant_id = s.tenant_id
  where s.id = p_session and public.mon_can_read(s.workspace_id, s.employee_id)
$$;

-- Segments of one session, from its events only. kind: work | break | interruption | open | open_break | unknown_interruption.
--  * work: clock-in or resume until break start or clock-out. A known interruption (a RECOVERY_ACK whose reason names when collection was
--    interrupted) ends the work segment at that instant; the gap until the acknowledgement is an 'interruption' and is not work.
--  * an interruption of unknown start leaves the work segment as recorded and adds an 'unknown_interruption' marker: flagged, not deducted.
--  * no clock-out: the last started segment is 'open' (or 'open_break'): its end is NOT invented and it is not counted.
create or replace function public.mon_session_segments(p_session uuid)
returns table (seg_start timestamptz, seg_end timestamptz, kind text)
language plpgsql stable security definer set search_path = '' as $$
declare r record; run_since timestamptz := null; break_since timestamptz := null; gap_since timestamptz; gap_text text;
begin
  for r in select e.type as etype, e.at as eat, e.reason as ereason from public.session_events e where e.session_id = p_session order by e.at, e.created_at, e.id loop
    if r.etype = 'CLOCK_IN' then
      if run_since is null and break_since is null then run_since := r.eat; end if;
    elsif r.etype = 'BREAK_START' then
      if run_since is not null then return query select run_since, r.eat, 'work'::text; run_since := null; break_since := r.eat; end if;
    elsif r.etype = 'RESUME' then
      if break_since is not null then return query select break_since, r.eat, 'break'::text; break_since := null; run_since := r.eat;
      elsif run_since is null then run_since := r.eat; end if;
    elsif r.etype = 'CLOCK_OUT' then
      if run_since is not null then return query select run_since, r.eat, 'work'::text; run_since := null;
      elsif break_since is not null then return query select break_since, r.eat, 'break'::text; break_since := null; end if;
    elsif r.etype = 'RECOVERY_ACK' then
      gap_text := substring(coalesce(r.ereason, '') from '^collection interrupted after ([0-9T:.+Z-]+);');
      begin gap_since := gap_text::timestamptz; exception when others then gap_since := null; end;
      if run_since is not null then
        if gap_since is not null and gap_since < r.eat then
          gap_since := greatest(gap_since, run_since);
          if gap_since > run_since then return query select run_since, gap_since, 'work'::text; end if;
          return query select gap_since, r.eat, 'interruption'::text;
          run_since := r.eat;
        else
          return query select r.eat, r.eat, 'unknown_interruption'::text;
        end if;
      end if;
    end if;
  end loop;
  if run_since is not null then return query select run_since, null::timestamptz, 'open'::text; end if;
  if break_since is not null then return query select break_since, null::timestamptz, 'open_break'::text; end if;
end $$;

create or replace function public.mon_session_totals(p_session uuid)
returns table (work_ms bigint, break_ms bigint, interruption_ms bigint, unknown_interruptions int, has_open boolean, has_clock_out boolean, event_count int)
language sql stable security definer set search_path = '' as $$
  select coalesce(sum(extract(epoch from (g.seg_end - g.seg_start)) * 1000) filter (where g.kind = 'work'), 0)::bigint,
         coalesce(sum(extract(epoch from (g.seg_end - g.seg_start)) * 1000) filter (where g.kind = 'break'), 0)::bigint,
         coalesce(sum(extract(epoch from (g.seg_end - g.seg_start)) * 1000) filter (where g.kind = 'interruption'), 0)::bigint,
         (count(*) filter (where g.kind = 'unknown_interruption'))::int,
         coalesce(bool_or(g.kind in ('open', 'open_break')), false),
         exists (select 1 from public.session_events e where e.session_id = p_session and e.type = 'CLOCK_OUT'),
         (select count(*)::int from public.session_events e where e.session_id = p_session)
  from public.mon_session_segments(p_session) g
$$;

-- A segment cut at local midnights of the workspace timezone (23- and 25-hour days included): one row per local day it touches.
create or replace function public.mon_day_split(p_start timestamptz, p_end timestamptz, p_tz text)
returns table (day date, ms bigint)
language sql immutable set search_path = '' as $$
  select d::date,
         (extract(epoch from (least(p_end, ((d::date + 1)::timestamp at time zone p_tz)) - greatest(p_start, (d::date::timestamp at time zone p_tz)))) * 1000)::bigint
  from generate_series((p_start at time zone p_tz)::date, ((p_end - interval '1 microsecond') at time zone p_tz)::date, interval '1 day') d
  where p_end > p_start
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- The API the web app uses.
create or replace function public.mon_workspace_context(p_workspace uuid)
returns table (timezone text, is_manager boolean, my_employee_id uuid)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return query select public.mon_tz(p_workspace), public.is_workspace_manager(p_workspace), public.workspace_employee_id(p_workspace);
end $$;

-- One employee's sessions recorded in one workspace, newest first, with keyset pagination (p_before = the previous page's last clock_in_at).
create or replace function public.mon_sessions(p_workspace uuid, p_employee uuid, p_from date default null, p_to date default null,
                                               p_limit int default 25, p_before timestamptz default null)
returns table (session_id uuid, clock_in_at timestamptz, clock_out_at timestamptz, state text, work_ms bigint, break_ms bigint, interruption_ms bigint,
               unknown_interruptions int, event_count int, device_label text, received_at timestamptz, sample_count int, work_minutes int, sampled_minutes int, is_own boolean)
language plpgsql stable security definer set search_path = '' as $$
declare tz text; lo timestamptz; hi timestamptz;
begin
  if not public.mon_can_read(p_workspace, p_employee) then raise exception 'no access to these records' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  tz := public.mon_tz(p_workspace);
  if p_from is not null and p_to is not null and (p_to < p_from or p_to - p_from > 92) then raise exception 'date range must be 0 to 92 days' using errcode = '22023'; end if;
  lo := case when p_from is null then null else p_from::timestamp at time zone tz end;
  hi := case when p_to is null then null else (p_to + 1)::timestamp at time zone tz end;
  return query
    select s.id, s.clock_in_at, s.clock_out_at,
           case when t.has_clock_out then 'completed' when s.clock_out_at is not null then 'inconsistent' else 'open' end,
           t.work_ms, t.break_ms, t.interruption_ms, t.unknown_interruptions, t.event_count,
           coalesce(d.hostname, 'unknown device'), s.created_at,
           (select count(*)::int from public.telemetry_samples x where x.session_id = s.id),
           ceil(t.work_ms / 60000.0)::int,
           (select count(distinct date_trunc('minute', x.at))::int from public.telemetry_samples x
             where x.session_id = s.id and exists (select 1 from public.mon_session_segments(s.id) g where g.kind = 'work' and x.at >= g.seg_start and x.at < g.seg_end)),
           exists (select 1 from public.employees e where e.id = s.employee_id and e.auth_user_id = auth.uid())
    from public.work_sessions s
    join public.workspaces w on w.id = s.workspace_id and w.tenant_id = s.tenant_id
    left join public.devices d on d.id = s.device_id and d.employee_id = s.employee_id
    cross join lateral public.mon_session_totals(s.id) t
    where s.workspace_id = p_workspace and s.employee_id = p_employee
      and (lo is null or coalesce(s.clock_out_at, s.clock_in_at) >= lo) and (hi is null or s.clock_in_at < hi)
      and (p_before is null or s.clock_in_at < p_before)
    order by s.clock_in_at desc, s.id
    limit p_limit;
end $$;

-- One session in full: events (break reasons only for the employee themself), segments, totals, daily split, coverage. Times are UTC instants;
-- the page formats them in `timezone`. `received_at` is when the server received the record (uploads happen after clock-out): not an observation time.
create or replace function public.mon_session_detail(p_session uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare a record; s public.work_sessions; tz text; res jsonb; own boolean; samples int; sm int; fs timestamptz; ls timestamptz; wm int; t record;
begin
  select * into a from public.mon_session_access(p_session);
  if not found then raise exception 'no access to this session' using errcode = '42501'; end if;
  select * into s from public.work_sessions where id = p_session;
  tz := public.mon_tz(a.workspace_id); own := a.is_own;
  select * into t from public.mon_session_totals(p_session);
  select count(*)::int, min(x.at), max(x.at) into samples, fs, ls from public.telemetry_samples x where x.session_id = p_session;
  select count(distinct date_trunc('minute', x.at))::int into sm from public.telemetry_samples x
   where x.session_id = p_session and exists (select 1 from public.mon_session_segments(p_session) g where g.kind = 'work' and x.at >= g.seg_start and x.at < g.seg_end);
  wm := ceil(t.work_ms / 60000.0)::int;
  res := jsonb_build_object(
    'session_id', s.id, 'workspace_id', s.workspace_id, 'employee_id', s.employee_id, 'is_own', own, 'timezone', tz,
    'clock_in_at', s.clock_in_at, 'clock_out_at', s.clock_out_at, 'received_at', s.created_at,
    'state', case when t.has_clock_out then 'completed' when s.clock_out_at is not null then 'inconsistent' else 'open' end,
    'device_label', (select coalesce(d.hostname, 'unknown device') from public.devices d where d.id = s.device_id and d.employee_id = s.employee_id),
    'employee_email', (select e.email from public.employees e where e.id = s.employee_id),
    'totals', jsonb_build_object('work_ms', t.work_ms, 'break_ms', t.break_ms, 'interruption_ms', t.interruption_ms,
                                 'unknown_interruptions', t.unknown_interruptions, 'has_open_segment', t.has_open),
    'events', coalesce((select jsonb_agg(jsonb_build_object('at', e.at, 'type', e.type,
                          'reason', case when own or e.type = 'RECOVERY_ACK' then e.reason else null end, 'received_at', e.created_at) order by e.at, e.created_at, e.id)
                        from public.session_events e where e.session_id = p_session), '[]'::jsonb),
    'segments', coalesce((select jsonb_agg(jsonb_build_object('start', g.seg_start, 'end', g.seg_end, 'kind', g.kind) order by g.seg_start, g.kind)
                          from public.mon_session_segments(p_session) g), '[]'::jsonb),
    'days', coalesce((select jsonb_agg(jsonb_build_object('day', q.day, 'work_ms', q.ms) order by q.day)
                      from (select d.day, sum(d.ms)::bigint as ms from public.mon_session_segments(p_session) g
                            cross join lateral public.mon_day_split(g.seg_start, g.seg_end, tz) d where g.kind = 'work' group by d.day) q), '[]'::jsonb),
    'coverage', jsonb_build_object('sample_count', samples, 'first_sample_at', fs, 'last_sample_at', ls, 'work_minutes', wm, 'sampled_minutes', sm));
  return res;
end $$;

-- Daily totals for one employee in one workspace over at most 62 local days. Only days with records are returned: a missing day is "no records".
create or replace function public.mon_timesheet(p_workspace uuid, p_employee uuid, p_from date, p_to date)
returns table (day date, work_ms bigint, break_ms bigint, interruption_ms bigint, sessions int, open_sessions int, unknown_interruptions int)
language plpgsql stable security definer set search_path = '' as $$
declare tz text; lo timestamptz; hi timestamptz;
begin
  if not public.mon_can_read(p_workspace, p_employee) then raise exception 'no access to these records' using errcode = '42501'; end if;
  if p_from is null or p_to is null or p_to < p_from or p_to - p_from > 61 then raise exception 'date range must be 1 to 62 days' using errcode = '22023'; end if;
  tz := public.mon_tz(p_workspace); lo := p_from::timestamp at time zone tz; hi := (p_to + 1)::timestamp at time zone tz;
  return query
    with ss as (
      select s.id as sid, s.clock_in_at as cin from public.work_sessions s join public.workspaces w on w.id = s.workspace_id and w.tenant_id = s.tenant_id
      where s.workspace_id = p_workspace and s.employee_id = p_employee and coalesce(s.clock_out_at, s.clock_in_at) >= lo and s.clock_in_at < hi),
    parts as (
      select d.day as dy, g.kind as k, d.ms as ms, ss.sid as sid from ss cross join lateral public.mon_session_segments(ss.sid) g
      cross join lateral public.mon_day_split(g.seg_start, g.seg_end, tz) d where g.kind in ('work', 'break', 'interruption')),
    marks as (
      select (g.seg_start at time zone tz)::date as dy, g.kind as k, ss.sid as sid from ss cross join lateral public.mon_session_segments(ss.sid) g
      where g.kind in ('open', 'open_break', 'unknown_interruption')),
    days as (select u.dy from (select pp.dy from parts pp union select mm.dy from marks mm) u where u.dy between p_from and p_to)
    select days.dy,
           coalesce(sum(p.ms) filter (where p.k = 'work'), 0)::bigint,
           coalesce(sum(p.ms) filter (where p.k = 'break'), 0)::bigint,
           coalesce(sum(p.ms) filter (where p.k = 'interruption'), 0)::bigint,
           ((select count(distinct x.sid) from (select pp.sid from parts pp where pp.dy = days.dy and pp.k = 'work'
                                                union select mm.sid from marks mm where mm.dy = days.dy and mm.k in ('open', 'open_break')) x))::int,
           ((select count(distinct mm.sid) from marks mm where mm.dy = days.dy and mm.k in ('open', 'open_break')))::int,
           ((select count(*) from marks mm where mm.dy = days.dy and mm.k = 'unknown_interruption'))::int
    from days left join parts p on p.dy = days.dy
    group by days.dy order by days.dy;
end $$;

-- Execute: the API functions for signed-in users only; the internal ones for nobody (the definer functions call them as their owner).
revoke execute on function public.mon_tz(uuid), public.mon_can_read(uuid, uuid), public.mon_session_access(uuid), public.mon_session_segments(uuid),
  public.mon_session_totals(uuid), public.mon_day_split(timestamptz, timestamptz, text), public.workspace_settings_check(),
  public.mon_workspace_context(uuid), public.mon_sessions(uuid, uuid, date, date, int, timestamptz), public.mon_session_detail(uuid),
  public.mon_timesheet(uuid, uuid, date, date) from public, anon, authenticated;
grant execute on function public.mon_workspace_context(uuid), public.mon_sessions(uuid, uuid, date, date, int, timestamptz),
  public.mon_session_detail(uuid), public.mon_timesheet(uuid, uuid, date, date) to authenticated;
