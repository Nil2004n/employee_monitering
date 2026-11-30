-- LOCAL TEST ONLY. Minimal stand-ins for what Supabase manages (roles, auth
-- and storage schemas), plus the default privileges observed on the project on
-- 2026-11-30. Never run this against a Supabase project.
create role anon nologin;
create role authenticated nologin;
create role service_role nologin;
create schema auth; create schema storage;
create function auth.uid() returns uuid language sql stable as
  $$ select nullif(current_setting('request.jwt.sub', true), '')::uuid $$;
grant usage on schema auth, storage, public to anon, authenticated, service_role;
create table storage.buckets (id text primary key, name text, public boolean);
create table storage.objects (id serial primary key, bucket_id text, name text, size int,
                              unique (bucket_id, name));
alter table storage.objects enable row level security;
-- The hosted project lets RLS, not grants, restrict storage rows.
grant select, insert, update, delete on storage.objects to authenticated;
grant usage on sequence storage.objects_id_seq to authenticated;
create function storage.foldername(name text) returns text[] language sql immutable as
  $$ select (string_to_array(name, '/'))[1:array_length(string_to_array(name, '/'), 1) - 1] $$;
-- Observed: new public tables owned by postgres give clients TRUNCATE,
-- REFERENCES, TRIGGER and MAINTAIN by default.
alter default privileges for role postgres in schema public
  grant truncate, references, trigger, maintain on tables to anon, authenticated, service_role;
