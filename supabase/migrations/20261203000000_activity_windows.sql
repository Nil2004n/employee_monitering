-- Work-activity windows (Phase 2B-1: F1 application usage, F3 idle time, F4 input recency): per-minute aggregates.
-- PREPARED LOCALLY, NOT APPLIED. Applying needs explicit approval. Rename to the applied version when applied.
--
-- No input content exists in this table by design: durations, normalized application ids and source states only.
-- No window titles, paths, command lines or URLs. The application ids are bounded in count and size.
-- Rows are written by the employee's own device with the employee's own sign-in and are NOT tamper-proof;
-- the owner can edit their own rows. Same ownership model as analysis_windows: a row's session, employee,
-- workspace, tenant and device must equal the session's own. No manager access (needs the Phase 3 role model).

create table if not exists activity_windows (
  id uuid primary key,                                      -- stable, derived on the device
  session_id uuid not null references work_sessions(id),
  tenant_id uuid not null references tenants(id),
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  device_id uuid not null references devices(id),
  window_start timestamptz not null,
  window_end timestamptz not null,
  partial boolean not null default false,
  end_reason text check (char_length(end_reason) <= 120),
  idle_enabled boolean not null,                              -- idle monitoring was on for this window
  apps_enabled boolean not null,                              -- application monitoring was on for this window
  below_threshold_ms bigint not null check (below_threshold_ms >= 0),          -- observed; idle counter below the threshold = some input within the last threshold (NOT an amount of input)
  idle_ms bigint not null check (idle_ms >= 0),              -- observed, idle counter at or above the threshold
  unknown_ms bigint not null check (unknown_ms >= 0),        -- idle source unsupported, denied or failed: never idle
  unobserved_ms bigint not null check (unobserved_ms >= 0),  -- no reading at all (agent off, gap, suspend)
  app_unknown_ms bigint not null check (app_unknown_ms >= 0),-- foreground application could not be read
  fully_observed_ms bigint not null check (fully_observed_ms >= 0),      -- every enabled signal was read successfully
  app_ms jsonb not null default '{}'::jsonb                   -- {"<normalized app id>": {below_threshold_ms, idle_ms, unclassified_ms}}
    check (jsonb_typeof(app_ms) = 'object' and octet_length(app_ms::text) <= 6000),
  domains_enabled boolean not null default false,              -- browser domain monitoring was on for this window
  browser_domain_unavailable_ms bigint not null default 0 check (browser_domain_unavailable_ms >= 0), -- browser in the foreground, no fresh usable domain
  domain_ms jsonb not null default '{}'::jsonb                -- {"<registrable domain>": {below_threshold_ms, idle_ms, unclassified_ms}}; refines browser app time, adds none
    check (jsonb_typeof(domain_ms) = 'object' and octet_length(domain_ms::text) <= 6000),
  source text not null check (char_length(source) <= 60),
  source_state text not null check (source_state in ('ok', 'unsupported', 'denied', 'failed', 'mixed', 'none', 'off')),
  app_source text not null check (char_length(app_source) <= 60),
  app_source_state text not null check (app_source_state in ('ok', 'unsupported', 'denied', 'failed', 'mixed', 'none', 'off')),
  idle_threshold_ms bigint not null check (idle_threshold_ms between 1000 and 86400000),
  sample_ms bigint not null check (sample_ms between 100 and 600000),
  activity_version text not null check (char_length(activity_version) between 1 and 40),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (window_end >= window_start),
  check (below_threshold_ms + idle_ms + unknown_ms <= (extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000),
  check (app_unknown_ms <= (extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000),
  check (browser_domain_unavailable_ms <= (extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000),
  check (fully_observed_ms <= (extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000)
);

create index if not exists activity_windows_session_start on activity_windows (session_id, window_start);
create index if not exists activity_windows_employee on activity_windows (employee_id);
create index if not exists activity_windows_workspace on activity_windows (workspace_id);
create index if not exists activity_windows_tenant on activity_windows (tenant_id);
create index if not exists activity_windows_device on activity_windows (device_id);

alter table activity_windows enable row level security;

-- Least privilege, stated explicitly: no anonymous access, no DELETE, no TRUNCATE.
revoke all on table activity_windows from anon, authenticated;
grant select, insert, update on activity_windows to authenticated;

create policy activity_windows_own_read on activity_windows for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = activity_windows.employee_id and e.auth_user_id = (select auth.uid())));
create policy activity_windows_own_insert on activity_windows for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = activity_windows.employee_id and e.auth_user_id = (select auth.uid())));
create policy activity_windows_own_update on activity_windows for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = activity_windows.employee_id and e.auth_user_id = (select auth.uid())))
  with check (exists (select 1 from employees e
                      where e.id = activity_windows.employee_id and e.auth_user_id = (select auth.uid())));

-- Restrictive (ANDed with the above): the binding must equal the session's own.
create policy activity_windows_session_insert on activity_windows as restrictive for insert to authenticated
  with check (exists (select 1 from work_sessions s
                      where s.id = activity_windows.session_id
                        and s.employee_id = activity_windows.employee_id
                        and s.workspace_id = activity_windows.workspace_id
                        and s.tenant_id = activity_windows.tenant_id
                        and s.device_id = activity_windows.device_id));
create policy activity_windows_session_update on activity_windows as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from work_sessions s
                      where s.id = activity_windows.session_id
                        and s.employee_id = activity_windows.employee_id
                        and s.workspace_id = activity_windows.workspace_id
                        and s.tenant_id = activity_windows.tenant_id
                        and s.device_id = activity_windows.device_id));
