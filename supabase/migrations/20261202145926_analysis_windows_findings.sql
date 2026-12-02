-- On-device log analysis results: derived aggregates and findings only.
-- APPLIED 2026-12-02 as version 20261202145926 (project peicgddznzeumuftieok). Do not edit; add a new migration.
-- (The comments below were not sent to the server.)
--
-- Contains no raw log content by design. The agent uploads counts, categories,
-- approved application names, measurements, coverage, and fixed-template
-- explanations. Column limits below bound what a row can hold, but rows are
-- written by the employee's own device and are NOT tamper-proof.
--
-- Same ownership model as screenshots/observations: an employee writes only
-- rows bound to their own session (same employee, workspace, tenant, device).
-- No manager access exists yet; that needs a role model (Phase 3).

create table if not exists analysis_windows (
  id uuid primary key,                                  -- stable, derived on the device
  session_id uuid not null references work_sessions(id),
  tenant_id uuid not null references tenants(id),
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  device_id uuid not null references devices(id),
  scope text not null check (scope in ('window', 'session')),
  window_start timestamptz not null,
  window_end timestamptz not null,
  analysis_version text not null check (char_length(analysis_version) between 1 and 40),
  partial boolean not null default false,               -- ended early: break, clock-out, stop, interruption
  end_reason text check (char_length(end_reason) <= 120),
  measurements jsonb not null default '{}'::jsonb,      -- counts, durations (ms), percentages (0-100)
  coverage jsonb not null default '{}'::jsonb,          -- observed_ms, ratio (0-1), per-source state, gaps
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (window_end >= window_start),
  check (octet_length(measurements::text) <= 100000),
  check (octet_length(coverage::text) <= 20000)
);

create table if not exists analysis_findings (
  id uuid primary key,
  window_id uuid not null references analysis_windows(id),
  session_id uuid not null references work_sessions(id),
  tenant_id uuid not null references tenants(id),
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  rule_id text not null check (rule_id ~ '^LOG-[A-Z0-9-]{1,60}$'),
  kind text not null check (kind in ('observation', 'interpretation')),
  dimension text not null check (dimension in ('device_efficiency', 'work_pattern', 'monitoring_quality', 'output')),
  severity text not null check (severity in ('info', 'notice', 'warning')),
  analysis_version text not null check (char_length(analysis_version) between 1 and 40),
  identifier text check (char_length(identifier) <= 64), -- an application the employee approved, or null
  window_start timestamptz not null,
  window_end timestamptz not null,
  evidence_quality text not null check (evidence_quality in ('sufficient', 'limited', 'insufficient')),
  evidence jsonb not null default '{}'::jsonb,           -- supporting counts and measured values
  coverage jsonb not null default '{}'::jsonb,           -- input coverage behind the finding
  explanation text not null check (char_length(explanation) <= 1000),
  limitations text not null check (char_length(limitations) <= 1000),
  created_at timestamptz not null default now(),
  check (window_end >= window_start),
  check (octet_length(evidence::text) <= 20000),
  check (octet_length(coverage::text) <= 5000)
);

-- Foreign keys are indexed; reads are per session in time order.
create index if not exists analysis_windows_session_start on analysis_windows (session_id, window_start);
create index if not exists analysis_windows_employee on analysis_windows (employee_id);
create index if not exists analysis_windows_workspace on analysis_windows (workspace_id);
create index if not exists analysis_windows_tenant on analysis_windows (tenant_id);
create index if not exists analysis_windows_device on analysis_windows (device_id);
create index if not exists analysis_findings_window on analysis_findings (window_id);
create index if not exists analysis_findings_session on analysis_findings (session_id, window_start);
create index if not exists analysis_findings_employee on analysis_findings (employee_id);
create index if not exists analysis_findings_workspace on analysis_findings (workspace_id);
create index if not exists analysis_findings_tenant on analysis_findings (tenant_id);

alter table analysis_windows enable row level security;
alter table analysis_findings enable row level security;

-- Least privilege, stated explicitly: no anonymous access, no DELETE, no TRUNCATE,
-- whatever the project's default privileges are.
revoke all on table analysis_windows, analysis_findings from anon, authenticated;
grant select, insert, update on analysis_windows, analysis_findings to authenticated;

-- Permissive: the employee's own rows.
create policy analysis_windows_own_read on analysis_windows for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = analysis_windows.employee_id and e.auth_user_id = (select auth.uid())));
create policy analysis_windows_own_insert on analysis_windows for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = analysis_windows.employee_id and e.auth_user_id = (select auth.uid())));
create policy analysis_windows_own_update on analysis_windows for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = analysis_windows.employee_id and e.auth_user_id = (select auth.uid())))
  with check (exists (select 1 from employees e
                      where e.id = analysis_windows.employee_id and e.auth_user_id = (select auth.uid())));

create policy analysis_findings_own_read on analysis_findings for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = analysis_findings.employee_id and e.auth_user_id = (select auth.uid())));
create policy analysis_findings_own_insert on analysis_findings for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = analysis_findings.employee_id and e.auth_user_id = (select auth.uid())));
create policy analysis_findings_own_update on analysis_findings for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = analysis_findings.employee_id and e.auth_user_id = (select auth.uid())))
  with check (exists (select 1 from employees e
                      where e.id = analysis_findings.employee_id and e.auth_user_id = (select auth.uid())));

-- Restrictive (ANDed with the above): the binding must equal the session's own.
-- This blocks forged tenant/workspace/employee/device and rows under someone else's session.
create policy analysis_windows_session_insert on analysis_windows as restrictive for insert to authenticated
  with check (exists (select 1 from work_sessions s
                      where s.id = analysis_windows.session_id
                        and s.employee_id = analysis_windows.employee_id
                        and s.workspace_id = analysis_windows.workspace_id
                        and s.tenant_id = analysis_windows.tenant_id
                        and s.device_id = analysis_windows.device_id));
create policy analysis_windows_session_update on analysis_windows as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from work_sessions s
                      where s.id = analysis_windows.session_id
                        and s.employee_id = analysis_windows.employee_id
                        and s.workspace_id = analysis_windows.workspace_id
                        and s.tenant_id = analysis_windows.tenant_id
                        and s.device_id = analysis_windows.device_id));

-- A finding must belong to a window of the same session and employee.
create policy analysis_findings_window_insert on analysis_findings as restrictive for insert to authenticated
  with check (exists (select 1 from analysis_windows w
                      where w.id = analysis_findings.window_id
                        and w.session_id = analysis_findings.session_id
                        and w.employee_id = analysis_findings.employee_id
                        and w.workspace_id = analysis_findings.workspace_id
                        and w.tenant_id = analysis_findings.tenant_id));
create policy analysis_findings_window_update on analysis_findings as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from analysis_windows w
                      where w.id = analysis_findings.window_id
                        and w.session_id = analysis_findings.session_id
                        and w.employee_id = analysis_findings.employee_id
                        and w.workspace_id = analysis_findings.workspace_id
                        and w.tenant_id = analysis_findings.tenant_id));
