-- Phase 1 Milestone C: telemetry/screenshot RLS + screenshot bindings + private bucket.
-- NOT YET APPLIED. Apply AFTER 0001 and 0002, in order, via an authorized run.
-- telemetry_samples rows hang off work_sessions (bindings via session join).
-- screenshots carry denormalized bindings for direct ownership checks.
-- Object paths are <auth.uid()>/<sessionId>/<shotId>.jpg; the folder alone is
-- NOT the authorization — table RLS on session ownership applies in parallel.

-- Bindings missing from 0001's screenshots table.
alter table screenshots add column if not exists tenant_id uuid;
alter table screenshots add column if not exists workspace_id uuid;
alter table screenshots add column if not exists employee_id uuid;
alter table screenshots add column if not exists device_id uuid;
alter table screenshots add column if not exists display_id text;
alter table screenshots add column if not exists mime_type text default 'image/jpeg';
alter table screenshots add column if not exists sha256 text;

-- RLS on.
alter table telemetry_samples enable row level security;
alter table screenshots enable row level security;

-- Least-privilege grants (no DELETE anywhere).
grant select, insert, update on telemetry_samples, screenshots to authenticated;

-- Telemetry: allowed only under sessions the caller owns.
create policy telemetry_parent_read on telemetry_samples for select to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = telemetry_samples.session_id and e.auth_user_id = auth.uid()));
create policy telemetry_parent_insert on telemetry_samples for insert to authenticated
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = telemetry_samples.session_id and e.auth_user_id = auth.uid()));
create policy telemetry_parent_update on telemetry_samples for update to authenticated
  using (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                 where s.id = telemetry_samples.session_id and e.auth_user_id = auth.uid()))
  with check (exists (select 1 from work_sessions s join employees e on e.id = s.employee_id
                      where s.id = telemetry_samples.session_id and e.auth_user_id = auth.uid()));

-- Screenshots: direct ownership via employee_id.
create policy shots_self_read on screenshots for select to authenticated
  using (exists (select 1 from employees e
                 where e.id = screenshots.employee_id and e.auth_user_id = auth.uid()));
create policy shots_self_insert on screenshots for insert to authenticated
  with check (exists (select 1 from employees e
                      where e.id = screenshots.employee_id and e.auth_user_id = auth.uid()));
create policy shots_self_update on screenshots for update to authenticated
  using (exists (select 1 from employees e
                 where e.id = screenshots.employee_id and e.auth_user_id = auth.uid()))
  with check (exists (select 1 from employees e
                      where e.id = screenshots.employee_id and e.auth_user_id = auth.uid()));

-- Private bucket (admin step if SQL is unavailable: create 'evidence', private,
-- in Storage settings instead of this insert).
insert into storage.buckets (id, name, public)
values ('evidence', 'evidence', false)
on conflict (id) do nothing;

-- Storage policies: callers touch only their own uid/ folder. Requires the
-- storage schema's foldername() helper (present on hosted Supabase).
create policy "evidence owner read" on storage.objects for select to authenticated
  using (bucket_id = 'evidence'
         and auth.uid()::text = (storage.foldername(name))[1]);
create policy "evidence owner insert" on storage.objects for insert to authenticated
  with check (bucket_id = 'evidence'
              and auth.uid()::text = (storage.foldername(name))[1]);
create policy "evidence owner update" on storage.objects for update to authenticated
  using (bucket_id = 'evidence'
         and auth.uid()::text = (storage.foldername(name))[1])
  with check (bucket_id = 'evidence'
              and auth.uid()::text = (storage.foldername(name))[1]);
