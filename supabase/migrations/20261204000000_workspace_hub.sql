-- Phase 3a workspace hub: minimal workspace-scoped roles, People and announcements.
-- PREPARED LOCALLY, NOT APPLIED. Applying needs explicit approval (see supabase/HUB_CONTRACT.md). Independent of the
-- Phase 2B activity tables. No live monitoring data is read or written by anything here.
--
-- Model
--  * A role is a property of a MEMBERSHIP (workspace_members.role: 'manager' | 'employee'), so it is workspace-scoped:
--    the same person can manage workspace A and be an employee in B.
--  * Authorization lives here, in RLS and in SECURITY DEFINER helpers with a fixed search_path, never in the web UI.
--  * Clients have NO way to change a role or a membership (no UPDATE/INSERT/DELETE grant on workspace_members): roles are
--    provisioned by the owner. workspaces.code stays the agent's clock-in code and is NOT an authorization credential
--    anywhere in this file; any invite credential must be a separate, expiring, revocable, hashed object (deferred).
--  * A membership only counts when the employee's tenant equals the workspace's tenant (a mistaken cross-tenant
--    membership row grants nothing).
--  * Older tables, their privileges and their policies are not changed, except for the one added column below.

alter table public.workspace_members
  add column if not exists role text not null default 'employee' check (role in ('manager', 'employee'));

-- ---------------------------------------------------------------------------------------------------------------
-- Helpers (SECURITY DEFINER so policies on other tables can ask without recursing through RLS). They answer only
-- about the CALLER (auth.uid()), so they reveal nothing about anyone else.
create or replace function public.is_workspace_member(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id)
$$;

create or replace function public.is_workspace_manager(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role = 'manager' and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id)
$$;

-- The caller's own employee id inside a workspace they belong to (null otherwise).
create or replace function public.workspace_employee_id(p_workspace uuid) returns uuid
language sql stable security definer set search_path = '' as $$
  select e.id
  from public.workspace_members m
  join public.employees e on e.id = m.employee_id
  join public.workspaces w on w.id = m.workspace_id
  where m.workspace_id = p_workspace and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id
$$;

-- ---------------------------------------------------------------------------------------------------------------
create table if not exists public.announcements (
  id uuid primary key default gen_random_uuid(),
  workspace_id uuid not null references public.workspaces(id),
  author_employee_id uuid not null references public.employees(id),
  title text not null check (char_length(btrim(title)) between 1 and 120),
  body text not null check (char_length(btrim(body)) between 1 and 5000),   -- plain text: clients must escape on display
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists announcements_workspace_created on public.announcements (workspace_id, created_at desc);
create index if not exists announcements_author on public.announcements (author_employee_id);

-- An edit may change the text only: not the workspace, the author, the id or the creation time.
create or replace function public.announcements_guard() returns trigger language plpgsql as $$
begin
  if new.id is distinct from old.id or new.workspace_id is distinct from old.workspace_id
     or new.author_employee_id is distinct from old.author_employee_id or new.created_at is distinct from old.created_at then
    raise exception 'an announcement cannot be moved or re-attributed' using errcode = '42501';
  end if;
  new.updated_at := now();
  return new;
end $$;
drop trigger if exists announcements_guard on public.announcements;
create trigger announcements_guard before update on public.announcements for each row execute function public.announcements_guard();

alter table public.announcements enable row level security;
revoke all on table public.announcements from anon, authenticated;
grant select, insert, update, delete on public.announcements to authenticated;

create policy announcements_member_read on public.announcements for select to authenticated
  using (public.is_workspace_member(workspace_id));
create policy announcements_manager_insert on public.announcements for insert to authenticated
  with check (public.is_workspace_manager(workspace_id) and author_employee_id = public.workspace_employee_id(workspace_id));
create policy announcements_manager_update on public.announcements for update to authenticated
  using (public.is_workspace_manager(workspace_id))
  with check (public.is_workspace_manager(workspace_id));
create policy announcements_manager_delete on public.announcements for delete to authenticated
  using (public.is_workspace_manager(workspace_id));

-- ---------------------------------------------------------------------------------------------------------------
-- The API the web app uses. Reads that need more than a table's own-row policy are SECURITY DEFINER with an explicit
-- membership check; writes are SECURITY INVOKER so the policies above are what authorizes them. A workspace id that does
-- not exist and one the caller does not belong to are answered identically (insufficient_privilege).

create or replace function public.hub_my_workspaces()
returns table (workspace_id uuid, name text, clock_in_code text, role text, joined_at timestamptz)
language sql stable security definer set search_path = '' as $$
  select w.id, w.name, w.code, m.role, m.created_at
  from public.workspace_members m
  join public.employees e on e.id = m.employee_id
  join public.workspaces w on w.id = m.workspace_id
  where e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id
  order by w.name
$$;

-- People: a manager sees every member of the workspace; an employee sees the managers and themselves.
create or replace function public.hub_people(p_workspace uuid)
returns table (employee_id uuid, email text, role text, joined_at timestamptz, is_me boolean)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); manager boolean := public.is_workspace_manager(p_workspace);
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return query
    select e.id, e.email, m.role, m.created_at, e.id = me
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and e.tenant_id = w.tenant_id
      and (manager or m.role = 'manager' or e.id = me)
    order by (m.role = 'manager') desc, e.email;
end $$;

create or replace function public.hub_list_announcements(p_workspace uuid)
returns table (id uuid, workspace_id uuid, title text, body text, author_email text, created_at timestamptz, updated_at timestamptz, can_manage boolean)
language plpgsql stable security definer set search_path = '' as $$
declare manager boolean := public.is_workspace_manager(p_workspace);
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return query
    select a.id, a.workspace_id, a.title, a.body, e.email, a.created_at, a.updated_at, manager
    from public.announcements a join public.employees e on e.id = a.author_employee_id
    where a.workspace_id = p_workspace
    order by a.created_at desc;
end $$;

create or replace function public.hub_post_announcement(p_workspace uuid, p_title text, p_body text) returns uuid
language plpgsql security invoker set search_path = '' as $$
declare new_id uuid; me uuid := public.workspace_employee_id(p_workspace);
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  insert into public.announcements (workspace_id, author_employee_id, title, body)
  values (p_workspace, me, p_title, p_body)
  returning id into new_id;
  return new_id;
end $$;

create or replace function public.hub_update_announcement(p_id uuid, p_title text, p_body text) returns void
language plpgsql security invoker set search_path = '' as $$
begin
  update public.announcements set title = p_title, body = p_body where id = p_id;
  if not found then raise exception 'not found or not permitted' using errcode = '42501'; end if;
end $$;

create or replace function public.hub_delete_announcement(p_id uuid) returns void
language plpgsql security invoker set search_path = '' as $$
begin
  delete from public.announcements where id = p_id;
  if not found then raise exception 'not found or not permitted' using errcode = '42501'; end if;
end $$;

-- Execute: signed-in users only (functions are executable by PUBLIC, and on the hosted project by anon, by default).
revoke execute on function public.is_workspace_member(uuid), public.is_workspace_manager(uuid), public.workspace_employee_id(uuid),
  public.hub_my_workspaces(), public.hub_people(uuid), public.hub_list_announcements(uuid),
  public.hub_post_announcement(uuid, text, text), public.hub_update_announcement(uuid, text, text),
  public.hub_delete_announcement(uuid), public.announcements_guard() from public, anon, authenticated;
grant execute on function public.is_workspace_member(uuid), public.is_workspace_manager(uuid), public.workspace_employee_id(uuid),
  public.hub_my_workspaces(), public.hub_people(uuid), public.hub_list_announcements(uuid),
  public.hub_post_announcement(uuid, text, text), public.hub_update_announcement(uuid, text, text),
  public.hub_delete_announcement(uuid) to authenticated;
