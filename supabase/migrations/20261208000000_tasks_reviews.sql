-- Phase 3c: tasks, submissions (notes and https links) and private reviews. PREPARED LOCALLY, NOT APPLIED (needs its own approval and hosted-verification packet).
-- Depends on 20261204000000_workspace_hub.sql (roles, helpers). Independent of the monitoring migrations: a task never requires telemetry, screenshots or a rating.
-- Access: NO client privilege on any of the three tables (default deny, RLS on, no policy); everything is a SECURITY DEFINER function with an explicit caller check.
--   manager of the task's workspace: create tasks, read the workspace's tasks, review.      assignee: read their own tasks, submit.      everyone else: nothing.
-- State machine (enforced here, not in the UI):
--   assigned --submit (assignee)--> submitted --review accepted (manager)--> accepted
--                                       `--review changes_requested (manager)--> changes_requested --submit (assignee)--> submitted
--   * a submission must name the revision it builds on (p_expected_revision = tasks.revision_count): a stale or duplicate submit is refused (40001), never overwrites;
--   * a review applies only to the LATEST revision, only while the task is `submitted`, and only once (unique per submission); a reviewer is never the assignee;
--   * submissions and reviews are append-only (triggers refuse UPDATE and DELETE), so a new revision never replaces what was reviewed;
--   * tasks change only through these functions (a trigger pins workspace, assignee, creator, title, instructions, deadline and creation time).
-- Feedback is private to the assignee and the managers of that workspace. Links are user-supplied: https only (no spaces, at most 258 characters; PostgreSQL regular expressions allow at most 255 repetitions), validated here, never fetched by the server.

create table if not exists public.tasks (
  id uuid primary key default gen_random_uuid(),
  workspace_id uuid not null references public.workspaces(id),
  assignee_employee_id uuid not null references public.employees(id),
  created_by_employee_id uuid not null references public.employees(id),
  title text not null check (char_length(btrim(title)) between 1 and 120),
  instructions text not null check (char_length(btrim(instructions)) between 1 and 5000),     -- plain text: the UI must escape
  deadline timestamptz,                                                                        -- an instant (UTC); the UI shows it in the workspace timezone
  state text not null default 'assigned' check (state in ('assigned', 'submitted', 'changes_requested', 'accepted')),
  revision_count int not null default 0 check (revision_count >= 0),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (assignee_employee_id <> created_by_employee_id)
);
create index if not exists tasks_workspace_created on public.tasks (workspace_id, created_at desc);
create index if not exists tasks_assignee on public.tasks (assignee_employee_id, created_at desc);

create table if not exists public.task_submissions (
  id uuid primary key default gen_random_uuid(),
  task_id uuid not null references public.tasks(id),
  revision int not null check (revision >= 1),
  note text not null check (char_length(btrim(note)) between 1 and 5000),
  links jsonb not null default '[]'::jsonb
    check (jsonb_typeof(links) = 'array' and jsonb_array_length(links) <= 5
           and not jsonb_path_exists(links, '$[*] ? (@.type() != "string" || !(@ like_regex "^https://[^\\s<>\"]{3,250}$"))')),
  session_id uuid references public.work_sessions(id),                                         -- optional context; never required
  submitted_at timestamptz not null default now(),
  unique (task_id, revision)
);
create table if not exists public.task_reviews (
  id uuid primary key default gen_random_uuid(),
  submission_id uuid not null unique references public.task_submissions(id),                   -- one review per submission: a decision is never overwritten
  decision text not null check (decision in ('accepted', 'changes_requested')),
  feedback text check (char_length(feedback) <= 5000),
  reviewer_employee_id uuid not null references public.employees(id),
  reviewed_at timestamptz not null default now(),
  check (decision = 'accepted' or char_length(btrim(coalesce(feedback, ''))) >= 1)             -- asking for changes needs the reason
);
create index if not exists task_submissions_task on public.task_submissions (task_id, revision);

create or replace function public.tasks_append_only() returns trigger language plpgsql as $$
begin raise exception '% rows are append-only', tg_table_name using errcode = '42501'; end $$;
drop trigger if exists task_submissions_append_only on public.task_submissions;
create trigger task_submissions_append_only before update or delete on public.task_submissions for each row execute function public.tasks_append_only();
drop trigger if exists task_reviews_append_only on public.task_reviews;
create trigger task_reviews_append_only before update or delete on public.task_reviews for each row execute function public.tasks_append_only();
create or replace function public.tasks_guard() returns trigger language plpgsql as $$
begin
  if new.id is distinct from old.id or new.workspace_id is distinct from old.workspace_id or new.assignee_employee_id is distinct from old.assignee_employee_id
     or new.created_by_employee_id is distinct from old.created_by_employee_id or new.title is distinct from old.title or new.instructions is distinct from old.instructions
     or new.deadline is distinct from old.deadline or new.created_at is distinct from old.created_at then
    raise exception 'a task''s assignment, deadline and text are fixed after creation' using errcode = '42501'; end if;
  new.updated_at := now(); return new;
end $$;
drop trigger if exists tasks_guard on public.tasks;
create trigger tasks_guard before update on public.tasks for each row execute function public.tasks_guard();

alter table public.tasks enable row level security; alter table public.task_submissions enable row level security; alter table public.task_reviews enable row level security;
revoke all on table public.tasks, public.task_submissions, public.task_reviews from anon, authenticated;     -- default deny: no policy exists, no privilege is granted

-- ---------------------------------------------------------------------------------------------------------------
create or replace function public.task_links_ok(p_links jsonb) returns boolean language sql immutable set search_path = '' as $$
  select jsonb_typeof(p_links) = 'array' and jsonb_array_length(p_links) <= 5
     and not jsonb_path_exists(p_links, '$[*] ? (@.type() != "string" || !(@ like_regex "^https://[^\\s<>\"]{3,250}$"))')
$$;

-- Manager of the workspace publishes a task for a current member (not themselves). Returns the task id.
create or replace function public.task_create(p_workspace uuid, p_assignee uuid, p_title text, p_instructions text, p_deadline timestamptz default null) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); new_id uuid;
begin
  if me is null or not public.is_workspace_manager(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_assignee = me then raise exception 'a task is assigned to someone other than its author' using errcode = '42501'; end if;
  if not exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                 where m.workspace_id = p_workspace and m.employee_id = p_assignee and e.tenant_id = w.tenant_id) then raise exception 'the assignee is not a member of this workspace' using errcode = '42501'; end if;
  if p_deadline is not null and p_deadline <= now() then raise exception 'the deadline must be in the future' using errcode = '22023'; end if;
  insert into public.tasks (workspace_id, assignee_employee_id, created_by_employee_id, title, instructions, deadline) values (p_workspace, p_assignee, me, p_title, p_instructions, p_deadline) returning id into new_id;
  return new_id;
end $$;

-- The assignee submits revision (revision_count + 1). `p_expected_revision` must equal the current revision count: stale and duplicate submits are refused.
create or replace function public.task_submit(p_task uuid, p_expected_revision int, p_note text, p_links jsonb default '[]'::jsonb, p_session uuid default null) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare t public.tasks; rev int; sid uuid;
begin
  select * into t from public.tasks where id = p_task for update;
  if not found or not exists (select 1 from public.employees e where e.id = t.assignee_employee_id and e.auth_user_id = auth.uid())
     or not public.is_workspace_member(t.workspace_id) then raise exception 'no access to this task' using errcode = '42501'; end if;
  if t.state not in ('assigned', 'changes_requested') then raise exception 'this task is not open for a submission (state: %)', t.state using errcode = '55000'; end if;
  if p_expected_revision is distinct from t.revision_count then raise exception 'this task changed since you opened it; reload and try again' using errcode = '40001'; end if;
  if not public.task_links_ok(coalesce(p_links, '[]'::jsonb)) then raise exception 'links must be https addresses of at most 258 characters, at most 5 of them' using errcode = '22023'; end if;
  if p_session is not null and not exists (select 1 from public.work_sessions s where s.id = p_session and s.employee_id = t.assignee_employee_id and s.workspace_id = t.workspace_id) then
    raise exception 'the session is not one of yours in this workspace' using errcode = '42501'; end if;
  rev := t.revision_count + 1;
  insert into public.task_submissions (task_id, revision, note, links, session_id) values (t.id, rev, p_note, coalesce(p_links, '[]'::jsonb), p_session) returning id into sid;
  update public.tasks set state = 'submitted', revision_count = rev where id = t.id;
  return jsonb_build_object('submission_id', sid, 'revision', rev);
end $$;

-- A manager of the task's workspace decides on the LATEST revision, once. Never the assignee.
create or replace function public.task_review(p_submission uuid, p_decision text, p_feedback text default null) returns void
language plpgsql security definer set search_path = '' as $$
declare s public.task_submissions; t public.tasks; me uuid;
begin
  select * into s from public.task_submissions where id = p_submission;
  if not found then raise exception 'no access to this submission' using errcode = '42501'; end if;
  select * into t from public.tasks where id = s.task_id for update;
  me := public.workspace_employee_id(t.workspace_id);
  if me is null or not public.is_workspace_manager(t.workspace_id) or me = t.assignee_employee_id then raise exception 'no access to this submission' using errcode = '42501'; end if;
  if p_decision not in ('accepted', 'changes_requested') then raise exception 'decision must be accepted or changes_requested' using errcode = '22023'; end if;
  if t.state <> 'submitted' or s.revision <> t.revision_count then raise exception 'this revision is no longer the one awaiting review' using errcode = '40001'; end if;
  begin
    insert into public.task_reviews (submission_id, decision, feedback, reviewer_employee_id) values (s.id, p_decision, nullif(btrim(coalesce(p_feedback, '')), ''), me);
  exception when unique_violation then raise exception 'this submission has already been reviewed' using errcode = '40001'; end;
  update public.tasks set state = p_decision where id = t.id;
end $$;

-- Reads. Manager: the workspace's tasks (optionally one assignee). Employee: only their own. Feedback is not in the list.
create or replace function public.task_list(p_workspace uuid, p_assignee uuid default null, p_state text default null, p_limit int default 25, p_before timestamptz default null)
returns table (task_id uuid, title text, assignee_id uuid, assignee_email text, deadline timestamptz, state text, revision_count int, created_at timestamptz, updated_at timestamptz, is_assignee boolean)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); mgr boolean := public.is_workspace_manager(p_workspace);
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  if p_state is not null and p_state not in ('assigned', 'submitted', 'changes_requested', 'accepted') then raise exception 'unknown state' using errcode = '22023'; end if;
  return query
    select t.id, t.title, t.assignee_employee_id, e.email, t.deadline, t.state, t.revision_count, t.created_at, t.updated_at, t.assignee_employee_id = me
    from public.tasks t join public.employees e on e.id = t.assignee_employee_id
    where t.workspace_id = p_workspace and (mgr or t.assignee_employee_id = me) and (p_assignee is null or t.assignee_employee_id = p_assignee)
      and (p_state is null or t.state = p_state) and (p_before is null or t.created_at < p_before)
    order by t.created_at desc, t.id limit p_limit;
end $$;

-- One task in full: instructions, every revision with its review and private feedback. Assignee or manager of the workspace only; a missing id looks the same as a forbidden one.
create or replace function public.task_detail(p_task uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare t public.tasks; me uuid; mgr boolean; assignee boolean;
begin
  select * into t from public.tasks where id = p_task;
  if not found then raise exception 'no access to this task' using errcode = '42501'; end if;
  me := public.workspace_employee_id(t.workspace_id); mgr := public.is_workspace_manager(t.workspace_id); assignee := exists (select 1 from public.employees e where e.id = t.assignee_employee_id and e.auth_user_id = auth.uid());
  if not (assignee or (mgr and me is not null)) then raise exception 'no access to this task' using errcode = '42501'; end if;
  return jsonb_build_object('task_id', t.id, 'workspace_id', t.workspace_id, 'title', t.title, 'instructions', t.instructions, 'deadline', t.deadline, 'state', t.state, 'revision_count', t.revision_count,
    'created_at', t.created_at, 'updated_at', t.updated_at, 'timezone', public.mon_tz(t.workspace_id),
    'assignee_email', (select e.email from public.employees e where e.id = t.assignee_employee_id), 'author_email', (select e.email from public.employees e where e.id = t.created_by_employee_id),
    'is_assignee', assignee, 'can_submit', assignee and public.is_workspace_member(t.workspace_id) and t.state in ('assigned', 'changes_requested'),
    'can_review', mgr and me is distinct from t.assignee_employee_id and t.state = 'submitted',
    'revisions', coalesce((select jsonb_agg(jsonb_build_object('submission_id', s.id, 'revision', s.revision, 'note', s.note, 'links', s.links, 'session_id', s.session_id, 'submitted_at', s.submitted_at,
        'review', case when r.id is null then null else jsonb_build_object('decision', r.decision, 'feedback', r.feedback, 'reviewer_email', (select e.email from public.employees e where e.id = r.reviewer_employee_id), 'reviewed_at', r.reviewed_at) end) order by s.revision)
      from public.task_submissions s left join public.task_reviews r on r.submission_id = s.id where s.task_id = t.id), '[]'::jsonb));
end $$;

revoke execute on function public.tasks_append_only(), public.tasks_guard(), public.task_links_ok(jsonb), public.task_create(uuid, uuid, text, text, timestamptz), public.task_submit(uuid, int, text, jsonb, uuid),
  public.task_review(uuid, text, text), public.task_list(uuid, uuid, text, int, timestamptz), public.task_detail(uuid) from public, anon, authenticated;
grant execute on function public.task_create(uuid, uuid, text, text, timestamptz), public.task_submit(uuid, int, text, jsonb, uuid), public.task_review(uuid, text, text),
  public.task_list(uuid, uuid, text, int, timestamptz), public.task_detail(uuid) to authenticated;
