-- Workspace administration: sign-up onboarding, workspace creation, invitations, Owner / Admin / Collaborator, ownership transfer, and monitoring access kept
-- SEPARATE from administration. Forward-only; PREPARED LOCALLY, NOT APPLIED anywhere. Depends on 20261204 (hub), 20261205 (mon_can_read), 20261209 (profile_history), 20261210 (owner role).
--
-- Roles (per workspace; stored values are unchanged, so everything built on is_workspace_manager() keeps working):
--     Owner = 'owner'    Admin = 'manager'    Collaborator = 'employee'
-- Owner: settings, membership, appoint/remove Admins, invite Admins and Collaborators, remove Collaborators, grant monitoring access, transfer ownership (confirmed, atomic).
-- Admin: routine settings, invite and remove Collaborators, the existing manager actions (tasks, reviews, announcements, class code). NOT: grant Admin, change or remove the Owner or another Admin, transfer ownership.
-- Collaborator: participate; own records under the existing rules; no member management.
-- ONE Owner per workspace (unique index from 20261210). The Owner cannot leave, self-demote or be removed; ownership only moves through ws_transfer_ownership (the former Owner becomes Admin).
--
-- Monitoring is NOT an administration right. workspace_members.monitoring_access:
--     NULL  = the legacy rule: an existing owner/manager keeps reading monitoring records exactly as before (no backfill, no change for existing workspaces)
--     TRUE  = explicitly granted by the Owner;   FALSE = explicitly not granted
-- Every membership created or changed by the functions below gets an EXPLICIT value (false unless the Owner grants it). Telemetry, screenshots, ratings, sessions and timesheets (mon_can_read) require it;
-- reading a member's task history and portfolio-independent profile (ws_can_read_work) does not.
-- Existing workspaces get their first Owner only through a separately approved backfill (never by row order, seniority or first sign-in): see supabase/WORKSPACE_ADMIN.md.
-- Sign-up never attaches anyone to a workspace. Every account has at most ONE employee record (one organisation), which is what the Java agent's lookups assume.

alter table public.workspace_members add column if not exists monitoring_access boolean;

create or replace function public.is_workspace_monitor(p_workspace uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.role in ('owner', 'manager') and coalesce(m.monitoring_access, true)
      and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id)
$$;

-- The single monitoring rule: own records, or a teacher/admin/owner WITH monitoring access, of the record's workspace, for a current member.
create or replace function public.mon_can_read(p_workspace uuid, p_employee uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.employees e
    join public.workspaces w on w.id = p_workspace
    where e.id = p_employee and e.tenant_id = w.tenant_id
      and (e.auth_user_id = auth.uid()
           or (public.is_workspace_monitor(p_workspace)
               and exists (select 1 from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = p_employee)))
  )
$$;

-- Work records that are administration, not monitoring: the task history of a current member, for the member or an Owner/Admin of that workspace.
create or replace function public.ws_can_read_work(p_workspace uuid, p_employee uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from public.employees e
    join public.workspaces w on w.id = p_workspace
    where e.id = p_employee and e.tenant_id = w.tenant_id
      and (e.auth_user_id = auth.uid()
           or (public.is_workspace_manager(p_workspace)
               and exists (select 1 from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = p_employee)))
  )
$$;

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
    from public.tasks t where t.workspace_id = p_workspace and t.assignee_employee_id = p_employee and (p_before is null or t.created_at < p_before)
    order by t.created_at desc, t.id limit p_limit;
end $$;

-- ---------------------------------------------------------------------------------------------------------------
-- Roles. Only the Owner changes roles; 'owner' is never set here (see ws_transfer_ownership). A role change never carries monitoring access along: it becomes an explicit false.
create or replace function public.hub_set_role(p_workspace uuid, p_employee uuid, p_role text) returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); cur text;
begin
  if me is null or not public.is_workspace_owner(p_workspace) then raise exception 'only the Owner can change roles' using errcode = '42501'; end if;
  if p_role is null or p_role not in ('manager', 'employee') then raise exception 'role must be admin or collaborator; ownership moves only through a confirmed transfer' using errcode = '22023'; end if;
  select m.role into cur from public.workspace_members m
    join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.employee_id = p_employee and e.tenant_id = w.tenant_id for update of m;
  if cur is null then raise exception 'not permitted' using errcode = '42501'; end if;
  if cur = 'owner' then raise exception 'the Owner cannot be demoted; transfer ownership first' using errcode = '42501'; end if;
  if cur = p_role then return; end if;
  update public.workspace_members set role = p_role, monitoring_access = false where workspace_id = p_workspace and employee_id = p_employee;
end $$;

-- Ownership transfer: explicit, confirmed by typing the workspace identifier, atomic, serialised on the workspace row so two transfers cannot both succeed or leave it ownerless.
create or replace function public.ws_transfer_ownership(p_workspace uuid, p_to uuid, p_confirm text) returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid; w public.workspaces; cur text;
begin
  select * into w from public.workspaces where id = p_workspace for update;
  if not found then raise exception 'not permitted' using errcode = '42501'; end if;
  me := public.workspace_employee_id(p_workspace);
  if me is null or not public.is_workspace_owner(p_workspace) then raise exception 'only the Owner can transfer ownership' using errcode = '42501'; end if;
  if p_confirm is distinct from w.code then raise exception 'type the workspace identifier exactly to confirm the transfer' using errcode = '22023'; end if;
  if p_to is null or p_to = me then raise exception 'choose another member to become the Owner' using errcode = '22023'; end if;
  select m.role into cur from public.workspace_members m join public.employees e on e.id = m.employee_id
    where m.workspace_id = p_workspace and m.employee_id = p_to and e.tenant_id = w.tenant_id for update of m;
  if cur is null or cur = 'owner' then raise exception 'the new Owner must be a current member of this workspace' using errcode = '42501'; end if;
  -- the former Owner becomes Admin and keeps whatever monitoring access they effectively had; the new Owner keeps theirs (a Collaborator has none)
  update public.workspace_members set role = 'manager', monitoring_access = coalesce(monitoring_access, true) where workspace_id = p_workspace and employee_id = me;
  update public.workspace_members set role = 'owner', monitoring_access = coalesce(monitoring_access, cur = 'manager') where workspace_id = p_workspace and employee_id = p_to;
end $$;

-- Monitoring access is the Owner's explicit decision, for an Owner or Admin of the workspace (including themself).
create or replace function public.ws_set_monitoring(p_workspace uuid, p_employee uuid, p_enabled boolean) returns void
language plpgsql security definer set search_path = '' as $$
declare cur text;
begin
  if not public.is_workspace_owner(p_workspace) then raise exception 'only the Owner can grant or withdraw monitoring access' using errcode = '42501'; end if;
  if p_enabled is null then raise exception 'p_enabled is required' using errcode = '22023'; end if;
  select m.role into cur from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and m.employee_id = p_employee and e.tenant_id = w.tenant_id for update of m;
  if cur is null then raise exception 'not permitted' using errcode = '42501'; end if;
  if cur not in ('owner', 'manager') then raise exception 'monitoring access applies to the Owner and Admins only; Collaborators never read other people''s records' using errcode = '22023'; end if;
  update public.workspace_members set monitoring_access = p_enabled where workspace_id = p_workspace and employee_id = p_employee;
end $$;

-- ---------------------------------------------------------------------------------------------------------------
-- Creating a workspace: one transaction, creator taken from the session, no tenant or role accepted from the caller.
-- A signed-in, email-confirmed account with no employee record gets its own organisation (tenant); an account that already has one workspace-capable record uses
-- that record's organisation. Never an organisation the caller does not belong to.
create or replace function public.ws_create(p_name text, p_slug text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare uid uuid := auth.uid(); nm text := btrim(coalesce(p_name, '')); sl text := lower(btrim(coalesce(p_slug, ''))); mail text; emp uuid; ten uuid; n int; w uuid;
begin
  if uid is null then raise exception 'sign in first' using errcode = '42501'; end if;
  perform pg_advisory_xact_lock(hashtext(uid::text));
  select u.email into mail from auth.users u where u.id = uid and u.email_confirmed_at is not null;
  if mail is null then raise exception 'confirm your email address before creating a workspace' using errcode = '42501'; end if;
  if char_length(nm) not between 1 and 80 then raise exception 'the workspace name must be 1 to 80 characters' using errcode = '22023'; end if;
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
    insert into public.workspaces (tenant_id, code, name) values (ten, upper(sl), nm) returning id into w;
  exception when unique_violation then raise exception 'that workspace identifier is already taken' using errcode = '23505'; end;
  insert into public.workspace_members (workspace_id, employee_id, role, monitoring_access) values (w, emp, 'owner', false);
  return w;
end $$;

-- ---------------------------------------------------------------------------------------------------------------
-- Invitations: single-use, expiring (7 days), revocable, bound to one email, accepted only by that VERIFIED account. The token is returned once to whoever sends or resends it
-- (the controlled local link workflow: nothing is emailed) and only its SHA-256 is stored. Holding a token is useless without the intended signed-in, email-confirmed account.
create table if not exists public.workspace_invitations (
  id uuid primary key default gen_random_uuid(),
  workspace_id uuid not null references public.workspaces(id),
  email text not null check (email = lower(email) and char_length(email) <= 254 and email ~ '^[^@[:space:]]+@[^@[:space:]]+[.][^@[:space:]]+$'),
  role text not null check (role in ('manager', 'employee')),
  token_hash text not null unique,
  invited_by uuid not null references public.employees(id),
  status text not null default 'pending' check (status in ('pending', 'accepted', 'revoked')),
  created_at timestamptz not null default now(),
  expires_at timestamptz not null,
  accepted_by uuid references public.employees(id),
  accepted_at timestamptz,
  check ((status = 'accepted') = (accepted_by is not null))
);
create unique index if not exists workspace_invitations_one_pending on public.workspace_invitations (workspace_id, email) where status = 'pending';
alter table public.workspace_invitations enable row level security;
revoke all on table public.workspace_invitations from anon, authenticated;

create or replace function public.ws_invite_ok(i public.workspace_invitations) returns boolean
language sql stable security definer set search_path = '' as $$
  select i.status = 'pending' and i.expires_at > now()
     and exists (select 1 from auth.users u where u.id = auth.uid() and u.email_confirmed_at is not null and lower(u.email) = i.email)
     and exists (select 1 from public.workspace_members m where m.workspace_id = i.workspace_id and m.employee_id = i.invited_by
                 and (m.role = 'owner' or (m.role = 'manager' and i.role = 'employee')))          -- the inviter must STILL be allowed to grant this role
$$;

create or replace function public.ws_invite(p_workspace uuid, p_email text, p_role text) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); mine text; em text := lower(btrim(coalesce(p_email, ''))); raw text; iid uuid; exp timestamptz := now() + interval '7 days';
begin
  if me is null then raise exception 'not permitted' using errcode = '42501'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  if mine not in ('owner', 'manager') then raise exception 'not permitted' using errcode = '42501'; end if;
  if p_role is null or p_role not in ('manager', 'employee') then raise exception 'role must be admin or collaborator' using errcode = '22023'; end if;
  if p_role = 'manager' and mine <> 'owner' then raise exception 'only the Owner can invite an Admin' using errcode = '42501'; end if;
  if char_length(em) > 254 or em !~ '^[^@[:space:]]+@[^@[:space:]]+[.][^@[:space:]]+$' then raise exception 'enter a valid email address' using errcode = '22023'; end if;
  if exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id where m.workspace_id = p_workspace and lower(e.email) = em) then
    raise exception 'that person is already a member; their role is not changed by an invitation' using errcode = '23505'; end if;
  update public.workspace_invitations set status = 'revoked' where workspace_id = p_workspace and email = em and status = 'pending' and expires_at <= now();
  if (select count(*) from public.workspace_invitations i where i.workspace_id = p_workspace and i.status = 'pending') >= 50 then raise exception 'too many pending invitations; revoke some first' using errcode = '22023'; end if;
  raw := replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '');
  begin
    insert into public.workspace_invitations (workspace_id, email, role, token_hash, invited_by, expires_at)
    values (p_workspace, em, p_role, encode(sha256(convert_to(raw, 'UTF8')), 'hex'), me, exp) returning id into iid;
  exception when unique_violation then raise exception 'an invitation to this address is already pending; resend or revoke it' using errcode = '23505'; end;
  return jsonb_build_object('id', iid, 'email', em, 'role', p_role, 'token', raw, 'expires_at', exp);
end $$;

-- Pending invitations (no tokens). Owner and Admins only.
create or replace function public.ws_invitations(p_workspace uuid)
returns table (id uuid, email text, role text, state text, invited_by_email text, created_at timestamptz, expires_at timestamptz, can_manage boolean)
language plpgsql stable security definer set search_path = '' as $$
declare mine text;
begin
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = public.workspace_employee_id(p_workspace);
  if mine is null or mine not in ('owner', 'manager') then raise exception 'not permitted' using errcode = '42501'; end if;
  return query
    select i.id, i.email, i.role, case when i.expires_at > now() then 'pending' else 'expired' end, e.email, i.created_at, i.expires_at, (mine = 'owner' or i.role = 'employee')
    from public.workspace_invitations i join public.employees e on e.id = i.invited_by
    where i.workspace_id = p_workspace and i.status = 'pending' order by i.created_at desc limit 100;
end $$;

create or replace function public.ws_invite_revoke(p_invitation uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare i public.workspace_invitations; mine text;
begin
  select * into i from public.workspace_invitations where id = p_invitation for update;
  if not found then raise exception 'not permitted' using errcode = '42501'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = i.workspace_id and m.employee_id = public.workspace_employee_id(i.workspace_id);
  if mine is null or mine not in ('owner', 'manager') or (i.role = 'manager' and mine <> 'owner') then raise exception 'not permitted' using errcode = '42501'; end if;
  if i.status <> 'pending' then raise exception 'this invitation is no longer pending' using errcode = '55000'; end if;
  update public.workspace_invitations set status = 'revoked' where id = i.id;
end $$;

-- Resend = a NEW token and a new 7 days for the SAME pending invitation (same email, same role); the old link stops working. It never touches a membership.
create or replace function public.ws_invite_resend(p_invitation uuid) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare i public.workspace_invitations; mine text; raw text; exp timestamptz := now() + interval '7 days';
begin
  select * into i from public.workspace_invitations where id = p_invitation for update;
  if not found then raise exception 'not permitted' using errcode = '42501'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = i.workspace_id and m.employee_id = public.workspace_employee_id(i.workspace_id);
  if mine is null or mine not in ('owner', 'manager') or (i.role = 'manager' and mine <> 'owner') then raise exception 'not permitted' using errcode = '42501'; end if;
  if i.status <> 'pending' then raise exception 'this invitation is no longer pending' using errcode = '55000'; end if;
  raw := replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '');
  update public.workspace_invitations set token_hash = encode(sha256(convert_to(raw, 'UTF8')), 'hex'), expires_at = exp where id = i.id;
  return jsonb_build_object('id', i.id, 'email', i.email, 'role', i.role, 'token', raw, 'expires_at', exp);
end $$;

-- What an invitation says, shown only to the intended, verified, signed-in account. Every other case gets the same refusal (no oracle).
create or replace function public.ws_invite_lookup(p_token text) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare i public.workspace_invitations;
begin
  select * into i from public.workspace_invitations where token_hash = encode(sha256(convert_to(coalesce(p_token, ''), 'UTF8')), 'hex');
  if not found or not public.ws_invite_ok(i) then raise exception 'this invitation is not valid for this account' using errcode = '42501'; end if;
  return jsonb_build_object('workspace_name', (select w.name from public.workspaces w where w.id = i.workspace_id), 'role', i.role, 'email', i.email, 'expires_at', i.expires_at);
end $$;

create or replace function public.ws_invite_accept(p_token text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare i public.workspace_invitations; w public.workspaces; emp uuid; ten uuid; n int;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  perform pg_advisory_xact_lock(hashtext(auth.uid()::text));
  select * into i from public.workspace_invitations where token_hash = encode(sha256(convert_to(coalesce(p_token, ''), 'UTF8')), 'hex') for update;
  if not found or not public.ws_invite_ok(i) then raise exception 'this invitation is not valid for this account (it may be expired, revoked, already used or meant for someone else)' using errcode = '42501'; end if;
  select * into w from public.workspaces where id = i.workspace_id;
  select count(*) into n from public.employees e where e.auth_user_id = auth.uid();
  if n > 1 then raise exception 'this account has more than one employee record; contact the administrator' using errcode = '55000'; end if;
  if n = 1 then
    select e.id, e.tenant_id into emp, ten from public.employees e where e.auth_user_id = auth.uid();
    if ten <> w.tenant_id then raise exception 'this account belongs to another organisation and cannot join this workspace' using errcode = '42501'; end if;
  else
    insert into public.employees (tenant_id, auth_user_id, email) values (w.tenant_id, auth.uid(), (select u.email from auth.users u where u.id = auth.uid())) returning id into emp;
  end if;
  if exists (select 1 from public.workspace_members m where m.workspace_id = w.id and m.employee_id = emp) then raise exception 'you are already a member of this workspace' using errcode = '23505'; end if;
  insert into public.workspace_members (workspace_id, employee_id, role, monitoring_access) values (w.id, emp, i.role, false);
  update public.workspace_invitations set status = 'accepted', accepted_by = emp, accepted_at = now() where id = i.id;
  return w.id;
end $$;

-- ---------------------------------------------------------------------------------------------------------------
-- Settings and the members screen. The database decides; the page only draws what these return.
create or replace function public.ws_my_permissions(p_workspace uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); r text;
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  select m.role into r from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  return jsonb_build_object('role', r, 'employee_id', me,
    'can_manage_members', r in ('owner', 'manager'), 'can_invite_admin', r = 'owner', 'can_invite_collaborator', r in ('owner', 'manager'),
    'can_set_roles', r = 'owner', 'can_transfer_ownership', r = 'owner', 'can_edit_settings', r in ('owner', 'manager'), 'can_grant_monitoring', r = 'owner',
    'can_monitor', public.is_workspace_monitor(p_workspace), 'can_leave', r <> 'owner');
end $$;

create or replace function public.ws_members(p_workspace uuid)
returns table (employee_id uuid, email text, role text, joined_at timestamptz, is_me boolean, monitoring boolean, can_set_role boolean, can_remove boolean, can_receive_ownership boolean)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); mine text;
begin
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  if mine is null or mine not in ('owner', 'manager') then raise exception 'not permitted' using errcode = '42501'; end if;
  return query
    select e.id, e.email, m.role, m.created_at, e.id = me,
           (m.role in ('owner', 'manager') and coalesce(m.monitoring_access, true)),
           (mine = 'owner' and m.role <> 'owner'),
           (m.role <> 'owner' and (e.id = me or (mine = 'owner') or (mine = 'manager' and m.role = 'employee'))),
           (mine = 'owner' and m.role <> 'owner')
    from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
    where m.workspace_id = p_workspace and e.tenant_id = w.tenant_id
    order by (m.role = 'owner') desc, (m.role = 'manager') desc, e.email;
end $$;

create or replace function public.ws_settings(p_workspace uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return (select jsonb_build_object('name', w.name, 'identifier', w.code, 'timezone', public.mon_tz(w.id), 'can_edit', public.is_workspace_manager(w.id)) from public.workspaces w where w.id = p_workspace);
end $$;

create or replace function public.ws_settings_update(p_workspace uuid, p_name text, p_timezone text) returns void
language plpgsql security definer set search_path = '' as $$
declare nm text := btrim(coalesce(p_name, ''));
begin
  if not public.is_workspace_manager(p_workspace) then raise exception 'not permitted' using errcode = '42501'; end if;
  if char_length(nm) not between 1 and 80 then raise exception 'the workspace name must be 1 to 80 characters' using errcode = '22023'; end if;
  if p_timezone is null or p_timezone !~ '^[A-Za-z][A-Za-z0-9_+/-]{0,63}$' then raise exception 'unknown timezone' using errcode = '22023'; end if;
  begin perform now() at time zone p_timezone; exception when others then raise exception 'unknown timezone' using errcode = '22023'; end;
  update public.workspaces set name = nm where id = p_workspace;
  insert into public.workspace_settings (workspace_id, timezone) values (p_workspace, p_timezone) on conflict (workspace_id) do update set timezone = excluded.timezone;
end $$;

revoke execute on function public.is_workspace_monitor(uuid), public.ws_can_read_work(uuid, uuid), public.ws_transfer_ownership(uuid, uuid, text), public.ws_set_monitoring(uuid, uuid, boolean),
  public.ws_create(text, text), public.ws_invite_ok(public.workspace_invitations), public.ws_invite(uuid, text, text), public.ws_invitations(uuid), public.ws_invite_revoke(uuid),
  public.ws_invite_resend(uuid), public.ws_invite_lookup(text), public.ws_invite_accept(text), public.ws_my_permissions(uuid), public.ws_members(uuid), public.ws_settings(uuid),
  public.ws_settings_update(uuid, text, text), public.hub_set_role(uuid, uuid, text), public.mon_can_read(uuid, uuid), public.profile_history(uuid, uuid, int, timestamptz) from public, anon, authenticated;
grant execute on function public.ws_transfer_ownership(uuid, uuid, text), public.ws_set_monitoring(uuid, uuid, boolean), public.ws_create(text, text), public.ws_invite(uuid, text, text),
  public.ws_invitations(uuid), public.ws_invite_revoke(uuid), public.ws_invite_resend(uuid), public.ws_invite_lookup(text), public.ws_invite_accept(text), public.ws_my_permissions(uuid),
  public.ws_members(uuid), public.ws_settings(uuid), public.ws_settings_update(uuid, text, text), public.hub_set_role(uuid, uuid, text), public.profile_history(uuid, uuid, int, timestamptz) to authenticated;
