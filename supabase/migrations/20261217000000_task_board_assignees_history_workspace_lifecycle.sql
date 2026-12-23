-- Task statuses (To Do, In Progress, In Review, On Hold, Completed) for a board; several assignees per task; a task activity history;
-- workspace archive and delete (soft delete, restorable for 30 days).
-- APPLIED to the hosted project on 2026-12-23. Depends on every earlier migration, including 20261216000000_task_fields_workspace_profile.sql (also not applied).
-- One transaction: it either applies completely or not at all. Existing data is carried over: every task keeps its first assignee (now row one of task_assignees),
-- and gets the status that matches its workflow state (assigned -> To Do, changes requested -> In Progress, submitted -> In Review, accepted -> Completed);
-- a "created / assigned / submitted / reviewed" history is rebuilt from the existing rows with their original times.
-- Nothing here gives a client a table privilege: every write is a SECURITY DEFINER function with an explicit caller check, as before.
--
-- How the two ideas of "state" fit together (decision recorded in supabase/TASKS_CONTRACT.md):
--   * tasks.state is the delivery workflow that already existed (assigned -> submitted -> accepted / changes_requested), driven by submit and review.
--   * tasks.status is the board column. ONLY an Owner or Admin sets it by hand (task_set_status). Collaborators never change a status directly; the two
--     workflow actions move it as a consequence: submitting a revision puts the task In Review, a review moves it to Completed (accepted) or In Progress (changes requested).
--   * a task that is On Hold, In Review or Completed cannot receive a submission, and the desktop tool does not start its timer. An accepted task is final.

-- ============================== 0. workspace lifecycle columns, and every helper made aware of deleted workspaces ==============================
alter table public.workspaces add column if not exists archived_at timestamptz, add column if not exists deleted_at timestamptz;

-- A deleted workspace is invisible: the access helpers all answer "no" for it, so every function that asks them refuses (reads and writes alike).
create or replace function public.is_workspace_member(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null)
$$;
create or replace function public.is_workspace_manager(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role in ('owner', 'manager') and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null)
$$;
create or replace function public.workspace_employee_id(p_workspace uuid) returns uuid
language sql stable security definer set search_path = '' as $$
  select e.id
  from public.workspace_members m
  join public.employees e on e.id = m.employee_id
  join public.workspaces w on w.id = m.workspace_id
  where m.workspace_id = p_workspace and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null
$$;
create or replace function public.is_workspace_monitor(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role in ('owner', 'manager') and coalesce(m.monitoring_access, true)
      and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null)
$$;
create or replace function public.mon_can_read(p_workspace uuid, p_employee uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.employees e
    join public.workspaces w on w.id = p_workspace
    where e.id = p_employee and e.tenant_id = w.tenant_id and w.deleted_at is null
      and (e.auth_user_id = auth.uid()
           or (public.is_workspace_monitor(p_workspace)
               and exists (select 1 from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = p_employee)))
  )
$$;
create or replace function public.ws_can_read_work(p_workspace uuid, p_employee uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.employees e
    join public.workspaces w on w.id = p_workspace
    where e.id = p_employee and e.tenant_id = w.tenant_id and w.deleted_at is null
      and (e.auth_user_id = auth.uid()
           or (public.is_workspace_manager(p_workspace)
               and exists (select 1 from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = p_employee)))
  )
$$;

-- ============================== 1. status ==============================
alter table public.tasks add column if not exists status text not null default 'todo' check (status in ('todo', 'in_progress', 'in_review', 'on_hold', 'completed'));
update public.tasks set status = case state when 'assigned' then 'todo' when 'changes_requested' then 'in_progress' when 'submitted' then 'in_review' else 'completed' end;

-- ============================== 2. several assignees ==============================
create table if not exists public.task_assignees (
  task_id uuid not null references public.tasks(id), employee_id uuid not null references public.employees(id), assigned_at timestamptz not null default now(),
  primary key (task_id, employee_id)
);
create index if not exists task_assignees_employee on public.task_assignees (employee_id);
alter table public.task_assignees enable row level security;
revoke all on table public.task_assignees from anon, authenticated;            -- default deny: no policy, no privilege
insert into public.task_assignees (task_id, employee_id, assigned_at) select t.id, t.assignee_employee_id, t.created_at from public.tasks t on conflict do nothing;
drop trigger if exists task_assignees_append_only on public.task_assignees;
create trigger task_assignees_append_only before update or delete on public.task_assignees for each row execute function public.tasks_append_only();   -- who a task is assigned to is fixed after creation
alter table public.task_submissions add column if not exists submitted_by_employee_id uuid references public.employees(id);   -- null on revisions made before several assignees existed

-- ============================== 3. activity history ==============================
create table if not exists public.task_events (
  id uuid primary key default gen_random_uuid(), seq bigint generated always as identity, task_id uuid not null references public.tasks(id), workspace_id uuid not null references public.workspaces(id),
  actor_employee_id uuid references public.employees(id), kind text not null check (kind in ('created', 'assigned', 'status_changed', 'submitted', 'reviewed')),
  detail jsonb not null default '{}'::jsonb, created_at timestamptz not null default clock_timestamp()   -- not now(): several events of one action must keep their order (seq breaks any tie)
);
create index if not exists task_events_task on public.task_events (task_id, created_at desc, seq desc);
alter table public.task_events enable row level security;
revoke all on table public.task_events from anon, authenticated;
-- The history of what already exists, with its original times (feedback text is never copied into an event).
insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail, created_at)
  select t.id, t.workspace_id, t.created_by_employee_id, 'created', jsonb_build_object('priority', t.priority, 'estimated_hours', t.estimated_hours, 'deadline', t.deadline, 'status', 'todo'), t.created_at from public.tasks t;
insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail, created_at)
  select a.task_id, t.workspace_id, t.created_by_employee_id, 'assigned', jsonb_build_object('employee_id', a.employee_id, 'email', e.email), a.assigned_at from public.task_assignees a join public.tasks t on t.id = a.task_id join public.employees e on e.id = a.employee_id;
insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail, created_at)
  select s.task_id, t.workspace_id, t.assignee_employee_id, 'submitted', jsonb_build_object('revision', s.revision, 'submission_id', s.id), s.submitted_at from public.task_submissions s join public.tasks t on t.id = s.task_id;
insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail, created_at)
  select s.task_id, t.workspace_id, r.reviewer_employee_id, 'reviewed', jsonb_build_object('decision', r.decision, 'submission_id', s.id), r.reviewed_at from public.task_reviews r join public.task_submissions s on s.id = r.submission_id join public.tasks t on t.id = s.task_id;
drop trigger if exists task_events_append_only on public.task_events;
create trigger task_events_append_only before update or delete on public.task_events for each row execute function public.tasks_append_only();

create or replace function public.task_events_log() returns trigger language plpgsql security definer set search_path = '' as $$
declare wid uuid; tid uuid; k text; d jsonb;
begin
  if tg_table_name = 'tasks' then
    wid := new.workspace_id; tid := new.id;
    if tg_op = 'INSERT' then k := 'created'; d := jsonb_build_object('priority', new.priority, 'estimated_hours', new.estimated_hours, 'deadline', new.deadline, 'status', new.status);
    else k := 'status_changed'; d := jsonb_build_object('from', old.status, 'to', new.status, 'note', nullif(current_setting('keyring.task_note', true), '')); end if;
  elsif tg_table_name = 'task_assignees' then
    select t.workspace_id into wid from public.tasks t where t.id = new.task_id; tid := new.task_id; k := 'assigned';
    d := jsonb_build_object('employee_id', new.employee_id, 'email', (select e.email from public.employees e where e.id = new.employee_id));
  elsif tg_table_name = 'task_submissions' then
    select t.workspace_id into wid from public.tasks t where t.id = new.task_id; tid := new.task_id; k := 'submitted'; d := jsonb_build_object('revision', new.revision, 'submission_id', new.id);
  else
    select t.workspace_id, t.id into wid, tid from public.task_submissions s join public.tasks t on t.id = s.task_id where s.id = new.submission_id; k := 'reviewed';
    d := jsonb_build_object('decision', new.decision, 'submission_id', new.submission_id);
  end if;
  insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail) values (tid, wid, public.workspace_employee_id(wid), k, d);   -- the person acting (null for a system change)
  return null;
end $$;
drop trigger if exists task_events_created on public.tasks;
create trigger task_events_created after insert on public.tasks for each row execute function public.task_events_log();
drop trigger if exists task_events_status on public.tasks;
create trigger task_events_status after update of status on public.tasks for each row when (old.status is distinct from new.status) execute function public.task_events_log();
drop trigger if exists task_events_assigned on public.task_assignees;
create trigger task_events_assigned after insert on public.task_assignees for each row execute function public.task_events_log();
drop trigger if exists task_events_submitted on public.task_submissions;
create trigger task_events_submitted after insert on public.task_submissions for each row execute function public.task_events_log();
drop trigger if exists task_events_reviewed on public.task_reviews;
create trigger task_events_reviewed after insert on public.task_reviews for each row execute function public.task_events_log();

-- ============================== 4. functions ==============================
-- Publish: the first assignee as before, plus up to nine more (p_more_assignees). All must be members of the workspace, none the author.
drop function if exists public.task_create(uuid, uuid, text, text, timestamptz, text, numeric);
create or replace function public.task_create(p_workspace uuid, p_assignee uuid, p_title text, p_instructions text, p_deadline timestamptz default null,
                                              p_priority text default 'medium', p_estimated_hours numeric default null, p_more_assignees uuid[] default '{}') returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); new_id uuid; everyone uuid[]; a uuid;
begin
  if me is null or not public.is_workspace_manager(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_assignee is null then raise exception 'a task needs at least one assignee' using errcode = '22023'; end if;
  select array_agg(distinct x) into everyone from unnest(array[p_assignee] || coalesce(p_more_assignees, '{}'::uuid[])) x;
  if array_length(everyone, 1) > 10 then raise exception 'a task has at most 10 assignees' using errcode = '22023'; end if;
  foreach a in array everyone loop
    if a is null then raise exception 'an assignee is missing' using errcode = '22023'; end if;
    if a = me then raise exception 'a task is assigned to someone other than its author' using errcode = '42501'; end if;
    if not exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                   where m.workspace_id = p_workspace and m.employee_id = a and e.tenant_id = w.tenant_id) then raise exception 'the assignee is not a member of this workspace' using errcode = '42501'; end if;
  end loop;
  if p_deadline is not null and p_deadline <= now() then raise exception 'the deadline must be in the future' using errcode = '22023'; end if;
  if p_priority is null or p_priority not in ('urgent', 'high', 'medium', 'low') then raise exception 'the priority must be urgent, high, medium or low' using errcode = '22023'; end if;
  if p_estimated_hours is not null and (p_estimated_hours <= 0 or p_estimated_hours > 1000 or p_estimated_hours <> round(p_estimated_hours, 2)) then
    raise exception 'the estimate must be more than 0 and at most 1000 hours, with at most two decimals' using errcode = '22023'; end if;
  insert into public.tasks (workspace_id, assignee_employee_id, created_by_employee_id, title, instructions, deadline, priority, estimated_hours)
    values (p_workspace, p_assignee, me, p_title, p_instructions, p_deadline, p_priority, p_estimated_hours) returning id into new_id;
  insert into public.task_assignees (task_id, employee_id) select new_id, x from unnest(everyone) x;
  return new_id;
end $$;

-- The list: a task is visible to every one of its assignees and to the workspace's Owner and Admins. p_assignee finds tasks that person is ONE of the assignees of.
drop function if exists public.task_list(uuid, uuid, text, int, timestamptz, text, text, int);
create or replace function public.task_list(p_workspace uuid, p_assignee uuid default null, p_state text default null, p_limit int default 25, p_before timestamptz default null,
                                            p_search text default null, p_sort text default 'newest', p_offset int default 0, p_status text default null)
returns table (task_id uuid, title text, assignee_id uuid, assignee_email text, deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, is_assignee boolean,
               priority text, estimated_hours numeric, status text, assignees jsonb, workspace_archived boolean)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); mgr boolean := public.is_workspace_manager(p_workspace);
        q text := nullif(btrim(coalesce(p_search, '')), ''); pat text; srt text := coalesce(p_sort, 'newest');
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  if p_state is not null and p_state not in ('assigned', 'submitted', 'changes_requested', 'accepted') then raise exception 'unknown state' using errcode = '22023'; end if;
  if p_status is not null and p_status not in ('todo', 'in_progress', 'in_review', 'on_hold', 'completed') then raise exception 'unknown status' using errcode = '22023'; end if;
  if srt not in ('newest', 'oldest', 'deadline', 'priority', 'title', 'state', 'status') then raise exception 'unknown sort order' using errcode = '22023'; end if;
  if p_offset is null or p_offset < 0 or p_offset > 10000 then raise exception 'offset must be between 0 and 10000' using errcode = '22023'; end if;
  if q is not null and char_length(q) > 100 then raise exception 'search text is at most 100 characters' using errcode = '22023'; end if;
  if p_before is not null and srt <> 'newest' then raise exception 'paging by date works only with the newest-first order; use an offset' using errcode = '22023'; end if;
  if q is not null then pat := '%' || replace(replace(replace(q, '\', '\\'), '%', '\%'), '_', '\_') || '%'; end if;
  return query
    select t.id, t.title, t.assignee_employee_id, e.email, t.deadline, t.state, t.revision_count, t.created_at, t.updated_at,
           exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me), t.priority, t.estimated_hours, t.status,
           (select coalesce(jsonb_agg(jsonb_build_object('id', ae.id, 'email', ae.email) order by ae.email), '[]'::jsonb) from public.task_assignees a join public.employees ae on ae.id = a.employee_id where a.task_id = t.id),
           (w.archived_at is not null)
    from public.tasks t join public.employees e on e.id = t.assignee_employee_id join public.workspaces w on w.id = t.workspace_id
    where t.workspace_id = p_workspace and (mgr or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me))
      and (p_assignee is null or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = p_assignee))
      and (p_state is null or t.state = p_state) and (p_status is null or t.status = p_status) and (p_before is null or t.created_at < p_before)
      and (pat is null or t.title ilike pat escape '\' or t.instructions ilike pat escape '\')
    order by case when srt = 'oldest' then t.created_at end asc,
             case when srt = 'title' then lower(t.title) end asc,
             case when srt = 'deadline' then t.deadline end asc nulls last,
             case when srt = 'priority' then array_position(array['urgent', 'high', 'medium', 'low'], t.priority) end asc,
             case when srt = 'state' then array_position(array['changes_requested', 'assigned', 'submitted', 'accepted'], t.state) end asc,
             case when srt = 'status' then array_position(array['in_progress', 'todo', 'in_review', 'on_hold', 'completed'], t.status) end asc,
             t.created_at desc, t.id
    limit p_limit offset p_offset;
end $$;

create or replace function public.task_detail(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid; mgr boolean; assignee boolean;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id); assignee := exists (select 1 from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id and e.auth_user_id = auth.uid());
  if not (assignee or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  return jsonb_build_object('task_id', t.id, 'workspace_id', t.workspace_id, 'title', t.title, 'instructions', t.instructions, 'deadline', t.deadline, 'state', t.state, 'revision_count', t.revision_count, 'priority', t.priority, 'estimated_hours', t.estimated_hours, 'status', t.status,
    'assignees', (select coalesce(jsonb_agg(jsonb_build_object('id', e.id, 'email', e.email) order by e.email), '[]'::jsonb) from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id),
    'workspace_archived', (select w.archived_at is not null from public.workspaces w where w.id = t.workspace_id),
    'can_set_status', mgr and me is not null and t.state <> 'accepted',
    'created_at', t.created_at, 'updated_at', t.updated_at, 'timezone', public.mon_tz(t.workspace_id),
    'assignee_email', (select e.email from public.employees e where e.id = t.assignee_employee_id), 'author_email', (select e.email from public.employees e where e.id = t.created_by_employee_id),
    'is_assignee', assignee, 'can_submit', assignee and public.is_workspace_member(t.workspace_id) and t.state in ('assigned', 'changes_requested') and t.status in ('todo', 'in_progress'),
    'can_review', mgr and me is not null and not exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me) and t.state = 'submitted',
    'revisions', coalesce((select jsonb_agg(jsonb_build_object('submission_id', s.id, 'revision', s.revision, 'note', s.note, 'links', s.links, 'session_id', s.session_id, 'submitted_at', s.submitted_at, 'submitted_by_email', (select e.email from public.employees e where e.id = s.submitted_by_employee_id),
        'review', case when r.id is null then null else jsonb_build_object('decision', r.decision, 'feedback', r.feedback, 'reviewer_email', (select e.email from public.employees e where e.id = r.reviewer_employee_id), 'reviewed_at', r.reviewed_at) end) order by s.revision)
      from public.task_submissions s left join public.task_reviews r on r.submission_id = s.id where s.task_id = t.id), '[]'::jsonb));
end $$;

create or replace function public.task_submit(p_task uuid, p_expected_revision int, p_note text, p_links jsonb default '[]'::jsonb, p_session uuid default null) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; rev int; sid uuid; me uuid;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found or not exists (select 1 from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id and e.auth_user_id = auth.uid())
     or not public.is_workspace_member(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if t.state not in ('assigned', 'changes_requested') then raise exception 'this task is not open for a submission (state: %)', t.state using errcode = '55000'; end if;
  if t.status not in ('todo', 'in_progress') then raise exception 'this task is % and is not open for a submission', replace(t.status, '_', ' ') using errcode = '55000'; end if;
  if p_expected_revision is distinct from t.revision_count then raise exception 'this task changed since you opened it; reload and try again' using errcode = '40001'; end if;
  if not public.task_links_ok(coalesce(p_links, '[]'::jsonb)) then raise exception 'links must be https addresses of at most 258 characters, at most 5 of them' using errcode = '22023'; end if;
  if p_session is not null and not exists (select 1 from public.work_sessions s where s.id = p_session and s.employee_id = me and s.workspace_id = t.workspace_id) then
    raise exception 'the session is not one of yours in this workspace' using errcode = '42501'; end if;
  rev := t.revision_count + 1;
  insert into public.task_submissions (task_id, revision, note, links, session_id, submitted_by_employee_id) values (t.id, rev, p_note, coalesce(p_links, '[]'::jsonb), p_session, me) returning id into sid;
  update public.tasks set state = 'submitted', status = 'in_review', revision_count = rev where id = t.id;
  return jsonb_build_object('submission_id', sid, 'revision', rev);
end $$;

create or replace function public.task_review(p_submission uuid, p_decision text, p_feedback text default null) returns void
language plpgsql security definer set search_path = '' as $$
declare s public.task_submissions; t public.tasks; me uuid;
begin
  select * into s from public.task_submissions where id = p_submission;
  if not found then raise exception 'no access to this submission' using errcode = '42501'; end if;
  select * into t from public.tasks where id = s.task_id for update;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me) then raise exception 'no access to this submission' using errcode = '42501'; end if;
  if p_decision not in ('accepted', 'changes_requested') then raise exception 'decision must be accepted or changes_requested' using errcode = '22023'; end if;
  if t.state <> 'submitted' or s.revision <> t.revision_count then raise exception 'this revision is no longer the one awaiting review' using errcode = '40001'; end if;
  begin
    insert into public.task_reviews (submission_id, decision, feedback, reviewer_employee_id) values (s.id, p_decision, nullif(btrim(coalesce(p_feedback, '')), ''), me);
  exception when unique_violation then raise exception 'this submission has already been reviewed' using errcode = '40001'; end;
  update public.tasks set state = p_decision, status = case p_decision when 'accepted' then 'completed' else 'in_progress' end where id = t.id;
end $$;

-- Owners and Admins move a task between the board's columns. Collaborators cannot (they act through submit, which moves it In Review). An accepted task is final.
-- p_note (at most 500 characters) is kept in the activity history with the change. Setting the status a task already has changes and records nothing.
create or replace function public.task_set_status(p_task uuid, p_status text, p_note text default null) returns void
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if p_status is null or p_status not in ('todo', 'in_progress', 'in_review', 'on_hold', 'completed') then raise exception 'unknown status' using errcode = '22023'; end if;
  if p_note is not null and char_length(btrim(p_note)) > 500 then raise exception 'the note is at most 500 characters' using errcode = '22023'; end if;
  if t.state = 'accepted' then raise exception 'an accepted task is final: its status cannot change' using errcode = '55000'; end if;
  if t.status = p_status then return; end if;
  perform set_config('keyring.task_note', coalesce(btrim(p_note), ''), true);
  update public.tasks set status = p_status where id = t.id;
  perform set_config('keyring.task_note', '', true);
end $$;

-- Newest first. Readable by every assignee and by the workspace's Owner and Admins, exactly like the task itself.
create or replace function public.task_activity(p_task uuid, p_limit int default 50, p_before timestamptz default null)
returns table (id uuid, kind text, detail jsonb, actor_email text, created_at timestamptz, seq bigint)
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid;
begin
  select * into t from public.tasks tk where tk.id = p_task;   -- qualified: the output column is also called id
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if not (exists (select 1 from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id and e.auth_user_id = auth.uid())
          or (public.is_workspace_manager(t.workspace_id) and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 200 then raise exception 'limit must be between 1 and 200' using errcode = '22023'; end if;
  return query select ev.id, ev.kind, ev.detail, e.email, ev.created_at, ev.seq from public.task_events ev left join public.employees e on e.id = ev.actor_employee_id
    where ev.task_id = p_task and (p_before is null or ev.created_at < p_before) order by ev.created_at desc, ev.seq desc limit p_limit;
end $$;

-- Time on ONE task, across its assignees. The assignees' own time is read with the same spans as the team report (task_spans), so the two always agree.
-- A manager sees everyone's spans and a per-person total; a co-assignee sees only their OWN time (other people's timesheets stay private). An unfinished span is flagged, never counted.
create or replace function public.task_time_summary(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid; mgr boolean; mine boolean;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id);
  mine := exists (select 1 from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id and e.auth_user_id = auth.uid());
  if not (mine or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  return (
    with sp as (
      select s.emp, s.span_start, s.span_end, s.is_open from public.task_spans(t.workspace_id, null, null, null) s
      where s.task_text = p_task::text and exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = s.emp) and ((mgr and me is not null) or s.emp = me)
    ), closed as (
      select sp.emp, sp.span_start, sp.span_end, (extract(epoch from (sp.span_end - sp.span_start)) * 1000)::bigint as ms from sp where not sp.is_open and sp.span_end >= sp.span_start
    ), per as (
      select e.id as emp, e.email, coalesce((select sum(c.ms) from closed c where c.emp = e.id), 0)::bigint as tot, (select count(*) from closed c where c.emp = e.id)::int as n,
             coalesce((select bool_or(s2.is_open) from sp s2 where s2.emp = e.id), false) as op
      from public.employees e where e.id in (select sp.emp from sp)
    )
    select jsonb_build_object('task_id', t.id, 'total_ms', coalesce((select sum(c.ms) from closed c), 0)::bigint, 'span_count', (select count(*) from closed)::int,
      'has_open_span', coalesce((select bool_or(sp.is_open) from sp), false),
      'spans', coalesce((select jsonb_agg(jsonb_build_object('employee_email', e.email, 'start', c.span_start, 'end', c.span_end, 'ms', c.ms) order by c.span_start, e.email)
                         from (select * from closed order by span_start limit 200) c join public.employees e on e.id = c.emp), '[]'::jsonb),
      'by_person', coalesce((select jsonb_agg(jsonb_build_object('employee_id', per.emp, 'email', per.email, 'total_ms', per.tot, 'span_count', per.n, 'has_open_span', per.op) order by per.email) from per), '[]'::jsonb))
  );
end $$;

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
    select t.id, t.title, sp.emp, e.email,
           coalesce(sum(sp.ms) filter (where sp.ms > 0), 0)::bigint, (count(*) filter (where not sp.is_open and sp.ms > 0))::int, coalesce(bool_or(sp.open_in_range), false)
    from sp
    join public.tasks t on t.id = sp.task_text::uuid and t.workspace_id = p_workspace and exists (select 1 from public.task_assignees ta where ta.task_id = t.id and ta.employee_id = sp.emp) and (p_task is null or t.id = p_task)
    join public.employees e on e.id = sp.emp
    join public.workspace_members m on m.workspace_id = p_workspace and m.employee_id = sp.emp
    group by t.id, t.title, sp.emp, e.email
    having coalesce(sum(sp.ms) filter (where sp.ms > 0), 0) > 0 or coalesce(bool_or(sp.open_in_range), false)
    order by 5 desc, t.title, t.id
    limit 500;
end $$;

-- ============================== 5. work done together counts for every assignee ==============================
create or replace function public.portfolio_accepted(p_entry public.portfolio_entries) returns boolean
language sql stable security definer set search_path = '' as $$
  select p_entry.task_id is not null and exists (
    select 1 from public.tasks t join public.task_submissions s on s.task_id = t.id join public.task_reviews r on r.submission_id = s.id
    where t.id = p_entry.task_id and exists (select 1 from public.task_assignees ta where ta.task_id = t.id and ta.employee_id = p_entry.employee_id) and t.workspace_id = p_entry.workspace_id and t.state = 'accepted' and r.decision = 'accepted')
$$;

create or replace function public.portfolio_save(p_workspace uuid, p_id uuid, p_task uuid, p_display_name text, p_title text, p_contribution text, p_summary text, p_public_link text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.portfolio_me(p_workspace); rid uuid;
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_task is not null and not exists (select 1 from public.tasks t where t.id = p_task and t.workspace_id = p_workspace and exists (select 1 from public.task_assignees ta where ta.task_id = t.id and ta.employee_id = me)) then
    raise exception 'the task is not one of yours in this workspace' using errcode = '42501'; end if;
  if p_id is null then
    insert into public.portfolio_entries (employee_id, workspace_id, task_id, display_name, title, contribution, summary, public_link)
    values (me, p_workspace, p_task, nullif(btrim(coalesce(p_display_name, '')), ''), p_title, p_contribution, p_summary, nullif(p_public_link, '')) returning id into rid;
  else
    update public.portfolio_entries set task_id = p_task, display_name = nullif(btrim(coalesce(p_display_name, '')), ''), title = p_title, contribution = p_contribution, summary = p_summary,
           public_link = nullif(p_public_link, ''), status = 'draft', published_at = null, updated_at = now()
     where id = p_id and employee_id = me and workspace_id = p_workspace returning id into rid;
    if rid is null then raise exception 'no access to this entry' using errcode = '42501'; end if;
  end if;
  return rid;
end $$;

create or replace function public.profile_history(p_workspace uuid, p_employee uuid, p_limit int default 25, p_before timestamptz default null)
returns table (task_id uuid, title text, state text, deadline timestamptz, revision_count int, last_submitted_at timestamptz, accepted_at timestamptz, created_at timestamptz, is_own boolean)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.ws_can_read_work(p_workspace, p_employee) then raise exception 'no access to these records' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query
    select t.id, t.title, t.state, t.deadline, t.revision_count, (select max(s.submitted_at) from public.task_submissions s where s.task_id = t.id),
           (select max(r.reviewed_at) from public.task_submissions s join public.task_reviews r on r.submission_id = s.id where s.task_id = t.id and r.decision = 'accepted'), t.created_at,
           exists (select 1 from public.employees e where e.id = p_employee and e.auth_user_id = auth.uid())
    from public.tasks t where t.workspace_id = p_workspace and exists (select 1 from public.task_assignees ta where ta.task_id = t.id and ta.employee_id = p_employee) and (p_before is null or t.created_at < p_before)
    order by t.created_at desc, t.id limit p_limit;
end $$;

-- ============================== 6. workspace archive and delete ==============================
-- ARCHIVE: the Owner makes a workspace read-only. Nothing new can be published, submitted, reviewed, moved on the board, announced, invited or joined while it is archived; everything
-- already there stays readable by the people who could read it. Evidence from sessions that were already running is NOT blocked: a session must still be able to finish and upload.
-- DELETE: the Owner, only after archiving and by typing the workspace identifier, hides the workspace everywhere (every access helper refuses it). It is a SOFT delete: the rows
-- and uploaded evidence stay on the server, unreachable, and the Owner can restore the workspace for 30 days. Removing the data for good (rows and Storage objects) is not implemented here.
create or replace function public.ws_writable_guard() returns trigger language plpgsql security definer set search_path = '' as $$
declare wid uuid;
begin
  if tg_op = 'UPDATE' and tg_table_name = 'tasks' then   -- (nested on purpose: OLD does not exist for an insert, and plpgsql rejects the field when it is planned)
    if old.status = new.status and old.state = new.state then return new; end if;
  end if;
  if tg_table_name = 'task_submissions' then select t.workspace_id into wid from public.tasks t where t.id = new.task_id;
  elsif tg_table_name = 'task_reviews' then select t.workspace_id into wid from public.task_submissions s join public.tasks t on t.id = s.task_id where s.id = new.submission_id;
  else wid := new.workspace_id; end if;     -- statements, not one CASE expression: plpgsql plans every branch of an expression, and NEW has different fields per table
  if exists (select 1 from public.workspaces w where w.id = wid and (w.archived_at is not null or w.deleted_at is not null)) then
    raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  return new;
end $$;
drop trigger if exists ws_writable_tasks on public.tasks;
create trigger ws_writable_tasks before insert or update on public.tasks for each row execute function public.ws_writable_guard();
drop trigger if exists ws_writable_submissions on public.task_submissions;
create trigger ws_writable_submissions before insert on public.task_submissions for each row execute function public.ws_writable_guard();
drop trigger if exists ws_writable_reviews on public.task_reviews;
create trigger ws_writable_reviews before insert on public.task_reviews for each row execute function public.ws_writable_guard();
drop trigger if exists ws_writable_announcements on public.announcements;
create trigger ws_writable_announcements before insert or update on public.announcements for each row execute function public.ws_writable_guard();
drop trigger if exists ws_writable_invitations on public.workspace_invitations;
create trigger ws_writable_invitations before insert on public.workspace_invitations for each row execute function public.ws_writable_guard();
drop trigger if exists ws_writable_members on public.workspace_members;
create trigger ws_writable_members before insert on public.workspace_members for each row execute function public.ws_writable_guard();

create or replace function public.ws_owned_by_caller(p_workspace uuid, p_include_deleted boolean) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                 where m.workspace_id = p_workspace and m.role = 'owner' and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and (p_include_deleted or w.deleted_at is null))
$$;
create or replace function public.ws_archive(p_workspace uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if not public.ws_owned_by_caller(p_workspace, false) then raise exception 'only the Owner can archive a workspace' using errcode = '42501'; end if;
  update public.workspaces set archived_at = now() where id = p_workspace and archived_at is null;
  if not found then raise exception 'this workspace is already archived' using errcode = '55000'; end if;
end $$;
create or replace function public.ws_unarchive(p_workspace uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if not public.ws_owned_by_caller(p_workspace, false) then raise exception 'only the Owner can restore an archived workspace' using errcode = '42501'; end if;
  update public.workspaces set archived_at = null where id = p_workspace and archived_at is not null;
  if not found then raise exception 'this workspace is not archived' using errcode = '55000'; end if;
end $$;
create or replace function public.ws_delete(p_workspace uuid, p_confirm text) returns void
language plpgsql security definer set search_path = '' as $$
declare w public.workspaces;
begin
  if not public.ws_owned_by_caller(p_workspace, false) then raise exception 'only the Owner can delete a workspace' using errcode = '42501'; end if;
  select * into w from public.workspaces where id = p_workspace;
  if w.archived_at is null then raise exception 'archive the workspace first; only an archived workspace can be deleted' using errcode = '55000'; end if;
  if p_confirm is null or upper(btrim(p_confirm)) <> upper(w.code) then raise exception 'type the workspace identifier to confirm the deletion' using errcode = '22023'; end if;
  update public.workspaces set deleted_at = now() where id = p_workspace;
end $$;
create or replace function public.ws_restore(p_workspace uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare w public.workspaces;
begin
  if not public.ws_owned_by_caller(p_workspace, true) then raise exception 'only the Owner can restore a deleted workspace' using errcode = '42501'; end if;
  select * into w from public.workspaces where id = p_workspace;
  if w.deleted_at is null then raise exception 'this workspace is not deleted' using errcode = '55000'; end if;
  if w.deleted_at < now() - interval '30 days' then raise exception 'the 30 days for restoring this workspace have passed' using errcode = '55000'; end if;
  update public.workspaces set deleted_at = null where id = p_workspace;    -- it comes back archived (read-only) so the Owner can look before reopening it
end $$;
create or replace function public.ws_deleted_list() returns table (workspace_id uuid, name text, identifier text, deleted_at timestamptz, restorable_until timestamptz, restorable boolean)
language sql stable security definer set search_path = '' as $$
  select w.id, w.name, w.code, w.deleted_at, w.deleted_at + interval '30 days', w.deleted_at >= now() - interval '30 days'
  from public.workspaces w where w.deleted_at is not null and public.ws_owned_by_caller(w.id, true) order by w.deleted_at desc
$$;

drop function if exists public.hub_my_workspaces();
create or replace function public.hub_my_workspaces()
returns table (workspace_id uuid, name text, clock_in_code text, role text, joined_at timestamptz, description text, icon text, color text, target_date date, archived_at timestamptz)
language sql stable security definer set search_path = '' as $$
  select w.id, w.name, w.code, m.role, m.created_at, w.description, w.icon, w.color, w.target_date, w.archived_at
  from public.workspace_members m
  join public.employees e on e.id = m.employee_id
  join public.workspaces w on w.id = m.workspace_id
  where e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null
  order by w.name
$$;
create or replace function public.ws_settings(p_workspace uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return (select jsonb_build_object('name', w.name, 'identifier', w.code, 'timezone', public.mon_tz(w.id), 'can_edit', public.is_workspace_manager(w.id),
                                    'description', w.description, 'icon', w.icon, 'color', w.color, 'target_date', w.target_date,
                                    'archived_at', w.archived_at, 'is_owner', public.ws_owned_by_caller(w.id, false)) from public.workspaces w where w.id = p_workspace);
end $$;

-- ============================== grants: default deny, authenticated only ==============================
revoke execute on function public.task_events_log(), public.ws_writable_guard(), public.ws_owned_by_caller(uuid, boolean),
  public.task_create(uuid, uuid, text, text, timestamptz, text, numeric, uuid[]), public.task_list(uuid, uuid, text, int, timestamptz, text, text, int, text), public.task_detail(uuid),
  public.task_submit(uuid, int, text, jsonb, uuid), public.task_review(uuid, text, text), public.task_set_status(uuid, text, text), public.task_activity(uuid, int, timestamptz),
  public.task_time_summary(uuid), public.ws_archive(uuid), public.ws_unarchive(uuid), public.ws_delete(uuid, text), public.ws_restore(uuid), public.ws_deleted_list(),
  public.hub_my_workspaces(), public.ws_settings(uuid) from public, anon, authenticated;
grant execute on function public.task_create(uuid, uuid, text, text, timestamptz, text, numeric, uuid[]), public.task_list(uuid, uuid, text, int, timestamptz, text, text, int, text), public.task_detail(uuid),
  public.task_submit(uuid, int, text, jsonb, uuid), public.task_review(uuid, text, text), public.task_set_status(uuid, text, text), public.task_activity(uuid, int, timestamptz),
  public.task_time_summary(uuid), public.ws_archive(uuid), public.ws_unarchive(uuid), public.ws_delete(uuid, text), public.ws_restore(uuid), public.ws_deleted_list(),
  public.hub_my_workspaces(), public.ws_settings(uuid) to authenticated;
