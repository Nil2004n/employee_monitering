-- Phase 3d: private work profile and opt-in portfolio. PREPARED LOCALLY, NOT APPLIED (needs its own approval and hosted-verification packet).
-- Depends on 20261204000000_workspace_hub.sql, 20261205000000_monitoring_sessions.sql (mon_can_read) and 20261208000000_tasks_reviews.sql (tasks, reviews).
-- PRIVATE BY DEFAULT: every entry starts as a draft that only its employee can read. PUBLIC ONLY THROUGH TWO FUNCTIONS with an explicit field allowlist:
--   public_portfolio_list / public_portfolio_entry return published entries and nothing else; anonymous callers never touch a table.
--   Allowlist: id, display_name (a name the employee chose, never an email), title, contribution, summary, public_link, published_at, accepted_by_manager.
--   NEVER exposed: employee id or email, workspace, task title or instructions, submissions, review comments, feedback, timesheets, telemetry, screenshots, logs, ratings.
-- PUBLISHING IS SWITCHED OFF in the database until the owner approves publication and takedown rules (portfolio_settings.publishing_enabled, default false):
-- while it is off, nothing can be newly published. Editing a published entry returns it to draft, so only content the employee previewed and published is ever public.
-- "Accepted by a workspace manager" is DERIVED from a real accepted review of the linked task (never typed by the employee) and is the only review fact made public.
-- It is not a claim of Git or code verification. Employer or client material is never published automatically: nothing is copied from a task.

create table if not exists public.portfolio_settings (
  singleton boolean primary key default true check (singleton),
  publishing_enabled boolean not null default false,
  updated_at timestamptz not null default now()
);
insert into public.portfolio_settings (singleton) values (true) on conflict do nothing;
alter table public.portfolio_settings enable row level security;
revoke all on table public.portfolio_settings from anon, authenticated;

create table if not exists public.portfolio_entries (
  id uuid primary key default gen_random_uuid(),
  employee_id uuid not null references public.employees(id),
  workspace_id uuid not null references public.workspaces(id),                         -- private context: where the work was done
  task_id uuid references public.tasks(id),                                             -- optional private link to reviewed work (only for the marker)
  display_name text check (char_length(btrim(display_name)) between 1 and 60),
  title text not null check (char_length(btrim(title)) between 1 and 100),
  contribution text not null check (char_length(btrim(contribution)) between 1 and 500),
  summary text not null check (char_length(btrim(summary)) between 1 and 1000),
  public_link text check (public_link ~ '^https://[^[:space:]<>"]{3,250}$'),
  status text not null default 'draft' check (status in ('draft', 'published')),
  published_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check ((status = 'published') = (published_at is not null)),
  check (status = 'draft' or display_name is not null)
);
create index if not exists portfolio_entries_employee on public.portfolio_entries (employee_id, created_at desc);
create index if not exists portfolio_entries_published on public.portfolio_entries (published_at desc) where status = 'published';
alter table public.portfolio_entries enable row level security;
revoke all on table public.portfolio_entries from anon, authenticated;                  -- default deny: only the functions below

create or replace function public.portfolio_accepted(p_entry public.portfolio_entries) returns boolean
language sql stable security definer set search_path = '' as $$
  select p_entry.task_id is not null and exists (
    select 1 from public.tasks t join public.task_submissions s on s.task_id = t.id join public.task_reviews r on r.submission_id = s.id
    where t.id = p_entry.task_id and t.assignee_employee_id = p_entry.employee_id and t.workspace_id = p_entry.workspace_id and t.state = 'accepted' and r.decision = 'accepted')
$$;

-- The caller's own employee row in a workspace they belong to.
create or replace function public.portfolio_me(p_workspace uuid) returns uuid language sql stable security definer set search_path = '' as $$
  select public.workspace_employee_id(p_workspace) $$;

create or replace function public.portfolio_status() returns jsonb language sql stable security definer set search_path = '' as $$
  select jsonb_build_object('publishing_enabled', (select publishing_enabled from public.portfolio_settings where singleton)) $$;

-- Create (p_id null) or edit an OWN draft. Editing a published entry returns it to draft (unpublished) so that what is public was always previewed.
create or replace function public.portfolio_save(p_workspace uuid, p_id uuid, p_task uuid, p_display_name text, p_title text, p_contribution text, p_summary text, p_public_link text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.portfolio_me(p_workspace); rid uuid;
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_task is not null and not exists (select 1 from public.tasks t where t.id = p_task and t.workspace_id = p_workspace and t.assignee_employee_id = me) then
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

-- EXACTLY what the public would see, for the owner, plus what stops publishing. The allowlisted projection of one entry (shared with the public functions).
create or replace function public.portfolio_projection(p_entry public.portfolio_entries) returns jsonb
language sql stable security definer set search_path = '' as $$
  select jsonb_build_object('id', p_entry.id, 'display_name', p_entry.display_name, 'title', p_entry.title, 'contribution', p_entry.contribution, 'summary', p_entry.summary,
                            'public_link', p_entry.public_link, 'published_at', p_entry.published_at, 'accepted_by_manager', public.portfolio_accepted(p_entry))
$$;

create or replace function public.portfolio_mine(p_workspace uuid, p_limit int default 25, p_before timestamptz default null) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.portfolio_me(p_workspace);
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 50 then raise exception 'limit must be between 1 and 50' using errcode = '22023'; end if;
  return jsonb_build_object('publishing_enabled', (select publishing_enabled from public.portfolio_settings where singleton),
    'entries', coalesce((select jsonb_agg(jsonb_build_object('status', e.status, 'task_id', e.task_id, 'created_at', e.created_at, 'updated_at', e.updated_at, 'preview', public.portfolio_projection(e),
         'blockers', case when e.display_name is null then jsonb_build_array('Choose the name to show publicly') else '[]'::jsonb end) order by e.created_at desc, e.id)
       from (select * from public.portfolio_entries x where x.employee_id = me and x.workspace_id = p_workspace and (p_before is null or x.created_at < p_before) order by x.created_at desc, x.id limit p_limit) e), '[]'::jsonb));
end $$;

create or replace function public.portfolio_publish(p_entry uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare e public.portfolio_entries;
begin
  select * into e from public.portfolio_entries where id = p_entry for update;
  if not found or not exists (select 1 from public.employees x where x.id = e.employee_id and x.auth_user_id = auth.uid()) then raise exception 'no access to this entry' using errcode = '42501'; end if;
  if not (select publishing_enabled from public.portfolio_settings where singleton) then raise exception 'publishing is switched off for this project' using errcode = '55000'; end if;
  if e.display_name is null then raise exception 'choose the name to show publicly first' using errcode = '22023'; end if;
  update public.portfolio_entries set status = 'published', published_at = now(), updated_at = now() where id = e.id;
end $$;

create or replace function public.portfolio_unpublish(p_entry uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  update public.portfolio_entries set status = 'draft', published_at = null, updated_at = now()
   where id = p_entry and exists (select 1 from public.employees x where x.id = employee_id and x.auth_user_id = auth.uid());
  if not found then raise exception 'no access to this entry' using errcode = '42501'; end if;
end $$;

-- PUBLIC projection. Published entries only; no table is reachable by anonymous callers. A missing and an unpublished entry are the same (null).
create or replace function public.public_portfolio_list(p_limit int default 24, p_before timestamptz default null) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
begin
  if p_limit is null or p_limit < 1 or p_limit > 48 then raise exception 'limit must be between 1 and 48' using errcode = '22023'; end if;
  return coalesce((select jsonb_agg(public.portfolio_projection(e) order by e.published_at desc, e.id)
                   from (select * from public.portfolio_entries x where x.status = 'published' and (p_before is null or x.published_at < p_before) order by x.published_at desc, x.id limit p_limit) e), '[]'::jsonb);
end $$;
create or replace function public.public_portfolio_entry(p_id uuid) returns jsonb
language sql stable security definer set search_path = '' as $$
  select public.portfolio_projection(e) from public.portfolio_entries e where e.id = p_id and e.status = 'published'
$$;

-- Private profile: the tasks of one employee in ONE workspace with their review outcome. Same rule as the monitoring views (own, or a manager of that workspace for a current member).
create or replace function public.profile_history(p_workspace uuid, p_employee uuid, p_limit int default 25, p_before timestamptz default null)
returns table (task_id uuid, title text, state text, deadline timestamptz, revision_count int, last_submitted_at timestamptz, accepted_at timestamptz, created_at timestamptz, is_own boolean)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.mon_can_read(p_workspace, p_employee) then raise exception 'no access to these records' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query
    select t.id, t.title, t.state, t.deadline, t.revision_count, (select max(s.submitted_at) from public.task_submissions s where s.task_id = t.id),
           (select max(r.reviewed_at) from public.task_submissions s join public.task_reviews r on r.submission_id = s.id where s.task_id = t.id and r.decision = 'accepted'), t.created_at,
           exists (select 1 from public.employees e where e.id = p_employee and e.auth_user_id = auth.uid())
    from public.tasks t where t.workspace_id = p_workspace and t.assignee_employee_id = p_employee and (p_before is null or t.created_at < p_before)
    order by t.created_at desc, t.id limit p_limit;
end $$;

revoke execute on function public.portfolio_accepted(public.portfolio_entries), public.portfolio_me(uuid), public.portfolio_projection(public.portfolio_entries), public.portfolio_status(),
  public.portfolio_save(uuid, uuid, uuid, text, text, text, text, text), public.portfolio_mine(uuid, int, timestamptz), public.portfolio_publish(uuid), public.portfolio_unpublish(uuid),
  public.public_portfolio_list(int, timestamptz), public.public_portfolio_entry(uuid), public.profile_history(uuid, uuid, int, timestamptz) from public, anon, authenticated;
grant execute on function public.portfolio_status(), public.portfolio_save(uuid, uuid, uuid, text, text, text, text, text), public.portfolio_mine(uuid, int, timestamptz), public.portfolio_publish(uuid),
  public.portfolio_unpublish(uuid), public.profile_history(uuid, uuid, int, timestamptz) to authenticated;
grant execute on function public.public_portfolio_list(int, timestamptz), public.public_portfolio_entry(uuid) to anon, authenticated;   -- the ONLY functions anonymous callers may run
