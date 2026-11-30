-- APPLIED 2026-11-30 as version 20261130121006. Do not edit; add a new migration.
-- Removes TRUNCATE (which ignores row-level security) from the untrusted
-- client roles on application tables only, and from the default privileges of
-- future tables that role "postgres" creates in "public".
-- Not touched: service_role, postgres, auth/storage schemas, and the
-- Supabase-managed default privileges of role "supabase_admin".

revoke truncate on table
  public.tenants,
  public.workspaces,
  public.employees,
  public.workspace_members,
  public.devices,
  public.work_sessions,
  public.session_events,
  public.telemetry_samples,
  public.screenshots,
  public.observations
from public, anon, authenticated;

alter default privileges for role postgres in schema public
  revoke truncate on tables from public, anon, authenticated;

-- Rollback:
--   grant truncate on table <same list> to anon, authenticated;
--   alter default privileges for role postgres in schema public
--     grant truncate on tables to anon, authenticated;
