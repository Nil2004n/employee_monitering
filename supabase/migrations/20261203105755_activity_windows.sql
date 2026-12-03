-- Work-activity windows (Phase 2B-1: F1 application usage, F3 idle time, F4 input recency): per-minute aggregates.
-- APPLIED to project peicgddznzeumuftieok on 2026-12-03 as version 20261203105755 (file renamed from 20261203000000; content unchanged).
--
-- No input content exists in this table by design: durations, normalized application ids and source states only.
-- OPTION B HARDENING (still unapplied): the JSON columns are validated for structure, not just size: container type,
-- key syntax (an identifier or domain shape, or OTHER), value type (an object of exactly three non-negative integer
-- durations, each within the window), and cardinality. This rejects URLs, paths, ports and free text with spaces. It does
-- NOT prove that a key is an approved application or domain: identifier-shaped text passes. Source labels, versions and
-- the policy source are enumerated or pattern-checked. See ACTIVITY_CONTRACT.md and RATING_CONTRACT.md for the limits.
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
    check (
      jsonb_typeof(app_ms) = 'object'
      and octet_length(app_ms::text) <= 6000
      and jsonb_array_length(jsonb_path_query_array(app_ms, '$.keyvalue()')) <= 21
      and not jsonb_path_exists(app_ms, '$.keyvalue() ? (!(@.key like_regex "^(OTHER|[a-z0-9][a-z0-9._-]{0,63})$"))')
      and not jsonb_path_exists(app_ms, '$.* ? (@.type() != "object")')
      and not jsonb_path_exists(app_ms, '$.* ? (!(exists(@.below_threshold_ms) && exists(@.idle_ms) && exists(@.unclassified_ms)))')
      and not jsonb_path_exists(app_ms, '$.*.keyvalue() ? (@.key != "below_threshold_ms" && @.key != "idle_ms" && @.key != "unclassified_ms")')
      and not jsonb_path_exists(app_ms, '$.*.* ? (@.type() != "number" || @ < 0 || @ % 1 != 0 || @ > $max)',
                                jsonb_build_object('max', ((extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000)))
    ),
  domains_enabled boolean not null default false,              -- browser domain monitoring was on for this window
  browser_domain_unavailable_ms bigint not null default 0 check (browser_domain_unavailable_ms >= 0), -- browser in the foreground, no fresh usable domain
  domain_ms jsonb not null default '{}'::jsonb                -- {"<registrable domain>": {below_threshold_ms, idle_ms, unclassified_ms}}; refines browser app time, adds none
    check (
      jsonb_typeof(domain_ms) = 'object'
      and octet_length(domain_ms::text) <= 6000
      and jsonb_array_length(jsonb_path_query_array(domain_ms, '$.keyvalue()')) <= 21
      and not jsonb_path_exists(domain_ms, '$.keyvalue() ? (!(@.key like_regex "^(OTHER|[a-z0-9][a-z0-9-]{0,62}([.][a-z0-9][a-z0-9-]{0,62}){1,10})$"))')
      and not jsonb_path_exists(domain_ms, '$.* ? (@.type() != "object")')
      and not jsonb_path_exists(domain_ms, '$.* ? (!(exists(@.below_threshold_ms) && exists(@.idle_ms) && exists(@.unclassified_ms)))')
      and not jsonb_path_exists(domain_ms, '$.*.keyvalue() ? (@.key != "below_threshold_ms" && @.key != "idle_ms" && @.key != "unclassified_ms")')
      and not jsonb_path_exists(domain_ms, '$.*.* ? (@.type() != "number" || @ < 0 || @ % 1 != 0 || @ > $max)',
                                jsonb_build_object('max', ((extract(epoch from (window_end - window_start)) * 1000)::bigint + 1000)))
    ),
  browser_apps jsonb not null default '[]'::jsonb              -- application ids that were browsers in this window (for the domain-over-app rule)
    check (
      jsonb_typeof(browser_apps) = 'array'
      and octet_length(browser_apps::text) <= 2000
      and jsonb_array_length(jsonb_path_query_array(browser_apps, '$[*]')) <= 8
      and not jsonb_path_exists(browser_apps, '$[*] ? (@.type() != "string" || !(@ like_regex "^(OTHER|[a-z0-9][a-z0-9._-]{0,63})$"))')
    ),
  source text not null check (source in ('xprintidle', 'configured idle command', 'GNOME IdleMonitor', 'none', 'off')),
  source_state text not null check (source_state in ('ok', 'unsupported', 'denied', 'failed', 'mixed', 'none', 'off')),
  app_source text not null check (app_source in ('xprop (_NET_ACTIVE_WINDOW, WM_CLASS)', 'none', 'off')),
  app_source_state text not null check (app_source_state in ('ok', 'unsupported', 'denied', 'failed', 'mixed', 'none', 'off')),
  idle_threshold_ms bigint not null check (idle_threshold_ms between 1000 and 86400000),
  sample_ms bigint not null check (sample_ms between 100 and 600000),
  activity_version text not null check (activity_version = 'activity/3'),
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

-- ---------------------------------------------------------------------------------------------------------------
-- Activity-based rating (Phase 2B-1 F5): ONE derived row per session, computed on the device from the windows above
-- and a category policy that never leaves the device. Rows are device-reported and owner-editable (NOT tamper-proof).
-- This is not output, performance or a recommendation. The inputs and both coverages are stored beside the rating,
-- and the rating is null ("insufficient data") unless the documented thresholds were met.
create table if not exists activity_ratings (
  id uuid primary key,                                      -- stable: hash of session and formula version
  session_id uuid not null references work_sessions(id),
  tenant_id uuid not null references tenants(id),
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  device_id uuid not null references devices(id),
  label text not null default 'activity-based rating' check (label = 'activity-based rating'),
  formula_version text not null check (formula_version = 'activity-rating/1'),
  policy_version text not null check (policy_version ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,59}$'),  -- bounded format; it does NOT prove who issued the policy
  policy_source text not null check (policy_source in ('synthetic-local')),  -- supported values only; manager-issued sources need a later migration; does NOT prove provenance
  role text not null check (role ~ '^[a-z0-9._-]{1,40}$'),
  status text not null check (status in ('rated', 'insufficient')),
  rating numeric(6, 3) check (rating between 0 and 100),
  reason text check (char_length(reason) <= 400),
  productive_ms bigint not null check (productive_ms >= 0),
  neutral_ms bigint not null check (neutral_ms >= 0),
  unproductive_ms bigint not null check (unproductive_ms >= 0),
  uncategorized_ms bigint not null check (uncategorized_ms >= 0),   -- observed active time with no policy rule: not in the denominator
  idle_ms bigint not null check (idle_ms >= 0),                     -- observed idle time: not in the denominator
  uncovered_ms bigint not null check (uncovered_ms >= 0),           -- eligible running time not observed with both signals
  eligible_running_ms bigint not null check (eligible_running_ms >= 0), -- clock-in to clock-out minus breaks
  observed_ms bigint not null check (observed_ms >= 0),
  observation_coverage numeric(7, 4) check (observation_coverage between 0 and 1),
  policy_coverage numeric(7, 4) check (policy_coverage between 0 and 1),
  min_observation_coverage numeric(5, 4) not null check (min_observation_coverage = 0.8),  -- the agreed floor: a client cannot submit its own
  min_policy_coverage numeric(5, 4) not null check (min_policy_coverage = 0.8),
  computed_at timestamptz not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (session_id, formula_version),                             -- one rating per session per formula version
  check ((status = 'rated') = (rating is not null)),                -- a number only when rated: never a score without data
  check ((status = 'rated' and reason is null)
         or (status = 'insufficient' and reason ~ '^(no categorized, observed active time|less than 80% of eligible running time was observed with both signals|less than 80% of observed active time is categorized by the policy)(; (no categorized, observed active time|less than 80% of eligible running time was observed with both signals|less than 80% of observed active time is categorized by the policy))*$')),
  check (uncovered_ms = greatest(0, eligible_running_ms - observed_ms)),
  -- Coverage values are rounded DISPLAY values (4 decimals); they must agree with the integer inputs to rounding.
  check (case when eligible_running_ms > 0
              then observation_coverage is not null
                   and abs(observation_coverage - least(1::numeric, observed_ms::numeric / eligible_running_ms)) <= 0.00005
              else observation_coverage is null end),
  check (case when productive_ms + neutral_ms + unproductive_ms + uncategorized_ms > 0
              then policy_coverage is not null
                   and abs(policy_coverage - (productive_ms + neutral_ms + unproductive_ms)::numeric
                                              / (productive_ms + neutral_ms + unproductive_ms + uncategorized_ms)) <= 0.00005
              else policy_coverage is null end),
  -- THE THRESHOLD DECISION, on exact integer milliseconds (never on the rounded coverage columns):
  -- rated  <=>  denominator > 0  and  observed >= 80% of eligible running time  and  categorized >= 80% of active time.
  check ((status = 'rated') = (productive_ms + neutral_ms + unproductive_ms > 0
         and eligible_running_ms > 0 and observed_ms * 5 >= eligible_running_ms * 4
         and (productive_ms + neutral_ms + unproductive_ms) * 5
             >= (productive_ms + neutral_ms + unproductive_ms + uncategorized_ms) * 4)),
  check (case when status = 'rated'
              then abs(rating - 100.0 * productive_ms / nullif(productive_ms + neutral_ms + unproductive_ms, 0)) <= 0.0005
              else true end)
);
create index if not exists activity_ratings_session on activity_ratings (session_id);
create index if not exists activity_ratings_employee on activity_ratings (employee_id);
create index if not exists activity_ratings_workspace on activity_ratings (workspace_id);
create index if not exists activity_ratings_tenant on activity_ratings (tenant_id);
create index if not exists activity_ratings_device on activity_ratings (device_id);

alter table activity_ratings enable row level security;
revoke all on table activity_ratings from anon, authenticated;
grant select, insert, update on activity_ratings to authenticated;

create policy activity_ratings_own_read on activity_ratings for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = activity_ratings.employee_id and e.auth_user_id = (select auth.uid())));
create policy activity_ratings_own_insert on activity_ratings for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = activity_ratings.employee_id and e.auth_user_id = (select auth.uid())));
create policy activity_ratings_own_update on activity_ratings for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = activity_ratings.employee_id and e.auth_user_id = (select auth.uid())))
  with check (exists (select 1 from employees e
                      where e.id = activity_ratings.employee_id and e.auth_user_id = (select auth.uid())));
create policy activity_ratings_session_insert on activity_ratings as restrictive for insert to authenticated
  with check (exists (select 1 from work_sessions s
                      where s.id = activity_ratings.session_id
                        and s.employee_id = activity_ratings.employee_id
                        and s.workspace_id = activity_ratings.workspace_id
                        and s.tenant_id = activity_ratings.tenant_id
                        and s.device_id = activity_ratings.device_id));
create policy activity_ratings_session_update on activity_ratings as restrictive for update to authenticated
  using (true)
  with check (exists (select 1 from work_sessions s
                      where s.id = activity_ratings.session_id
                        and s.employee_id = activity_ratings.employee_id
                        and s.workspace_id = activity_ratings.workspace_id
                        and s.tenant_id = activity_ratings.tenant_id
                        and s.device_id = activity_ratings.device_id));
