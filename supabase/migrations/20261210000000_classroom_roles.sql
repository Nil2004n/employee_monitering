-- Classroom-style roles: Owner teacher, Teacher, Student; joining by class code; membership management.
-- Stored roles: 'owner' (the primary teacher), 'manager' (a co-teacher), 'employee' (a student). The web app shows the Classroom words.
--  * owner and manager both count as teachers everywhere an existing rule asks is_workspace_manager(): every existing read/review rule is unchanged.
--  * ONE owner per workspace (unique index). The owner cannot be removed or demoted except by handing ownership to a current teacher.
--  * Teachers may promote a student to teacher (Classroom: a teacher can invite co-teachers) and remove students. Only the owner demotes or removes
--    a teacher and transfers ownership. A student or a co-teacher may leave; the owner may not (transfer first).
--  * Join code: a teacher turns the class code on/off and may rotate it. A code is only an invitation to become a STUDENT: it never grants a
--    teacher role, and it only works for a caller who already has an employee record in the workspace's own tenant (tenant isolation is kept:
--    this is deliberately NOT Classroom's open sign-up). The code is not the agent clock-in code (workspaces.code).
--  * No client privilege on the new table. Memberships change only through the functions below (SECURITY DEFINER, empty search_path).
-- Prepared locally; not applied until approved.

alter table public.workspace_members drop constraint if exists workspace_members_role_check;
alter table public.workspace_members add constraint workspace_members_role_check check (role in ('owner', 'manager', 'employee'));
create unique index if not exists workspace_members_one_owner on public.workspace_members (workspace_id) where role = 'owner';

create or replace function public.is_workspace_manager(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role in ('owner', 'manager') and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id)
$$;

create or replace function public.is_workspace_owner(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role = 'owner' and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id)
$$;

-- People: teachers see everyone in the workspace; a student sees the teachers and themselves (unchanged rule, owner counts as a teacher).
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
      and (manager or m.role in ('owner', 'manager') or e.id = me)
    order by (m.role = 'owner') desc, (m.role = 'manager') desc, e.email;
end $$;

-- ---------------------------------------------------------------------------------------------------------------
create table if not exists public.workspace_join_codes (
  workspace_id uuid primary key references public.workspaces(id),
  code text not null unique check (code ~ '^[0-9a-f]{12}$'),
  enabled boolean not null default false,
  rotated_at timestamptz not null default now()
);
alter table public.workspace_join_codes enable row level security;
revoke all on table public.workspace_join_codes from anon, authenticated;

-- A teacher reads the class code and its state (null code = never created).
create or replace function public.hub_join_info(p_workspace uuid)
returns table (code text, enabled boolean) language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_manager(p_workspace) then raise exception 'not permitted' using errcode = '42501'; end if;
  return query select c.code, c.enabled from public.workspace_join_codes c where c.workspace_id = p_workspace;
end $$;

-- A teacher turns the class code on or off; p_rotate issues a fresh code (the old one stops working at once).
create or replace function public.hub_join_set(p_workspace uuid, p_enabled boolean, p_rotate boolean default false)
returns text language plpgsql security definer set search_path = '' as $$
declare v text; n int := 0;
begin
  if not public.is_workspace_manager(p_workspace) then raise exception 'not permitted' using errcode = '42501'; end if;
  if p_enabled is null then raise exception 'p_enabled is required' using errcode = '22023'; end if;
  select c.code into v from public.workspace_join_codes c where c.workspace_id = p_workspace for update;
  if v is null or coalesce(p_rotate, false) then
    loop
      n := n + 1;
      v := substr(replace(gen_random_uuid()::text, '-', ''), 1, 12);
      begin
        insert into public.workspace_join_codes(workspace_id, code, enabled) values (p_workspace, v, p_enabled)
          on conflict (workspace_id) do update set code = excluded.code, enabled = excluded.enabled, rotated_at = now();
        exit;
      exception when unique_violation then if n > 5 then raise; end if; end;
    end loop;
  else
    update public.workspace_join_codes set enabled = p_enabled where workspace_id = p_workspace;
  end if;
  return v;
end $$;

-- Join as a STUDENT with the class code. Same answer for a wrong, rotated, disabled or cross-tenant code (no oracle). Joining twice changes nothing.
create or replace function public.hub_join(p_code text) returns uuid language plpgsql security definer set search_path = '' as $$
declare w uuid; emp uuid;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  select c.workspace_id, e.id into w, emp
  from public.workspace_join_codes c
  join public.workspaces ws on ws.id = c.workspace_id
  join public.employees e on e.tenant_id = ws.tenant_id and e.auth_user_id = auth.uid()
  where c.code = lower(btrim(coalesce(p_code, ''))) and c.enabled;
  if w is null then raise exception 'invalid or disabled class code' using errcode = '42501'; end if;
  insert into public.workspace_members(workspace_id, employee_id, role) values (w, emp, 'employee') on conflict (workspace_id, employee_id) do nothing;
  return w;
end $$;

-- Change a role. Owner: promote a student, demote a teacher, or hand ownership to a teacher (the owner becomes a teacher). A teacher may promote a student
-- to teacher. Nobody else changes roles; no one is promoted or demoted into or out of 'owner' any other way.
create or replace function public.hub_set_role(p_workspace uuid, p_employee uuid, p_role text) returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); cur text; mine text;
begin
  if me is null or not public.is_workspace_manager(p_workspace) then raise exception 'not permitted' using errcode = '42501'; end if;
  if p_role is null or p_role not in ('owner', 'manager', 'employee') then raise exception 'unknown role' using errcode = '22023'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  select m.role into cur from public.workspace_members m
    join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.employee_id = p_employee and e.tenant_id = w.tenant_id for update of m;
  if cur is null then raise exception 'not permitted' using errcode = '42501'; end if;
  if cur = p_role then return; end if;
  if cur = 'owner' then raise exception 'the owner cannot be demoted; transfer ownership first' using errcode = '42501'; end if;
  if p_role = 'owner' then
    if mine <> 'owner' or cur <> 'manager' then raise exception 'only the owner can hand ownership to a current teacher' using errcode = '42501'; end if;
    update public.workspace_members set role = 'manager' where workspace_id = p_workspace and employee_id = me;
    update public.workspace_members set role = 'owner' where workspace_id = p_workspace and employee_id = p_employee;
  elsif p_role = 'manager' and cur = 'employee' then
    update public.workspace_members set role = 'manager' where workspace_id = p_workspace and employee_id = p_employee;
  elsif p_role = 'employee' and cur = 'manager' then
    if mine <> 'owner' then raise exception 'only the owner can demote a teacher' using errcode = '42501'; end if;
    update public.workspace_members set role = 'employee' where workspace_id = p_workspace and employee_id = p_employee;
  else raise exception 'not permitted' using errcode = '42501';
  end if;
end $$;

-- Leave or remove. Anyone but the owner may leave. A teacher may remove a student; the owner may remove a teacher; the owner is never removable.
create or replace function public.hub_remove_member(p_workspace uuid, p_employee uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); cur text; mine text;
begin
  if me is null then raise exception 'not permitted' using errcode = '42501'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  select m.role into cur from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = p_employee for update;
  if cur is null then raise exception 'not permitted' using errcode = '42501'; end if;
  if cur = 'owner' then raise exception 'the owner cannot be removed; transfer ownership first' using errcode = '42501'; end if;
  if p_employee = me or (cur = 'employee' and mine in ('owner', 'manager')) or (cur = 'manager' and mine = 'owner') then
    delete from public.workspace_members where workspace_id = p_workspace and employee_id = p_employee;
  else raise exception 'not permitted' using errcode = '42501';
  end if;
end $$;

revoke execute on function public.is_workspace_owner(uuid), public.hub_join_info(uuid), public.hub_join_set(uuid, boolean, boolean), public.hub_join(text),
  public.hub_set_role(uuid, uuid, text), public.hub_remove_member(uuid, uuid) from public, anon, authenticated;
grant execute on function public.is_workspace_owner(uuid), public.hub_join_info(uuid), public.hub_join_set(uuid, boolean, boolean), public.hub_join(text),
  public.hub_set_role(uuid, uuid, text), public.hub_remove_member(uuid, uuid) to authenticated;
