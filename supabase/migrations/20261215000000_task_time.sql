-- Task time: how long the assignee worked on one assigned task. Written and tested locally; applied to the hosted project on 2026-12-19 at the owner's request (the only change: one function and its grants).
-- Depends on 20261205000000_monitoring_sessions.sql (work_sessions, session_events) and 20261208000000_tasks_reviews.sql (tasks).
-- No new table and no new upload path: the agent records the time as two ordinary session events,
--   TASK_START (reason = the task id) and TASK_STOP (reason = the task id),
-- inside the clocked-in session, so they travel with the session through the existing, idempotent upload. This function only READS them.
-- Rules of the reading (the agent never lets two tasks overlap, but nothing here trusts that):
--   * a span starts at a TASK_START naming this task, and ends at the first of: TASK_STOP naming it, BREAK_START, CLOCK_OUT, or the START of another task;
--   * a span with no end (the session is still open, or the device went away) is reported as open and is NOT counted: an end time is never invented;
--   * only sessions of the task's assignee in the task's workspace are read, so an event naming someone else's task id counts for nobody;
--   * access is exactly that of task_detail: the assignee, or a manager of the task's workspace who has an employee record there; anything else, and a missing id, gets the same refusal.
create or replace function public.task_time_summary(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare
  t public.tasks; me uuid; mgr boolean; assignee boolean;
  r record; cur_session uuid; started timestamptz; started_session uuid;
  total bigint := 0; n int := 0; has_open boolean := false; spans jsonb := '[]'::jsonb;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id);
  assignee := exists (select 1 from public.employees e where e.id = t.assignee_employee_id and e.auth_user_id = auth.uid());
  if not (assignee or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;

  for r in
    select e.session_id as sid, e.type as etype, e.at as eat, e.reason as ereason
    from public.session_events e join public.work_sessions s on s.id = e.session_id
    where s.employee_id = t.assignee_employee_id and s.workspace_id = t.workspace_id
      and e.type in ('TASK_START', 'TASK_STOP', 'BREAK_START', 'CLOCK_OUT')
    order by e.session_id, e.at, e.created_at, e.id
  loop
    if cur_session is distinct from r.sid then
      if started is not null then has_open := true; started := null; end if;   -- the previous session ended without an end for this task: open, not counted
      cur_session := r.sid;
    end if;
    if r.etype = 'TASK_START' and r.ereason = p_task::text then
      if started is null then started := r.eat; started_session := r.sid; end if;
    elsif started is not null and (r.etype in ('BREAK_START', 'CLOCK_OUT') or (r.etype = 'TASK_STOP' and r.ereason = p_task::text)
                                   or (r.etype = 'TASK_START' and r.ereason is distinct from p_task::text)) then
      if r.eat >= started then
        total := total + (extract(epoch from (r.eat - started)) * 1000)::bigint; n := n + 1;
        if n <= 200 then spans := spans || jsonb_build_object('session_id', started_session, 'start', started, 'end', r.eat, 'ms', (extract(epoch from (r.eat - started)) * 1000)::bigint); end if;
      end if;
      started := null;
    end if;
  end loop;
  if started is not null then has_open := true; end if;
  return jsonb_build_object('task_id', t.id, 'total_ms', total, 'span_count', n, 'has_open_span', has_open, 'spans', spans);
end $$;

revoke execute on function public.task_time_summary(uuid) from public, anon, authenticated;
grant execute on function public.task_time_summary(uuid) to authenticated;
