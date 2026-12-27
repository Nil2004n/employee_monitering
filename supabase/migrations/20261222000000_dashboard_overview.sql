-- Dashboard summary, cross-workspace task list, cross-workspace people list, and a recorded completion date for tasks. APPLIED to the hosted project on 2026-12-27.
-- Needs 20261217 (statuses, assignees, workspace lifecycle) and 20261218 (display names).
-- Nothing here gives a client a table privilege: every read is a SECURITY DEFINER function that answers for the signed-in caller only and repeats the visibility rule of the
-- single-workspace function it generalises (task_list, hub_people, mon_timesheet). Deleted workspaces are invisible; archived ones are shown and marked.

-- ============================== 1. tasks.completed_at ==============================
-- Set when a task's status becomes Completed (by an accepted review or by an Owner/Admin), cleared if it leaves Completed again. Tasks already completed get the time of the event
-- that completed them (the latest "accepted" review or Completed status change in the history), else their last update.
alter table public.tasks add column if not exists completed_at timestamptz;
update public.tasks t set completed_at = coalesce(
    (select max(ev.created_at) from public.task_events ev where ev.task_id = t.id and ((ev.kind = 'status_changed' and ev.detail->>'to' = 'completed') or (ev.kind = 'reviewed' and ev.detail->>'decision' = 'accepted'))),
    t.updated_at)
  where t.status = 'completed' and t.completed_at is null;
create or replace function public.tasks_completed_at() returns trigger language plpgsql set search_path = '' as $$
begin
  if tg_op = 'INSERT' then
    if new.status = 'completed' and new.completed_at is null then new.completed_at := now(); end if;
  elsif tg_op = 'UPDATE' then
    if new.status = 'completed' and old.status is distinct from 'completed' then new.completed_at := now();
    elsif new.status <> 'completed' and old.status = 'completed' then new.completed_at := null; end if;
  end if;
  return new;
end $$;
drop trigger if exists tasks_completed_at on public.tasks;
create trigger tasks_completed_at before insert or update on public.tasks for each row execute function public.tasks_completed_at();

-- ============================== 2. the caller's live memberships, one place ==============================
create or replace function public.my_live_workspaces()
returns table (wid uuid, wname text, wrole text, me uuid, tz text, archived boolean, mgr boolean)
language sql stable security definer set search_path = '' as $$
  select w.id, w.name, m.role, m.employee_id, public.mon_tz(w.id), w.archived_at is not null, m.role in ('owner', 'manager')
  from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
  where e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null
$$;

-- ============================== 3. dash_overview ==============================
-- One call for the dashboard. For each live workspace of the caller, about the tasks the caller is ASSIGNED to (the dashboard is personal):
--   counts: total, open, overdue, due_today (in the workspace's own time zone), by_status, completed this month and last month (by completed_at, in that time zone);
--   monthly: the last p_months calendar months (workspace time zone), oldest first: tasks created, tasks completed, tracked work in ms (the caller's own timesheet, work time only);
--   days: the caller's tracked work per day for the last 180 days (days with a session only).
create or replace function public.dash_overview(p_months int default 6) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare r record; out jsonb := '[]'::jsonb; counts jsonb; monthly jsonb; days jsonb; today date; m0 date; i int; d0 date; chunk jsonb; mstart date; mend date; ms bigint;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if p_months is null or p_months < 1 or p_months > 12 then raise exception 'months must be between 1 and 12' using errcode = '22023'; end if;
  for r in select * from public.my_live_workspaces() order by wname, wid loop
    today := (now() at time zone r.tz)::date; m0 := date_trunc('month', today)::date;
    select jsonb_build_object(
        'total', count(*), 'open', count(*) filter (where t.status <> 'completed'),
        'overdue', count(*) filter (where t.status <> 'completed' and t.deadline is not null and t.deadline < now()),
        'due_today', count(*) filter (where t.status <> 'completed' and t.deadline is not null and t.deadline >= now() and (t.deadline at time zone r.tz)::date = today),
        'completed_this_month', count(*) filter (where t.completed_at is not null and date_trunc('month', t.completed_at at time zone r.tz)::date = m0),
        'completed_last_month', count(*) filter (where t.completed_at is not null and date_trunc('month', t.completed_at at time zone r.tz)::date = (m0 - interval '1 month')::date),
        'by_status', jsonb_build_object('todo', count(*) filter (where t.status = 'todo'), 'in_progress', count(*) filter (where t.status = 'in_progress'), 'in_review', count(*) filter (where t.status = 'in_review'),
                                        'on_hold', count(*) filter (where t.status = 'on_hold'), 'completed', count(*) filter (where t.status = 'completed')))
      into counts
      from public.tasks t where t.workspace_id = r.wid and exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = r.me);
    monthly := '[]'::jsonb;
    for i in reverse (p_months - 1)..0 loop
      mstart := (m0 - make_interval(months => i))::date; mend := (mstart + interval '1 month')::date;
      select coalesce(sum(x.work_ms), 0)::bigint into ms from public.mon_timesheet(r.wid, r.me, mstart, (mend - 1)) x;
      monthly := monthly || jsonb_build_object('month', to_char(mstart, 'YYYY-MM'),
        'created', (select count(*) from public.tasks t where t.workspace_id = r.wid and t.created_at >= (mstart::timestamp at time zone r.tz) and t.created_at < (mend::timestamp at time zone r.tz)
                      and exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = r.me)),
        'completed', (select count(*) from public.tasks t where t.workspace_id = r.wid and t.completed_at >= (mstart::timestamp at time zone r.tz) and t.completed_at < (mend::timestamp at time zone r.tz)
                      and exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = r.me)),
        'tracked_ms', ms);
    end loop;
    days := '[]'::jsonb;
    for i in 0..2 loop
      d0 := today - 179 + i * 60;
      select coalesce(jsonb_agg(jsonb_build_object('day', x.day, 'ms', x.work_ms) order by x.day), '[]'::jsonb) into chunk from public.mon_timesheet(r.wid, r.me, d0, d0 + 59) x where x.work_ms > 0;
      days := days || chunk;
    end loop;
    out := out || jsonb_build_object('workspace_id', r.wid, 'name', r.wname, 'role', r.wrole, 'archived', r.archived, 'timezone', r.tz, 'is_manager', r.mgr, 'my_employee_id', r.me,
                                     'counts', counts, 'monthly', monthly, 'days', days);
  end loop;
  return jsonb_build_object('generated_at', now(), 'workspaces', out);
end $$;

-- ============================== 4. task_list_all ==============================
-- p_scope: 'assigned' (tasks I am an assignee of), 'managed' (every task of the workspaces where I am Owner or Admin), 'all' (both). Filters: workspace, status, search (title or
-- instructions, literal), sort deadline (open first, soonest first) | newest | oldest | priority | title | status | workspace. total_count is the number of matches before paging.
create or replace function public.task_list_all(p_scope text default 'assigned', p_workspace uuid default null, p_status text default null, p_search text default null,
                                                p_sort text default 'deadline', p_limit int default 25, p_offset int default 0)
returns table (task_id uuid, workspace_id uuid, workspace_name text, workspace_role text, workspace_timezone text, workspace_archived boolean, title text, assignee_id uuid, assignee_email text,
               deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, completed_at timestamptz, is_assignee boolean, priority text,
               estimated_hours numeric, status text, assignees jsonb, total_count bigint)
language plpgsql stable security definer set search_path = '' as $$
declare q text := nullif(btrim(coalesce(p_search, '')), ''); pat text; srt text := coalesce(p_sort, 'deadline'); sc text := coalesce(p_scope, 'assigned');
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if sc not in ('assigned', 'managed', 'all') then raise exception 'unknown scope' using errcode = '22023'; end if;
  if p_status is not null and p_status not in ('todo', 'in_progress', 'in_review', 'on_hold', 'completed') then raise exception 'unknown status' using errcode = '22023'; end if;
  if srt not in ('deadline', 'newest', 'oldest', 'priority', 'title', 'status', 'workspace') then raise exception 'unknown sort order' using errcode = '22023'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  if p_offset is null or p_offset < 0 or p_offset > 10000 then raise exception 'offset must be between 0 and 10000' using errcode = '22023'; end if;
  if q is not null and char_length(q) > 100 then raise exception 'search text is at most 100 characters' using errcode = '22023'; end if;
  if q is not null then pat := '%' || replace(replace(replace(q, '\', '\\'), '%', '\%'), '_', '\_') || '%'; end if;
  return query
    select t.id, mw.wid, mw.wname, mw.wrole, mw.tz, mw.archived, t.title, t.assignee_employee_id, e.email, t.deadline, t.state, t.revision_count, t.created_at, t.updated_at, t.completed_at,
           exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = mw.me), t.priority, t.estimated_hours, t.status,
           (select coalesce(jsonb_agg(jsonb_build_object('id', ae.id, 'email', ae.email) order by ae.email), '[]'::jsonb) from public.task_assignees a join public.employees ae on ae.id = a.employee_id where a.task_id = t.id),
           count(*) over ()
    from public.my_live_workspaces() mw
    join public.tasks t on t.workspace_id = mw.wid
    join public.employees e on e.id = t.assignee_employee_id
    where (p_workspace is null or mw.wid = p_workspace)
      and (case sc when 'assigned' then exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = mw.me)
                   when 'managed' then mw.mgr
                   else mw.mgr or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = mw.me) end)
      and (p_status is null or t.status = p_status)
      and (pat is null or t.title ilike pat escape '\' or t.instructions ilike pat escape '\')
    order by case when srt = 'deadline' then (t.status = 'completed')::int end asc,
             case when srt = 'deadline' then t.deadline end asc nulls last,
             case when srt = 'oldest' then t.created_at end asc,
             case when srt = 'title' then lower(t.title) end asc,
             case when srt = 'priority' then array_position(array['urgent', 'high', 'medium', 'low'], t.priority) end asc,
             case when srt = 'status' then array_position(array['in_progress', 'todo', 'in_review', 'on_hold', 'completed'], t.status) end asc,
             case when srt = 'workspace' then lower(mw.wname) end asc,
             t.created_at desc, t.id
    limit p_limit offset p_offset;
end $$;

-- ============================== 5. people_all ==============================
-- The people the caller can see across workspaces (the hub_people rule: an Owner or Admin sees every member of a workspace they manage; anyone else sees the Owner, the Admins and
-- themselves), with search on name or email, an optional workspace filter, and paging. One row per person per workspace.
create or replace function public.people_all(p_search text default null, p_workspace uuid default null, p_limit int default 25, p_offset int default 0)
returns table (employee_id uuid, workspace_id uuid, workspace_name text, email text, display_name text, role text, joined_at timestamptz, is_me boolean, can_manage boolean, total_count bigint)
language plpgsql stable security definer set search_path = '' as $$
declare q text := nullif(btrim(coalesce(p_search, '')), ''); pat text;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  if p_offset is null or p_offset < 0 or p_offset > 10000 then raise exception 'offset must be between 0 and 10000' using errcode = '22023'; end if;
  if q is not null and char_length(q) > 100 then raise exception 'search text is at most 100 characters' using errcode = '22023'; end if;
  if q is not null then pat := '%' || replace(replace(replace(q, '\', '\\'), '%', '\%'), '_', '\_') || '%'; end if;
  return query
    select pe.id, mw.wid, mw.wname, pe.email, pe.display_name, pm.role, pm.created_at, pe.id = mw.me, mw.mgr, count(*) over ()
    from public.my_live_workspaces() mw
    join public.workspace_members pm on pm.workspace_id = mw.wid
    join public.employees pe on pe.id = pm.employee_id
    join public.workspaces w on w.id = mw.wid and pe.tenant_id = w.tenant_id
    where (p_workspace is null or mw.wid = p_workspace)
      and (mw.mgr or pm.role in ('owner', 'manager') or pe.id = mw.me)
      and (pat is null or pe.email ilike pat escape '\' or pe.display_name ilike pat escape '\')
    order by lower(mw.wname), mw.wid, (pm.role = 'owner') desc, (pm.role = 'manager') desc, lower(coalesce(pe.display_name, pe.email)), pe.id
    limit p_limit offset p_offset;
end $$;

revoke execute on function public.tasks_completed_at(), public.my_live_workspaces(), public.dash_overview(int), public.task_list_all(text, uuid, text, text, text, int, int),
  public.people_all(text, uuid, int, int) from public, anon, authenticated;
grant execute on function public.dash_overview(int), public.task_list_all(text, uuid, text, text, text, int, int), public.people_all(text, uuid, int, int) to authenticated;
