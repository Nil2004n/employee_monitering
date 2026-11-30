-- Phase 1 Milestone B: RLS + grants for the authenticated-REST upload path.
-- NOT YET APPLIED. Apply AFTER 0001, in order, via an authorized migration run.
-- Model: every row is owned via employees.auth_user_id = auth.uid().
-- Clients use idempotent upserts on stable client-generated IDs (on_conflict=id),
-- so retries never duplicate sessions or events. Completed local sessions are
-- immutable, so a pending snapshot can never overwrite newer server content.

-- RLS on.
alter table tenants enable row level security;
alter table workspaces enable row level security;
alter table employees enable row level security;
alter table workspace_members enable row level security;
alter table devices enable row level security;
alter table work_sessions enable row level security;
alter table session_events enable row level security;

-- Least-privilege grants to the authenticated role (no DELETE anywhere).
grant select on tenants, workspaces to authenticated;
grant select on employees, workspace_members to authenticated;
grant select, insert on devices to authenticated;
grant select, insert, update on work_sessions, session_events to authenticated;

-- Helper: employee rows owned by the caller.
-- (Policies below inline the check so EXPLAIN/readers stay obvious.)

-- Tenants/workspaces: visible to members of the tenant.
create policy tenants_member_read on tenants for select to authenticated
  using (exists (select 1 from employees e
                 where e.tenant_id = tenants.id and e.auth_user_id = auth.uid()));
create policy workspaces_member_read on workspaces for select to authenticated
  using (exists (select 1 from employees e
                 join workspace_members m on m.employee_id = e.id
                 where m.workspace_id = workspaces.id and e.auth_user_id = auth.uid()));

-- Employees: callers read their own row (needed to resolve bindings).
create policy employees_self_read on employees for select to authenticated
  using (auth_user_id = auth.uid());

-- Memberships: callers read rows for their own employee id.
create policy members_self_read on workspace_members for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = workspace_members.employee_id
                   and e.auth_user_id = auth.uid()));

-- Devices: callers read/insert rows for their own employee id (enrollment).
create policy devices_self_read on devices for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = devices.employee_id and e.auth_user_id = auth.uid()));
create policy devices_self_insert on devices for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = devices.employee_id and e.auth_user_id = auth.uid()));

-- Sessions: full lifecycle only on rows owned by the caller.
create policy sessions_self_read on work_sessions for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = work_sessions.employee_id and e.auth_user_id = auth.uid()));
create policy sessions_self_insert on work_sessions for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = work_sessions.employee_id and e.auth_user_id = auth.uid()));
create policy sessions_self_update on work_sessions for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = work_sessions.employee_id and e.auth_user_id = auth.uid()))
  with check (exists (select 1 from employees e
                      where e.id = work_sessions.employee_id and e.auth_user_id = auth.uid()));

-- Events: allowed only under sessions the caller owns.
create policy events_parent_read on session_events for select to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = session_events.session_id and e.auth_user_id = auth.uid()));
create policy events_parent_insert on session_events for insert to authenticated
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = session_events.session_id and e.auth_user_id = auth.uid()));
create policy events_parent_update on session_events for update to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = session_events.session_id and e.auth_user_id = auth.uid()))
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = session_events.session_id and e.auth_user_id = auth.uid()));
