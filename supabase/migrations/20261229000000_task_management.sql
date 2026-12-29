-- Task management: edit, delete, number, comments, drafts, assignees add/remove, creator in lists, create with status and a due date, job title.
-- Section A of docs/pending.md. Contract: docs/supabase/contracts/TASK_MANAGEMENT_CONTRACT.md. Tests: supabase/tests/task_management_isolation.sql.
-- One transaction. Depends on every earlier migration (it changes functions from 20261217 and 20261222).
-- Nothing here gives a client a table privilege: new tables have RLS on and no policy; every access is a SECURITY DEFINER function with an explicit caller check.
--
-- Decisions (recorded in the contract):
--   * Editing: an Owner or Admin may change title, instructions, deadline, priority and estimate, until the task is accepted (then it is final).
--     Once a revision has been handed in, the TITLE AND INSTRUCTIONS are fixed (the reviewer judged that text); priority, deadline and estimate can still change.
--   * Deleting: only a task that has no submission and no tracked time can be deleted (its history, comments and notifications go with it; a row in task_deletions records who deleted what).
--   * Task numbers are per workspace (TSK-0001, TSK-0002, ...), assigned by the database, never reused.
--   * Drafts are a separate table (task_drafts): so they are invisible to everyone but their creator, never notify, and cannot count in any total, by construction.
--   * Comments are append-only plain text, visible to everyone who can see the task (assignees and Owners/Admins). They are NOT private feedback.

-- ============================== 0. columns, counters, backfill ==============================
alter table public.tasks add column if not exists task_number int;
create table if not exists public.task_counters (workspace_id uuid primary key references public.workspaces(id), last_number int not null default 0);
alter table public.task_counters enable row level security;
revoke all on table public.task_counters from anon, authenticated;

alter table public.tasks disable trigger tasks_guard;     -- the backfill must not touch updated_at
update public.tasks t set task_number = x.n
  from (select id, row_number() over (partition by workspace_id order by created_at, id) as n from public.tasks) x
  where x.id = t.id and t.task_number is null;
alter table public.tasks enable trigger tasks_guard;
insert into public.task_counters (workspace_id, last_number) select workspace_id, max(task_number) from public.tasks group by workspace_id
  on conflict (workspace_id) do update set last_number = greatest(public.task_counters.last_number, excluded.last_number);
alter table public.tasks alter column task_number set not null;
create unique index if not exists tasks_workspace_number on public.tasks (workspace_id, task_number);

create or replace function public.tasks_number_assign() returns trigger language plpgsql security definer set search_path = '' as $$
declare n int;
begin
  insert into public.task_counters as c (workspace_id, last_number) values (new.workspace_id, 1)
    on conflict (workspace_id) do update set last_number = c.last_number + 1 returning c.last_number into n;   -- the row lock serialises concurrent inserts
  new.task_number := n; return new;
end $$;
drop trigger if exists tasks_number_assign on public.tasks;
create trigger tasks_number_assign before insert on public.tasks for each row execute function public.tasks_number_assign();

alter table public.employees add column if not exists job_title text check (job_title is null or (char_length(job_title) between 1 and 80 and job_title !~ '[[:cntrl:]]'));

-- ============================== 1. guards ==============================
-- The task row is pinned except for the editable fields, and only while a task function has said so (keyring.task_edit). No client can set that: there is no way to run set_config through the API.
create or replace function public.tasks_guard() returns trigger language plpgsql as $$
begin
  if new.id is distinct from old.id or new.workspace_id is distinct from old.workspace_id or new.created_by_employee_id is distinct from old.created_by_employee_id
     or new.created_at is distinct from old.created_at or new.task_number is distinct from old.task_number then
    raise exception 'a task''s workspace, creator and number are fixed' using errcode = '42501'; end if;
  if (new.assignee_employee_id is distinct from old.assignee_employee_id or new.title is distinct from old.title or new.instructions is distinct from old.instructions
      or new.deadline is distinct from old.deadline or new.priority is distinct from old.priority or new.estimated_hours is distinct from old.estimated_hours)
     and coalesce(current_setting('keyring.task_edit', true), '') <> 'on' then
    raise exception 'a task is edited only through task_update and the assignee functions' using errcode = '42501'; end if;
  new.updated_at := now(); return new;
end $$;

-- Append-only tables stay append-only. The only exceptions: removing an assignee (task_assignee_remove) and deleting a task that has no work (task_delete).
create or replace function public.tasks_append_only() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' and (
       (tg_table_name = 'task_assignees' and coalesce(current_setting('keyring.task_edit', true), '') = 'on')
    or (tg_table_name in ('task_events', 'task_assignees', 'task_comments') and coalesce(current_setting('keyring.task_delete', true), '') = 'on')) then return old; end if;
  raise exception '% rows are append-only', tg_table_name using errcode = '42501';
end $$;
create or replace function public.tasks_no_delete() returns trigger language plpgsql as $$
begin
  if coalesce(current_setting('keyring.task_delete', true), '') <> 'on' then raise exception 'a task is deleted only through task_delete' using errcode = '42501'; end if;
  return old;
end $$;
drop trigger if exists tasks_no_delete on public.tasks;
create trigger tasks_no_delete before delete on public.tasks for each row execute function public.tasks_no_delete();

alter table public.task_events drop constraint if exists task_events_kind_check;
alter table public.task_events add constraint task_events_kind_check check (kind in ('created', 'assigned', 'status_changed', 'submitted', 'reviewed', 'updated', 'unassigned'));
alter table public.notifications drop constraint if exists notifications_kind_check;
alter table public.notifications add constraint notifications_kind_check check (kind in ('task_assigned', 'task_status', 'task_reviewed', 'invitation', 'announcement', 'task_updated', 'task_commented'));

-- ============================== 2. new tables ==============================
create table if not exists public.task_comments (
  id uuid primary key default gen_random_uuid(), seq bigint generated always as identity,
  task_id uuid not null references public.tasks(id), workspace_id uuid not null references public.workspaces(id),
  author_employee_id uuid not null references public.employees(id),
  body text not null check (char_length(btrim(body)) between 1 and 2000),
  created_at timestamptz not null default clock_timestamp()
);
create index if not exists task_comments_task on public.task_comments (task_id, seq desc);
alter table public.task_comments enable row level security;
revoke all on table public.task_comments from anon, authenticated;
drop trigger if exists task_comments_append_only on public.task_comments;
create trigger task_comments_append_only before update or delete on public.task_comments for each row execute function public.tasks_append_only();

create table if not exists public.task_deletions (
  id uuid primary key default gen_random_uuid(), task_id uuid not null, workspace_id uuid not null references public.workspaces(id), task_number int not null, title text not null,
  deleted_by_employee_id uuid not null references public.employees(id), deleted_at timestamptz not null default now()
);
alter table public.task_deletions enable row level security;
revoke all on table public.task_deletions from anon, authenticated;
drop trigger if exists task_deletions_append_only on public.task_deletions;
create trigger task_deletions_append_only before update or delete on public.task_deletions for each row execute function public.tasks_append_only();

create table if not exists public.task_drafts (
  id uuid primary key default gen_random_uuid(), workspace_id uuid not null references public.workspaces(id), creator_employee_id uuid not null references public.employees(id),
  title text not null default '' check (char_length(title) <= 120), instructions text not null default '' check (char_length(instructions) <= 5000),
  deadline timestamptz, priority text not null default 'medium' check (priority in ('urgent', 'high', 'medium', 'low')),
  estimated_hours numeric check (estimated_hours is null or (estimated_hours > 0 and estimated_hours <= 1000 and estimated_hours = round(estimated_hours, 2))),
  status text not null default 'todo' check (status in ('todo', 'in_progress', 'on_hold')),
  assignee_ids uuid[] not null default '{}' check (cardinality(assignee_ids) <= 10),
  created_at timestamptz not null default now(), updated_at timestamptz not null default now()
);
create index if not exists task_drafts_creator on public.task_drafts (creator_employee_id, updated_at desc);
alter table public.task_drafts enable row level security;
revoke all on table public.task_drafts from anon, authenticated;

-- ============================== 3. notifications for edits and comments ==============================
create or replace function public.notif_from_task_event() returns trigger language plpgsql security definer set search_path = '' as $$
declare t record; actor uuid; r record; ttl text;
begin
  if new.kind not in ('assigned', 'status_changed', 'reviewed', 'updated') then return null; end if;
  select tk.id, tk.title, tk.workspace_id into t from public.tasks tk where tk.id = new.task_id;
  if not found then return null; end if;
  actor := (select e.auth_user_id from public.employees e where e.id = new.actor_employee_id);
  ttl := left(t.title, 120);
  if new.kind = 'assigned' then
    perform public.notif_push((select e.auth_user_id from public.employees e where e.id = (new.detail->>'employee_id')::uuid), actor, t.workspace_id, 'task_assigned', t.id, jsonb_build_object('title', ttl));
  elsif new.kind = 'status_changed' then
    for r in select distinct e.auth_user_id as uid from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id loop
      if not exists (select 1 from public.notifications n where n.recipient = r.uid and n.task_id = t.id and n.kind = 'task_reviewed' and n.txid = txid_current()) then
        perform public.notif_push(r.uid, actor, t.workspace_id, 'task_status', t.id, jsonb_build_object('title', ttl, 'from', new.detail->>'from', 'to', new.detail->>'to'));
      end if;
    end loop;
  elsif new.kind = 'updated' then
    for r in select distinct e.auth_user_id as uid from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id loop
      perform public.notif_push(r.uid, actor, t.workspace_id, 'task_updated', t.id, jsonb_build_object('title', ttl, 'fields', new.detail->'fields'));
    end loop;
  else
    for r in select distinct e.auth_user_id as uid from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id loop
      delete from public.notifications n where n.recipient = r.uid and n.task_id = t.id and n.kind = 'task_status' and n.txid = txid_current();
      perform public.notif_push(r.uid, actor, t.workspace_id, 'task_reviewed', t.id, jsonb_build_object('title', ttl, 'decision', new.detail->>'decision'));
    end loop;
  end if;
  return null;
end $$;

-- A comment tells every assignee and the task's creator (never the author, never the text).
create or replace function public.notif_from_comment() returns trigger language plpgsql security definer set search_path = '' as $$
declare r record; actor uuid := (select e.auth_user_id from public.employees e where e.id = new.author_employee_id); ttl text := (select left(t.title, 120) from public.tasks t where t.id = new.task_id);
begin
  for r in select distinct e.auth_user_id as uid from public.employees e
           where e.auth_user_id is not null and (e.id = (select t.created_by_employee_id from public.tasks t where t.id = new.task_id)
                 or e.id in (select a.employee_id from public.task_assignees a where a.task_id = new.task_id)) loop
    perform public.notif_push(r.uid, actor, new.workspace_id, 'task_commented', new.task_id, jsonb_build_object('title', ttl));
  end loop;
  return null;
end $$;
drop trigger if exists task_comments_notify on public.task_comments;
create trigger task_comments_notify after insert on public.task_comments for each row execute function public.notif_from_comment();

-- ============================== 4. create: a starting status and a due date ==============================
-- p_status: todo (default), in_progress or on_hold (a new task cannot start In review or Completed: those follow work). p_due_date: a calendar date in the workspace's time zone;
-- the deadline becomes the end of that day (23:59:59 there). Give either p_deadline or p_due_date, not both.
drop function if exists public.task_create(uuid, uuid, text, text, timestamptz, text, numeric, uuid[]);
create or replace function public.task_create(p_workspace uuid, p_assignee uuid, p_title text, p_instructions text, p_deadline timestamptz default null,
                                              p_priority text default 'medium', p_estimated_hours numeric default null, p_more_assignees uuid[] default '{}',
                                              p_status text default 'todo', p_due_date date default null) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); new_id uuid; everyone uuid[]; a uuid; dl timestamptz := p_deadline;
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
  if p_deadline is not null and p_due_date is not null then raise exception 'give a deadline or a due date, not both' using errcode = '22023'; end if;
  if p_due_date is not null then dl := (p_due_date::timestamp + interval '23 hours 59 minutes 59 seconds') at time zone public.mon_tz(p_workspace); end if;
  if dl is not null and dl <= now() then raise exception 'the deadline must be in the future' using errcode = '22023'; end if;
  if p_priority is null or p_priority not in ('urgent', 'high', 'medium', 'low') then raise exception 'the priority must be urgent, high, medium or low' using errcode = '22023'; end if;
  if p_status is null or p_status not in ('todo', 'in_progress', 'on_hold') then raise exception 'a new task starts To do, In progress or On hold' using errcode = '22023'; end if;
  if p_estimated_hours is not null and (p_estimated_hours <= 0 or p_estimated_hours > 1000 or p_estimated_hours <> round(p_estimated_hours, 2)) then
    raise exception 'the estimate must be more than 0 and at most 1000 hours, with at most two decimals' using errcode = '22023'; end if;
  insert into public.tasks (workspace_id, assignee_employee_id, created_by_employee_id, title, instructions, deadline, priority, estimated_hours, status)
    values (p_workspace, p_assignee, me, p_title, p_instructions, dl, p_priority, p_estimated_hours, p_status) returning id into new_id;
  insert into public.task_assignees (task_id, employee_id) select new_id, x from unnest(everyone) x;
  return new_id;
end $$;

-- ============================== 5. edit ==============================
-- Owner or Admin. Every argument is optional: null means "leave as is". p_clear_deadline / p_clear_estimate remove the value. Returns {"changed": [field names]}; nothing changed = no write, no history.
create or replace function public.task_update(p_task uuid, p_title text default null, p_instructions text default null, p_deadline timestamptz default null, p_due_date date default null,
                                               p_clear_deadline boolean default false, p_priority text default null, p_estimated_hours numeric default null, p_clear_estimate boolean default false) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid; dl timestamptz := p_deadline; nt text := nullif(btrim(coalesce(p_title, '')), ''); ni text := nullif(btrim(coalesce(p_instructions, '')), '');
        changed text[] := '{}'; chg jsonb := '{}'::jsonb;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if t.state = 'accepted' then raise exception 'an accepted task is final: it cannot be edited' using errcode = '55000'; end if;
  if p_title is not null and nt is null then raise exception 'the title must be 1 to 120 characters' using errcode = '22023'; end if;
  if p_instructions is not null and ni is null then raise exception 'the instructions must be 1 to 5000 characters' using errcode = '22023'; end if;
  if p_deadline is not null and p_due_date is not null then raise exception 'give a deadline or a due date, not both' using errcode = '22023'; end if;
  if p_clear_deadline and (p_deadline is not null or p_due_date is not null) then raise exception 'clear the deadline or set one, not both' using errcode = '22023'; end if;
  if p_clear_estimate and p_estimated_hours is not null then raise exception 'clear the estimate or set one, not both' using errcode = '22023'; end if;
  if p_due_date is not null then dl := (p_due_date::timestamp + interval '23 hours 59 minutes 59 seconds') at time zone public.mon_tz(t.workspace_id); end if;
  if nt is not null and nt is distinct from t.title then
    if char_length(nt) > 120 then raise exception 'the title must be 1 to 120 characters' using errcode = '22023'; end if;
    if t.revision_count > 0 then raise exception 'the title and instructions are fixed once work has been handed in' using errcode = '55000'; end if;
    changed := array_append(changed, 'title'); chg := chg || jsonb_build_object('title', jsonb_build_object('from', t.title, 'to', nt));
  end if;
  if ni is not null and ni is distinct from t.instructions then
    if char_length(ni) > 5000 then raise exception 'the instructions must be 1 to 5000 characters' using errcode = '22023'; end if;
    if t.revision_count > 0 then raise exception 'the title and instructions are fixed once work has been handed in' using errcode = '55000'; end if;
    changed := array_append(changed, 'instructions');
  end if;
  if dl is not null and dl is distinct from t.deadline then
    if dl <= now() then raise exception 'the deadline must be in the future' using errcode = '22023'; end if;
    changed := array_append(changed, 'deadline'); chg := chg || jsonb_build_object('deadline', jsonb_build_object('from', t.deadline, 'to', dl));
  elsif p_clear_deadline and t.deadline is not null then
    changed := array_append(changed, 'deadline'); chg := chg || jsonb_build_object('deadline', jsonb_build_object('from', t.deadline, 'to', null));
  end if;
  if p_priority is not null and p_priority is distinct from t.priority then
    if p_priority not in ('urgent', 'high', 'medium', 'low') then raise exception 'the priority must be urgent, high, medium or low' using errcode = '22023'; end if;
    changed := array_append(changed, 'priority'); chg := chg || jsonb_build_object('priority', jsonb_build_object('from', t.priority, 'to', p_priority));
  end if;
  if p_estimated_hours is not null and p_estimated_hours is distinct from t.estimated_hours then
    if p_estimated_hours <= 0 or p_estimated_hours > 1000 or p_estimated_hours <> round(p_estimated_hours, 2) then
      raise exception 'the estimate must be more than 0 and at most 1000 hours, with at most two decimals' using errcode = '22023'; end if;
    changed := array_append(changed, 'estimated_hours'); chg := chg || jsonb_build_object('estimated_hours', jsonb_build_object('from', t.estimated_hours, 'to', p_estimated_hours));
  elsif p_clear_estimate and t.estimated_hours is not null then
    changed := array_append(changed, 'estimated_hours'); chg := chg || jsonb_build_object('estimated_hours', jsonb_build_object('from', t.estimated_hours, 'to', null));
  end if;
  if cardinality(changed) = 0 then return jsonb_build_object('changed', '[]'::jsonb); end if;
  perform set_config('keyring.task_edit', 'on', true);
  update public.tasks set title = coalesce(nt, title), instructions = coalesce(ni, instructions),
         deadline = case when p_clear_deadline then null else coalesce(dl, deadline) end, priority = coalesce(p_priority, priority),
         estimated_hours = case when p_clear_estimate then null else coalesce(p_estimated_hours, estimated_hours) end
   where id = t.id;
  perform set_config('keyring.task_edit', '', true);
  insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail) values (t.id, t.workspace_id, me, 'updated', jsonb_build_object('fields', to_jsonb(changed), 'changes', chg));
  return jsonb_build_object('changed', to_jsonb(changed));
end $$;

-- ============================== 6. delete ==============================
-- Owner or Admin. Only a task nobody has worked on: no submission, no tracked time (TASK_START), no portfolio entry. Its history, comments and notifications are removed with it;
-- task_deletions keeps who deleted which task (number and title) and when.
create or replace function public.task_delete(p_task uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if t.revision_count > 0 or exists (select 1 from public.task_submissions s where s.task_id = t.id) then raise exception 'a task with handed-in work cannot be deleted' using errcode = '55000'; end if;
  if exists (select 1 from public.session_events e where e.type = 'TASK_START' and e.reason = t.id::text) then raise exception 'a task with tracked time cannot be deleted' using errcode = '55000'; end if;
  if exists (select 1 from public.portfolio_entries p where p.task_id = t.id) then raise exception 'a portfolio entry refers to this task' using errcode = '55000'; end if;
  insert into public.task_deletions (task_id, workspace_id, task_number, title, deleted_by_employee_id) values (t.id, t.workspace_id, t.task_number, t.title, me);
  perform set_config('keyring.task_delete', 'on', true);
  delete from public.notifications n where n.task_id = t.id;
  delete from public.task_comments c where c.task_id = t.id;
  delete from public.task_events ev where ev.task_id = t.id;
  delete from public.task_assignees a where a.task_id = t.id;
  delete from public.tasks k where k.id = t.id;
  perform set_config('keyring.task_delete', '', true);
end $$;

-- ============================== 7. assignees: add and remove on an existing task ==============================
create or replace function public.task_assignee_add(p_task uuid, p_employee uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if t.state = 'accepted' then raise exception 'an accepted task is final: its assignees cannot change' using errcode = '55000'; end if;
  if p_employee is null then raise exception 'an assignee is missing' using errcode = '22023'; end if;
  if p_employee = t.created_by_employee_id then raise exception 'a task is assigned to someone other than its author' using errcode = '42501'; end if;
  if not exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                 where m.workspace_id = t.workspace_id and m.employee_id = p_employee and e.tenant_id = w.tenant_id) then raise exception 'the assignee is not a member of this workspace' using errcode = '42501'; end if;
  if exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = p_employee) then raise exception 'that person is already assigned' using errcode = '55000'; end if;
  if (select count(*) from public.task_assignees a where a.task_id = t.id) >= 10 then raise exception 'a task has at most 10 assignees' using errcode = '22023'; end if;
  insert into public.task_assignees (task_id, employee_id) values (t.id, p_employee);     -- the history and the notification come from the existing triggers
end $$;

-- The task keeps at least one assignee. If the "first" assignee (tasks.assignee_employee_id) is removed, the longest-standing remaining one takes that place.
create or replace function public.task_assignee_remove(p_task uuid, p_employee uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid; nxt uuid; em text;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if t.state = 'accepted' then raise exception 'an accepted task is final: its assignees cannot change' using errcode = '55000'; end if;
  if not exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = p_employee) then raise exception 'that person is not assigned to this task' using errcode = '55000'; end if;
  if (select count(*) from public.task_assignees a where a.task_id = t.id) <= 1 then raise exception 'a task needs at least one assignee' using errcode = '22023'; end if;
  em := (select e.email from public.employees e where e.id = p_employee);
  perform set_config('keyring.task_edit', 'on', true);
  delete from public.task_assignees a where a.task_id = t.id and a.employee_id = p_employee;
  if t.assignee_employee_id = p_employee then
    select a.employee_id into nxt from public.task_assignees a where a.task_id = t.id order by a.assigned_at, a.employee_id limit 1;
    update public.tasks set assignee_employee_id = nxt where id = t.id;
  end if;
  perform set_config('keyring.task_edit', '', true);
  insert into public.task_events (task_id, workspace_id, actor_employee_id, kind, detail) values (t.id, t.workspace_id, me, 'unassigned', jsonb_build_object('employee_id', p_employee, 'email', em));
end $$;

-- ============================== 8. comments ==============================
-- Everyone who can see the task (an assignee, or an Owner/Admin of its workspace) can read and write comments. At most 20 per person per minute (54000). Archived workspaces are read-only.
create or replace function public.task_comment_add(p_task uuid, p_body text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; me uuid; b text := nullif(btrim(coalesce(p_body, '')), ''); cid uuid;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not (public.is_workspace_manager(t.workspace_id) or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me)) then
    raise exception 'no access to this task' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if b is null or char_length(b) > 2000 then raise exception 'a comment is 1 to 2000 characters' using errcode = '22023'; end if;
  if (select count(*) from public.task_comments c where c.author_employee_id = me and c.created_at > clock_timestamp() - interval '1 minute') >= 20 then
    raise exception 'you are commenting too fast: wait a moment' using errcode = '54000'; end if;
  insert into public.task_comments (task_id, workspace_id, author_employee_id, body) values (t.id, t.workspace_id, me, b) returning id into cid;
  return cid;
end $$;

-- Newest first; page backwards with p_before_seq (the seq of the oldest comment you already have).
create or replace function public.task_comment_list(p_task uuid, p_limit int default 50, p_before_seq bigint default null)
returns table (id uuid, seq bigint, author_id uuid, author_email text, author_name text, mine boolean, body text, created_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid;
begin
  select * into t from public.tasks tk where tk.id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not (public.is_workspace_manager(t.workspace_id) or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = me)) then
    raise exception 'no access to this task' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query select c.id, c.seq, c.author_employee_id, e.email, e.display_name, c.author_employee_id = me, c.body, c.created_at
    from public.task_comments c join public.employees e on e.id = c.author_employee_id
    where c.task_id = t.id and (p_before_seq is null or c.seq < p_before_seq) order by c.seq desc limit p_limit;
end $$;

-- ============================== 9. drafts ==============================
-- A draft belongs to the Owner/Admin who saved it and is visible to nobody else. It is not a task: it has no number, no history, sends nothing and is in no count.
-- Fields may be incomplete; publishing checks everything exactly like task_create. At most 50 drafts per person per workspace.
create or replace function public.task_draft_save(p_workspace uuid, p_id uuid default null, p_title text default '', p_instructions text default '', p_deadline timestamptz default null,
                                                  p_priority text default 'medium', p_estimated_hours numeric default null, p_status text default 'todo', p_assignees uuid[] default '{}') returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); ti text := btrim(coalesce(p_title, '')); ins text := btrim(coalesce(p_instructions, '')); ids uuid[]; did uuid;
begin
  if me is null or not public.is_workspace_manager(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if exists (select 1 from public.workspaces w where w.id = p_workspace and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if char_length(ti) > 120 then raise exception 'the title is at most 120 characters' using errcode = '22023'; end if;
  if char_length(ins) > 5000 then raise exception 'the instructions are at most 5000 characters' using errcode = '22023'; end if;
  if p_priority is null or p_priority not in ('urgent', 'high', 'medium', 'low') then raise exception 'the priority must be urgent, high, medium or low' using errcode = '22023'; end if;
  if p_status is null or p_status not in ('todo', 'in_progress', 'on_hold') then raise exception 'a new task starts To do, In progress or On hold' using errcode = '22023'; end if;
  if p_estimated_hours is not null and (p_estimated_hours <= 0 or p_estimated_hours > 1000 or p_estimated_hours <> round(p_estimated_hours, 2)) then
    raise exception 'the estimate must be more than 0 and at most 1000 hours, with at most two decimals' using errcode = '22023'; end if;
  select coalesce(array_agg(distinct x), '{}') into ids from unnest(coalesce(p_assignees, '{}'::uuid[])) x where x is not null;
  if cardinality(ids) > 10 then raise exception 'a task has at most 10 assignees' using errcode = '22023'; end if;
  if p_id is null then
    if (select count(*) from public.task_drafts d where d.creator_employee_id = me and d.workspace_id = p_workspace) >= 50 then raise exception 'at most 50 drafts per workspace' using errcode = '22023'; end if;
    insert into public.task_drafts (workspace_id, creator_employee_id, title, instructions, deadline, priority, estimated_hours, status, assignee_ids)
      values (p_workspace, me, ti, ins, p_deadline, p_priority, p_estimated_hours, p_status, ids) returning id into did;
  else
    update public.task_drafts d set title = ti, instructions = ins, deadline = p_deadline, priority = p_priority, estimated_hours = p_estimated_hours, status = p_status, assignee_ids = ids, updated_at = now()
     where d.id = p_id and d.creator_employee_id = me and d.workspace_id = p_workspace returning d.id into did;
    if did is null then raise exception 'no access to this draft' using errcode = '42501'; end if;
  end if;
  return did;
end $$;

create or replace function public.task_draft_list(p_workspace uuid default null)
returns table (id uuid, workspace_id uuid, workspace_name text, title text, instructions text, deadline timestamptz, priority text, estimated_hours numeric, status text, assignee_ids uuid[], assignees jsonb, created_at timestamptz, updated_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  return query select d.id, d.workspace_id, mw.wname, d.title, d.instructions, d.deadline, d.priority, d.estimated_hours, d.status, d.assignee_ids,
           (select coalesce(jsonb_agg(jsonb_build_object('id', e.id, 'email', e.email) order by e.email), '[]'::jsonb) from public.employees e where e.id = any (d.assignee_ids)),
           d.created_at, d.updated_at
    from public.task_drafts d join public.my_live_workspaces() mw on mw.wid = d.workspace_id and mw.mgr and mw.me = d.creator_employee_id
    where p_workspace is null or d.workspace_id = p_workspace order by d.updated_at desc, d.id;
end $$;

create or replace function public.task_draft_delete(p_id uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  delete from public.task_drafts d where d.id = p_id and d.creator_employee_id = public.workspace_employee_id(d.workspace_id) and public.is_workspace_manager(d.workspace_id);
  if not found then raise exception 'no access to this draft' using errcode = '42501'; end if;
end $$;

-- Publishing runs task_create with the saved fields (so every task rule applies) and removes the draft in the same transaction.
create or replace function public.task_draft_publish(p_id uuid) returns uuid
language plpgsql security definer set search_path = '' as $$
declare d public.task_drafts; tid uuid;
begin
  select * into d from public.task_drafts x where x.id = p_id for update;
  if not found or d.creator_employee_id is distinct from public.workspace_employee_id(d.workspace_id) or not public.is_workspace_manager(d.workspace_id) then
    raise exception 'no access to this draft' using errcode = '42501'; end if;
  if d.title = '' then raise exception 'a task needs a title' using errcode = '22023'; end if;
  if d.instructions = '' then raise exception 'a task needs instructions' using errcode = '22023'; end if;
  if cardinality(d.assignee_ids) = 0 then raise exception 'a task needs at least one assignee' using errcode = '22023'; end if;
  tid := public.task_create(d.workspace_id, d.assignee_ids[1], d.title, d.instructions, d.deadline, d.priority, d.estimated_hours, d.assignee_ids[2:cardinality(d.assignee_ids)], d.status, null);
  delete from public.task_drafts x where x.id = d.id;
  return tid;
end $$;

-- ============================== 10. job title ==============================
create or replace function public.profile_get() returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare r record;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  select e.email, e.display_name, e.job_title into r from public.employees e where e.auth_user_id = auth.uid() order by e.created_at, e.id limit 1;
  if not found then return jsonb_build_object('email', null, 'display_name', null, 'job_title', null); end if;
  return jsonb_build_object('email', r.email, 'display_name', r.display_name, 'job_title', r.job_title);
end $$;
create or replace function public.profile_set_job_title(p_job_title text) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare n text := nullif(btrim(coalesce(p_job_title, '')), '');
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if n is not null and (char_length(n) > 80 or n ~ '[[:cntrl:]]') then raise exception 'the job title must be 1 to 80 characters without control characters' using errcode = '22023'; end if;
  update public.employees set job_title = n where auth_user_id = auth.uid();
  if not found then raise exception 'no profile for this account' using errcode = '42501'; end if;
  return public.profile_get();
end $$;
drop function if exists public.profile_names(uuid);
create or replace function public.profile_names(p_workspace uuid)
returns table (employee_id uuid, display_name text, job_title text)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return query select p.employee_id, e.display_name, e.job_title from public.hub_people(p_workspace) p join public.employees e on e.id = p.employee_id;
end $$;

-- ============================== 11. lists and detail: number, creator, edit rights ==============================
drop function if exists public.task_list(uuid, uuid, text, int, timestamptz, text, text, int, text);
create or replace function public.task_list(p_workspace uuid, p_assignee uuid default null, p_state text default null, p_limit int default 25, p_before timestamptz default null,
                                            p_search text default null, p_sort text default 'newest', p_offset int default 0, p_status text default null)
returns table (task_id uuid, title text, assignee_id uuid, assignee_email text, deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, is_assignee boolean,
               priority text, estimated_hours numeric, status text, assignees jsonb, workspace_archived boolean,
               task_number int, created_by_email text, created_by_name text)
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
           (w.archived_at is not null), t.task_number, cb.email, cb.display_name
    from public.tasks t join public.employees e on e.id = t.assignee_employee_id join public.employees cb on cb.id = t.created_by_employee_id join public.workspaces w on w.id = t.workspace_id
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

drop function if exists public.task_list_all(text, uuid, text, text, text, int, int);
create or replace function public.task_list_all(p_scope text default 'assigned', p_workspace uuid default null, p_status text default null, p_search text default null,
                                                p_sort text default 'deadline', p_limit int default 25, p_offset int default 0)
returns table (task_id uuid, workspace_id uuid, workspace_name text, workspace_role text, workspace_timezone text, workspace_archived boolean, title text, assignee_id uuid, assignee_email text,
               deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, completed_at timestamptz, is_assignee boolean, priority text,
               estimated_hours numeric, status text, assignees jsonb, total_count bigint,
               task_number int, created_by_id uuid, created_by_email text, created_by_name text)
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
           count(*) over (), t.task_number, t.created_by_employee_id, cb.email, cb.display_name
    from public.my_live_workspaces() mw
    join public.tasks t on t.workspace_id = mw.wid
    join public.employees e on e.id = t.assignee_employee_id
    join public.employees cb on cb.id = t.created_by_employee_id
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

create or replace function public.task_detail(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid; mgr boolean; assignee boolean;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id); assignee := exists (select 1 from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id and e.auth_user_id = auth.uid());
  if not (assignee or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  return jsonb_build_object('task_number', t.task_number, 'created_by_id', t.created_by_employee_id,
    'created_by_name', (select e.display_name from public.employees e where e.id = t.created_by_employee_id),
    'comment_count', (select count(*) from public.task_comments c where c.task_id = t.id),
    'can_edit', mgr and me is not null and t.state <> 'accepted' and not exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null),
    'can_edit_text', mgr and me is not null and t.state <> 'accepted' and t.revision_count = 0 and not exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null),
    'can_delete', mgr and me is not null and t.revision_count = 0 and not exists (select 1 from public.session_events e where e.type = 'TASK_START' and e.reason = t.id::text)
                  and not exists (select 1 from public.portfolio_entries p where p.task_id = t.id) and not exists (select 1 from public.workspaces w where w.id = t.workspace_id and w.archived_at is not null),
    'task_id', t.id, 'workspace_id', t.workspace_id, 'title', t.title, 'instructions', t.instructions, 'deadline', t.deadline, 'state', t.state, 'revision_count', t.revision_count, 'priority', t.priority, 'estimated_hours', t.estimated_hours, 'status', t.status,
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

-- ============================== grants: default deny, authenticated only ==============================
revoke execute on function public.tasks_number_assign(), public.tasks_guard(), public.tasks_append_only(), public.tasks_no_delete(), public.notif_from_comment(), public.notif_from_task_event()
  from public, anon, authenticated;
revoke execute on function public.task_create(uuid, uuid, text, text, timestamptz, text, numeric, uuid[], text, date), public.task_update(uuid, text, text, timestamptz, date, boolean, text, numeric, boolean),
  public.task_delete(uuid), public.task_assignee_add(uuid, uuid), public.task_assignee_remove(uuid, uuid), public.task_comment_add(uuid, text), public.task_comment_list(uuid, int, bigint),
  public.task_draft_save(uuid, uuid, text, text, timestamptz, text, numeric, text, uuid[]), public.task_draft_list(uuid), public.task_draft_delete(uuid), public.task_draft_publish(uuid),
  public.profile_get(), public.profile_set_job_title(text), public.profile_names(uuid),
  public.task_list(uuid, uuid, text, int, timestamptz, text, text, int, text), public.task_list_all(text, uuid, text, text, text, int, int), public.task_detail(uuid) from public, anon, authenticated;
grant execute on function public.task_create(uuid, uuid, text, text, timestamptz, text, numeric, uuid[], text, date), public.task_update(uuid, text, text, timestamptz, date, boolean, text, numeric, boolean),
  public.task_delete(uuid), public.task_assignee_add(uuid, uuid), public.task_assignee_remove(uuid, uuid), public.task_comment_add(uuid, text), public.task_comment_list(uuid, int, bigint),
  public.task_draft_save(uuid, uuid, text, text, timestamptz, text, numeric, text, uuid[]), public.task_draft_list(uuid), public.task_draft_delete(uuid), public.task_draft_publish(uuid),
  public.profile_get(), public.profile_set_job_title(text), public.profile_names(uuid),
  public.task_list(uuid, uuid, text, int, timestamptz, text, text, int, text), public.task_list_all(text, uuid, text, text, text, int, int), public.task_detail(uuid) to authenticated;
