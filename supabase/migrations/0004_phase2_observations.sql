-- Phase 2: optional-collector readings, plus tighter ownership checks.
-- NOT YET APPLIED. Apply AFTER 0001-0003, in order, via an authorized run.

create table if not exists observations (
  id uuid primary key, -- client-generated stable ID
  session_id uuid not null references work_sessions(id),
  at timestamptz not null,
  kind text not null check (kind in ('processes', 'network', 'gpu', 'location')),
  status text not null check (status in ('OK', 'UNSUPPORTED', 'DENIED', 'FAILED')),
  source text,
  data jsonb not null default '{}'::jsonb, -- units are part of each key name
  detail text,
  created_at timestamptz not null default now()
);
create index if not exists observations_session_at on observations (session_id, at);

alter table observations enable row level security;
grant select, insert, update on observations to authenticated;

create policy observations_parent_read on observations for select to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = observations.session_id and e.auth_user_id = (select auth.uid())));
create policy observations_parent_insert on observations for insert to authenticated
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = observations.session_id and e.auth_user_id = (select auth.uid())));
create policy observations_parent_update on observations for update to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = observations.session_id and e.auth_user_id = (select auth.uid())))
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = observations.session_id and e.auth_user_id = (select auth.uid())));

-- 0002 only checked that the employee id was the caller's, so a caller could
-- file a session under a workspace or tenant they do not belong to.
-- RESTRICTIVE policies are ANDed with the existing ones (this only narrows).
create policy sessions_member_insert on work_sessions as restrictive for insert to authenticated
  with check (exists (select 1 from workspace_members m
                      join workspaces w on w.id = m.workspace_id
                      where m.employee_id = work_sessions.employee_id
                        and m.workspace_id = work_sessions.workspace_id
                        and w.tenant_id = work_sessions.tenant_id));
create policy sessions_member_update on work_sessions as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from workspace_members m
                      join workspaces w on w.id = m.workspace_id
                      where m.employee_id = work_sessions.employee_id
                        and m.workspace_id = work_sessions.workspace_id
                        and w.tenant_id = work_sessions.tenant_id));

-- 0003 did not require a screenshot's session to be the same employee's.
create policy shots_session_insert on screenshots as restrictive for insert to authenticated
  with check (exists (select 1 from work_sessions s
                      where s.id = screenshots.session_id
                        and s.employee_id = screenshots.employee_id
                        and s.workspace_id = screenshots.workspace_id
                        and s.tenant_id = screenshots.tenant_id));
create policy shots_session_update on screenshots as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from work_sessions s
                      where s.id = screenshots.session_id
                        and s.employee_id = screenshots.employee_id
                        and s.workspace_id = screenshots.workspace_id
                        and s.tenant_id = screenshots.tenant_id));
