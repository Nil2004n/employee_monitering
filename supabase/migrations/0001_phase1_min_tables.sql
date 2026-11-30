-- Phase 1 minimum schema scaffold (APPLIED to the project 2026-11-30).
-- Apply in Milestone B after the test tenant is provisioned manually.
-- Conventions: UUID PKs, timestamptz, explicit units in comments.

create table if not exists tenants (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  created_at timestamptz not null default now()
);

create table if not exists workspaces (
  id uuid primary key default gen_random_uuid(),
  tenant_id uuid not null references tenants(id),
  code text not null unique, -- human code, e.g. 'TEST-WS'
  name text not null,
  created_at timestamptz not null default now()
);

create table if not exists employees (
  id uuid primary key default gen_random_uuid(),
  tenant_id uuid not null references tenants(id),
  auth_user_id uuid, -- Supabase auth.users.id
  email text,
  created_at timestamptz not null default now()
);

create table if not exists workspace_members (
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  created_at timestamptz not null default now(),
  primary key (workspace_id, employee_id)
);

create table if not exists devices (
  id uuid primary key default gen_random_uuid(),
  tenant_id uuid not null references tenants(id),
  employee_id uuid not null references employees(id),
  hostname text,
  os text,
  enrolled_at timestamptz not null default now()
);

create table if not exists work_sessions (
  id uuid primary key, -- client-generated stable ID
  tenant_id uuid not null references tenants(id),
  workspace_id uuid not null references workspaces(id),
  employee_id uuid not null references employees(id),
  device_id uuid not null references devices(id),
  clock_in_at timestamptz not null,
  clock_out_at timestamptz, -- null until clock-out; never invented
  created_at timestamptz not null default now(),
  unique (id)
);

create table if not exists session_events (
  id uuid primary key default gen_random_uuid(),
  session_id uuid not null references work_sessions(id),
  type text not null, -- CLOCK_IN, BREAK_START, RESUME, CLOCK_OUT
  reason text,
  at timestamptz not null,
  created_at timestamptz not null default now()
);

create table if not exists telemetry_samples (
  id uuid primary key default gen_random_uuid(),
  session_id uuid not null references work_sessions(id),
  at timestamptz not null,
  cpu_pct double precision, -- 0-100, null = unavailable (never fake zero)
  mem_used_bytes bigint, -- null = unavailable
  mem_total_bytes bigint,
  created_at timestamptz not null default now()
);

create table if not exists screenshots (
  id uuid primary key, -- client-generated stable ID
  session_id uuid not null references work_sessions(id),
  at timestamptz not null,
  object_path text not null, -- private bucket path, no public URL
  width_px integer not null,
  height_px integer not null,
  bytes integer not null,
  upload_state text not null default 'pending', -- pending|done|failed
  created_at timestamptz not null default now(),
  unique (id)
);

-- Storage: private bucket 'evidence' (create via dashboard or API in Milestone B).
-- insert into storage.buckets (id, name, public) values ('evidence','evidence', false);

-- RLS: enabled deny-by-default; member-scoped policies land in Milestone B
-- after live auth is verified, with tests for unauthenticated/other-employee denial.
