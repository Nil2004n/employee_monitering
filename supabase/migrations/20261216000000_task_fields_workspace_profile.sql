-- Task priority and estimated hours; task search and sorting; workspace description, icon, colour and target date; task time per task and person.
-- APPLIED to the hosted project on 2026-12-23. Depends on the hub, monitoring-sessions, tasks, workspace-admin and task-time migrations (all already on the hosted project).
-- Additive: new columns with safe defaults (existing tasks become priority 'medium' with no estimate; existing workspaces get no description, icon, colour or date).
-- Three functions change SIGNATURE by gaining optional trailing parameters (task_create, task_list, ws_create) and one gains output columns (hub_my_workspaces): the old
-- signatures are dropped and re-created with the same checks and the same grants (default deny, authenticated only), so a caller using the old argument lists keeps working.
-- Nothing is added that a client can write directly: no new table grants, every write is a SECURITY DEFINER function with an explicit caller check, as before.

-- ============================== 1. tasks: priority and estimated hours ==============================
alter table public.tasks
  add column if not exists priority text not null default 'medium' check (priority in ('urgent', 'high', 'medium', 'low')),
  add column if not exists estimated_hours numeric(6, 2) check (estimated_hours is null or (estimated_hours > 0 and estimated_hours <= 1000));

-- Like the deadline and the text, priority and estimate are fixed once a task is published (task editing is out of scope; see TASKS_CONTRACT.md).
create or replace function public.tasks_guard() returns trigger language plpgsql as $$
begin
  if new.id is distinct from old.id or new.workspace_id is distinct from old.workspace_id or new.assignee_employee_id is distinct from old.assignee_employee_id
     or new.created_by_employee_id is distinct from old.created_by_employee_id or new.title is distinct from old.title or new.instructions is distinct from old.instructions
     or new.deadline is distinct from old.deadline or new.created_at is distinct from old.created_at
     or new.priority is distinct from old.priority or new.estimated_hours is distinct from old.estimated_hours then
    raise exception 'a task''s assignment, deadline, priority, estimate and text are fixed after creation' using errcode = '42501'; end if;
  new.updated_at := now(); return new;
end $$;

drop function if exists public.task_create(uuid, uuid, text, text, timestamptz);
create or replace function public.task_create(p_workspace uuid, p_assignee uuid, p_title text, p_instructions text, p_deadline timestamptz default null,
                                              p_priority text default 'medium', p_estimated_hours numeric default null) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); new_id uuid;
begin
  if me is null or not public.is_workspace_manager(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_assignee = me then raise exception 'a task is assigned to someone other than its author' using errcode = '42501'; end if;
  if not exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                 where m.workspace_id = p_workspace and m.employee_id = p_assignee and e.tenant_id = w.tenant_id) then raise exception 'the assignee is not a member of this workspace' using errcode = '42501'; end if;
  if p_deadline is not null and p_deadline <= now() then raise exception 'the deadline must be in the future' using errcode = '22023'; end if;
  if p_priority is null or p_priority not in ('urgent', 'high', 'medium', 'low') then raise exception 'the priority must be urgent, high, medium or low' using errcode = '22023'; end if;
  if p_estimated_hours is not null and (p_estimated_hours <= 0 or p_estimated_hours > 1000 or p_estimated_hours <> round(p_estimated_hours, 2)) then
    raise exception 'the estimate must be more than 0 and at most 1000 hours, with at most two decimals' using errcode = '22023'; end if;
  insert into public.tasks (workspace_id, assignee_employee_id, created_by_employee_id, title, instructions, deadline, priority, estimated_hours)
    values (p_workspace, p_assignee, me, p_title, p_instructions, p_deadline, p_priority, p_estimated_hours) returning id into new_id;
  return new_id;
end $$;

-- Search and sorting. p_search matches the title or the instructions, ignoring case; % _ and \ in it are ordinary characters.
-- p_sort: newest (default) | oldest | deadline (soonest first, no deadline last) | priority (urgent first) | title | state (needs-action first).
-- Paging: p_before (keyset on the creation time) works with the newest-first order only; every order can page with p_offset.
drop function if exists public.task_list(uuid, uuid, text, int, timestamptz);
create or replace function public.task_list(p_workspace uuid, p_assignee uuid default null, p_state text default null, p_limit int default 25, p_before timestamptz default null,
                                            p_search text default null, p_sort text default 'newest', p_offset int default 0)
returns table (task_id uuid, title text, assignee_id uuid, assignee_email text, deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, is_assignee boolean,
               priority text, estimated_hours numeric)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); mgr boolean := public.is_workspace_manager(p_workspace);
        q text := nullif(btrim(coalesce(p_search, '')), ''); pat text; srt text := coalesce(p_sort, 'newest');
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  if p_state is not null and p_state not in ('assigned', 'submitted', 'changes_requested', 'accepted') then raise exception 'unknown state' using errcode = '22023'; end if;
  if srt not in ('newest', 'oldest', 'deadline', 'priority', 'title', 'state') then raise exception 'unknown sort order' using errcode = '22023'; end if;
  if p_offset is null or p_offset < 0 or p_offset > 10000 then raise exception 'offset must be between 0 and 10000' using errcode = '22023'; end if;
  if q is not null and char_length(q) > 100 then raise exception 'search text is at most 100 characters' using errcode = '22023'; end if;
  if p_before is not null and srt <> 'newest' then raise exception 'paging by date works only with the newest-first order; use an offset' using errcode = '22023'; end if;
  if q is not null then pat := '%' || replace(replace(replace(q, '\', '\\'), '%', '\%'), '_', '\_') || '%'; end if;
  return query
    select t.id, t.title, t.assignee_employee_id, e.email, t.deadline, t.state, t.revision_count, t.created_at, t.updated_at, t.assignee_employee_id = me, t.priority, t.estimated_hours
    from public.tasks t join public.employees e on e.id = t.assignee_employee_id
    where t.workspace_id = p_workspace and (mgr or t.assignee_employee_id = me) and (p_assignee is null or t.assignee_employee_id = p_assignee)
      and (p_state is null or t.state = p_state) and (p_before is null or t.created_at < p_before)
      and (pat is null or t.title ilike pat escape '\' or t.instructions ilike pat escape '\')
    order by case when srt = 'oldest' then t.created_at end asc,
             case when srt = 'title' then lower(t.title) end asc,
             case when srt = 'deadline' then t.deadline end asc nulls last,
             case when srt = 'priority' then array_position(array['urgent', 'high', 'medium', 'low'], t.priority) end asc,
             case when srt = 'state' then array_position(array['changes_requested', 'assigned', 'submitted', 'accepted'], t.state) end asc,
             t.created_at desc, t.id
    limit p_limit offset p_offset;
end $$;

create or replace function public.task_detail(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid; mgr boolean; assignee boolean;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id); assignee := exists (select 1 from public.employees e where e.id = t.assignee_employee_id and e.auth_user_id = auth.uid());
  if not (assignee or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  return jsonb_build_object('task_id', t.id, 'workspace_id', t.workspace_id, 'title', t.title, 'instructions', t.instructions, 'deadline', t.deadline, 'state', t.state, 'revision_count', t.revision_count, 'priority', t.priority, 'estimated_hours', t.estimated_hours,
    'created_at', t.created_at, 'updated_at', t.updated_at, 'timezone', public.mon_tz(t.workspace_id),
    'assignee_email', (select e.email from public.employees e where e.id = t.assignee_employee_id), 'author_email', (select e.email from public.employees e where e.id = t.created_by_employee_id),
    'is_assignee', assignee, 'can_submit', assignee and public.is_workspace_member(t.workspace_id) and t.state in ('assigned', 'changes_requested'),
    'can_review', mgr and me is distinct from t.assignee_employee_id and t.state = 'submitted',
    'revisions', coalesce((select jsonb_agg(jsonb_build_object('submission_id', s.id, 'revision', s.revision, 'note', s.note, 'links', s.links, 'session_id', s.session_id, 'submitted_at', s.submitted_at,
        'review', case when r.id is null then null else jsonb_build_object('decision', r.decision, 'feedback', r.feedback, 'reviewer_email', (select e.email from public.employees e where e.id = r.reviewer_employee_id), 'reviewed_at', r.reviewed_at) end) order by s.revision)
      from public.task_submissions s left join public.task_reviews r on r.submission_id = s.id where s.task_id = t.id), '[]'::jsonb));
end $$;

-- ============================== 2. workspaces: description, icon, colour, target date ==============================
alter table public.workspaces
  add column if not exists description text check (description is null or char_length(description) between 1 and 500),
  add column if not exists icon text check (icon is null or icon in ('folder', 'rocket', 'book', 'chart', 'code', 'people', 'star', 'flag', 'bolt', 'leaf', 'shield', 'globe')),
  add column if not exists color text check (color is null or color ~ '^#[0-9a-f]{6}$'),
  add column if not exists target_date date check (target_date is null or target_date between date '2000-01-01' and date '2100-12-31');

-- One place for the rules, used by ws_create and ws_profile_update. Plain text only; the icon is a name from a fixed list (the page draws the glyph), the colour is #rrggbb.
create or replace function public.ws_profile_check(p_description text, p_icon text, p_color text, p_target_date date) returns void
language plpgsql immutable set search_path = '' as $$
begin
  if p_description is not null and char_length(btrim(p_description)) > 500 then raise exception 'the description is at most 500 characters' using errcode = '22023'; end if;
  if p_icon is not null and p_icon not in ('folder', 'rocket', 'book', 'chart', 'code', 'people', 'star', 'flag', 'bolt', 'leaf', 'shield', 'globe') then raise exception 'unknown icon' using errcode = '22023'; end if;
  if p_color is not null and p_color !~* '^#[0-9a-f]{6}$' then raise exception 'the colour must look like #1a2b3c' using errcode = '22023'; end if;
  if p_target_date is not null and p_target_date not between date '2000-01-01' and date '2100-12-31' then raise exception 'the target date is out of range' using errcode = '22023'; end if;
end $$;

drop function if exists public.ws_create(text, text);
create or replace function public.ws_create(p_name text, p_slug text, p_description text default null, p_icon text default null, p_color text default null, p_target_date date default null) returns uuid
language plpgsql security definer set search_path = '' as $$
declare uid uuid := auth.uid(); nm text := btrim(coalesce(p_name, '')); sl text := lower(btrim(coalesce(p_slug, ''))); mail text; emp uuid; ten uuid; n int; w uuid;
begin
  if uid is null then raise exception 'sign in first' using errcode = '42501'; end if;
  perform pg_advisory_xact_lock(hashtext(uid::text));
  select u.email into mail from auth.users u where u.id = uid and u.email_confirmed_at is not null;
  if mail is null then raise exception 'confirm your email address before creating a workspace' using errcode = '42501'; end if;
  if char_length(nm) not between 1 and 80 then raise exception 'the workspace name must be 1 to 80 characters' using errcode = '22023'; end if;
  perform public.ws_profile_check(p_description, p_icon, p_color, p_target_date);
  if sl !~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$' then raise exception 'the identifier must be 3 to 40 lowercase letters, digits or hyphens' using errcode = '22023'; end if;
  select count(*) into n from public.employees e where e.auth_user_id = uid;
  if n > 1 then raise exception 'this account has more than one employee record; contact the administrator' using errcode = '55000'; end if;
  if n = 1 then select e.id, e.tenant_id into emp, ten from public.employees e where e.auth_user_id = uid;
  else
    insert into public.tenants (name) values (nm) returning id into ten;
    insert into public.employees (tenant_id, auth_user_id, email) values (ten, uid, mail) returning id into emp;
  end if;
  if (select count(*) from public.workspace_members m where m.employee_id = emp and m.role = 'owner') >= 10 then raise exception 'you already own the maximum of 10 workspaces' using errcode = '22023'; end if;
  begin
    insert into public.workspaces (tenant_id, code, name, description, icon, color, target_date) values (ten, upper(sl), nm, nullif(btrim(coalesce(p_description, '')), ''), p_icon, lower(p_color), p_target_date) returning id into w;
  exception when unique_violation then raise exception 'that workspace identifier is already taken' using errcode = '23505'; end;
  insert into public.workspace_members (workspace_id, employee_id, role, monitoring_access) values (w, emp, 'owner', false);
  return w;
end $$;

-- Owner or Admin (the same people who may change the name and timezone) replace all four fields at once; null clears a field.
create or replace function public.ws_profile_update(p_workspace uuid, p_description text, p_icon text, p_color text, p_target_date date) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if not public.is_workspace_manager(p_workspace) then raise exception 'not permitted' using errcode = '42501'; end if;
  perform public.ws_profile_check(p_description, p_icon, p_color, p_target_date);
  update public.workspaces set description = nullif(btrim(coalesce(p_description, '')), ''), icon = p_icon, color = lower(p_color), target_date = p_target_date where id = p_workspace;
end $$;

create or replace function public.ws_settings(p_workspace uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return (select jsonb_build_object('name', w.name, 'identifier', w.code, 'timezone', public.mon_tz(w.id), 'can_edit', public.is_workspace_manager(w.id),
                                    'description', w.description, 'icon', w.icon, 'color', w.color, 'target_date', w.target_date) from public.workspaces w where w.id = p_workspace);
end $$;

drop function if exists public.hub_my_workspaces();
create or replace function public.hub_my_workspaces()
returns table (workspace_id uuid, name text, clock_in_code text, role text, joined_at timestamptz, description text, icon text, color text, target_date date)
language sql stable security definer set search_path = '' as $$
  select w.id, w.name, w.code, m.role, m.created_at, w.description, w.icon, w.color, w.target_date
  from public.workspace_members m
  join public.employees e on e.id = m.employee_id
  join public.workspaces w on w.id = m.workspace_id
  where e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id
  order by w.name
$$;

-- ============================== 3. task time per task and person ==============================
-- The same reading as task_time_summary (a span runs from a TASK_START to its TASK_STOP, a break, the clock-out or another task's start; an unfinished span is reported
-- as open and never counted), for every task of a workspace at once. Internal: clients call task_time_report, which checks access.
create or replace function public.task_spans(p_workspace uuid, p_employee uuid, p_from timestamptz, p_to timestamptz)
returns table (task_text text, emp uuid, span_start timestamptz, span_end timestamptz, is_open boolean)
language plpgsql stable security definer set search_path = '' as $$
declare r record; cur_session uuid; cur_emp uuid; cur_task text; started timestamptz;
begin
  for r in
    select e.session_id as sid, s.employee_id as eid, e.type as etype, e.at as eat, e.reason as ereason
    from public.session_events e join public.work_sessions s on s.id = e.session_id
    where s.workspace_id = p_workspace and (p_employee is null or s.employee_id = p_employee)
      and (p_to is null or s.clock_in_at < p_to) and (p_from is null or coalesce(s.clock_out_at, now()) >= p_from)
      and e.type in ('TASK_START', 'TASK_STOP', 'BREAK_START', 'CLOCK_OUT')
    order by s.employee_id, e.session_id, e.at, e.created_at, e.id
  loop
    if cur_session is distinct from r.sid then
      if started is not null then return query select cur_task, cur_emp, started, null::timestamptz, true; end if;   -- the session ended with no end for this span: open, not counted
      started := null; cur_task := null; cur_session := r.sid; cur_emp := r.eid;
    end if;
    if r.etype = 'TASK_START' then
      if started is not null and cur_task is distinct from r.ereason then
        return query select cur_task, cur_emp, started, r.eat, false; started := null; end if;
      if started is null then started := r.eat; cur_task := r.ereason; end if;
    elsif started is not null and (r.etype in ('BREAK_START', 'CLOCK_OUT') or (r.etype = 'TASK_STOP' and r.ereason = cur_task)) then
      return query select cur_task, cur_emp, started, r.eat, false; started := null; cur_task := null;
    end if;
  end loop;
  if started is not null then return query select cur_task, cur_emp, started, null::timestamptz, true; end if;
end $$;

-- Time per task and person in a workspace, optionally for one person, one task and a time range (spans are clipped to the range).
-- Who sees what: with p_employee, only someone who may read that person's monitoring records (the person, or an Owner/Admin with monitoring access to a current member);
-- without it, an Owner/Admin with monitoring access sees every current member, anyone else sees only their own rows. Only a task that is really assigned to that person
-- in this workspace is reported, so an event naming someone else's task id counts for nobody. Open spans are flagged (when they STARTED inside the range) and never counted;
-- a task with nothing counted and nothing flagged in the range is not listed.
create or replace function public.task_time_report(p_workspace uuid, p_employee uuid default null, p_task uuid default null, p_from timestamptz default null, p_to timestamptz default null)
returns table (task_id uuid, title text, employee_id uuid, employee_email text, total_ms bigint, span_count int, has_open_span boolean)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); who uuid := p_employee; everyone boolean := false;
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_from is not null and p_to is not null and (p_to <= p_from or p_to - p_from > interval '366 days') then raise exception 'the time range must be positive and at most 366 days' using errcode = '22023'; end if;
  if who is not null then
    if not public.mon_can_read(p_workspace, who) then raise exception 'no access to these records' using errcode = '42501'; end if;
  elsif public.is_workspace_monitor(p_workspace) then everyone := true;
  else who := me; end if;
  return query
    with sp as (
      select s.task_text, s.emp, s.is_open,
             case when s.is_open then null else extract(epoch from (least(s.span_end, coalesce(p_to, s.span_end)) - greatest(s.span_start, coalesce(p_from, s.span_start)))) * 1000 end as ms,
             (s.is_open and (p_from is null or s.span_start >= p_from) and (p_to is null or s.span_start < p_to)) as open_in_range
      from public.task_spans(p_workspace, case when everyone then null else who end, p_from, p_to) s
      where s.task_text ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
    )
    select t.id, t.title, t.assignee_employee_id, e.email,
           coalesce(sum(sp.ms) filter (where sp.ms > 0), 0)::bigint, (count(*) filter (where not sp.is_open and sp.ms > 0))::int, coalesce(bool_or(sp.open_in_range), false)
    from sp
    join public.tasks t on t.id = sp.task_text::uuid and t.workspace_id = p_workspace and t.assignee_employee_id = sp.emp and (p_task is null or t.id = p_task)
    join public.employees e on e.id = t.assignee_employee_id
    join public.workspace_members m on m.workspace_id = p_workspace and m.employee_id = t.assignee_employee_id
    group by t.id, t.title, t.assignee_employee_id, e.email
    having coalesce(sum(sp.ms) filter (where sp.ms > 0), 0) > 0 or coalesce(bool_or(sp.open_in_range), false)
    order by 5 desc, t.title, t.id
    limit 500;
end $$;

-- ============================== grants: default deny, authenticated only ==============================
revoke execute on function public.tasks_guard(), public.task_create(uuid, uuid, text, text, timestamptz, text, numeric), public.task_list(uuid, uuid, text, int, timestamptz, text, text, int),
  public.task_detail(uuid), public.ws_profile_check(text, text, text, date), public.ws_create(text, text, text, text, text, date), public.ws_profile_update(uuid, text, text, text, date),
  public.ws_settings(uuid), public.hub_my_workspaces(), public.task_spans(uuid, uuid, timestamptz, timestamptz), public.task_time_report(uuid, uuid, uuid, timestamptz, timestamptz)
  from public, anon, authenticated;
grant execute on function public.task_create(uuid, uuid, text, text, timestamptz, text, numeric), public.task_list(uuid, uuid, text, int, timestamptz, text, text, int), public.task_detail(uuid),
  public.ws_create(text, text, text, text, text, date), public.ws_profile_update(uuid, text, text, text, date), public.ws_settings(uuid), public.hub_my_workspaces(),
  public.task_time_report(uuid, uuid, uuid, timestamptz, timestamptz) to authenticated;
