-- Live status board for the Owner and Admins of ONE workspace (live updates, slice 1). PREPARED LOCALLY, NOT APPLIED (needs its own approval and hosted-verification packet).
-- Depends on 20261204 (hub), 20261205 (monitoring sessions, mon_can_read), 20261211 (is_workspace_monitor). Adds ONE read-only function and no table, column, policy or privilege.
--
-- What it shows: for each CURRENT member of the workspace, the state of their most recent session RECORDED IN THIS WORKSPACE within the last 3 days, taken from the session's
-- lifecycle events only: working (started or resumed), on_break, finished, or no_recent_session. It shows WHEN things were reported (device time and server receipt time) and whether
-- the session was received while it was still running ("live") or only after clock-out. It NEVER returns a break reason, a device, telemetry, screenshots or anything but these facts.
-- Access (the one monitoring rule, no new rule): the caller must be an Owner or Admin WITH monitoring access of this workspace (is_workspace_monitor), and each person is included
-- only if mon_can_read says so (a current member of this workspace). Collaborators, peers, other workspaces and organisations, and anonymous callers get nothing.
-- Silence is never read as a stop: a session with no CLOCK_OUT stays "working" or "on_break" however old its last event; the page words that honestly. Open time is not computed here.
create or replace function public.mon_live_board(p_workspace uuid)
returns table (employee_id uuid, email text, role text, session_id uuid, state text, state_since timestamptz, clock_in_at timestamptz,
               last_event_at timestamptz, last_received_at timestamptz, session_received_at timestamptz, received_live boolean, event_count int, is_open boolean, analysed_windows int, finding_count int)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_monitor(p_workspace) then raise exception 'no access to these records' using errcode = '42501'; end if;
  return query
    select e.id, e.email, m.role, s.id,
           case when s.id is null then 'no_recent_session'
                when s.clock_out_at is not null or l.etype = 'CLOCK_OUT' then 'finished'
                when l.etype = 'BREAK_START' then 'on_break'
                else 'working' end,
           l.eat, s.clock_in_at, l.eat, l.received, s.created_at,
           case when s.id is null then null else (s.clock_out_at is null and l.etype is distinct from 'CLOCK_OUT') or s.created_at < coalesce(s.clock_out_at, l.out_at) - interval '30 seconds' end,
           coalesce(l.n, 0)::int,
           s.id is not null and s.clock_out_at is null and l.etype is distinct from 'CLOCK_OUT',
           coalesce(a.windows, 0)::int, coalesce(a.findings, 0)::int
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id and w.tenant_id = e.tenant_id
    left join lateral (
      select ws.id, ws.clock_in_at, ws.clock_out_at, ws.created_at from public.work_sessions ws
      where ws.workspace_id = p_workspace and ws.employee_id = e.id and ws.tenant_id = w.tenant_id and ws.clock_in_at > now() - interval '3 days'
      order by ws.clock_in_at desc, ws.id limit 1) s on true
    left join lateral (
      select (array_agg(x.type order by x.at desc, x.created_at desc, x.id desc))[1] as etype, max(x.at) as eat, max(x.created_at) as received, count(*) as n,
             max(x.at) filter (where x.type = 'CLOCK_OUT') as out_at
      from public.session_events x where x.session_id = s.id and x.type in ('CLOCK_IN', 'BREAK_START', 'RESUME', 'CLOCK_OUT')) l on s.id is not null
    left join lateral (
      select (select count(*) from public.analysis_windows w where w.session_id = s.id and w.employee_id = e.id and w.workspace_id = p_workspace and w.tenant_id = e.tenant_id) as windows,
             (select count(*) from public.analysis_findings f where f.session_id = s.id and f.employee_id = e.id and f.workspace_id = p_workspace) as findings) a on s.id is not null
    where m.workspace_id = p_workspace and public.mon_can_read(p_workspace, e.id)
    order by (m.role = 'owner') desc, (m.role = 'manager') desc, e.email
    limit 200;
end $$;

revoke execute on function public.mon_live_board(uuid) from public, anon, authenticated;
grant execute on function public.mon_live_board(uuid) to authenticated;
