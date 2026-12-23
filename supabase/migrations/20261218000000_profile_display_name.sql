-- Profile: a name the person chose. APPLIED to the hosted project on 2026-12-23.
-- No avatar link: the portal's pinned CSP allows images from 'self' and data: only (a test asserts a foreign image is blocked), so a link could never be shown, and loosening it
-- would let every viewer's browser contact a third-party host. The portal draws an initials tile from the name instead.
-- Visibility: the name is read through profile_names(workspace) only, which returns exactly the people hub_people(workspace) already lets the caller see.
-- The employees table itself stays self-read (RLS), so a new column there is not readable by anyone else.
-- A person can have one employees row per tenant: profile_update writes all rows of the caller's own auth user, so the name is the same everywhere.

alter table public.employees add column if not exists display_name text;
alter table public.employees drop constraint if exists employees_display_name_chk;
alter table public.employees
  add constraint employees_display_name_chk check (display_name is null or (char_length(display_name) between 1 and 80 and display_name = btrim(display_name) and display_name !~ '[[:cntrl:]]'));

create or replace function public.profile_get() returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare r record;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  select e.email, e.display_name into r from public.employees e where e.auth_user_id = auth.uid() order by e.created_at, e.id limit 1;
  if not found then return jsonb_build_object('email', null, 'display_name', null); end if;
  return jsonb_build_object('email', r.email, 'display_name', r.display_name);
end $$;

-- A blank name clears it.
create or replace function public.profile_update(p_display_name text) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare n text := nullif(btrim(coalesce(p_display_name, '')), '');
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if n is not null and (char_length(n) > 80 or n ~ '[[:cntrl:]]') then raise exception 'the name must be 1 to 80 characters without control characters' using errcode = '22023'; end if;
  update public.employees set display_name = n where auth_user_id = auth.uid();
  if not found then raise exception 'no profile for this account' using errcode = '42501'; end if;
  return public.profile_get();
end $$;

-- Names of the people the caller may already see in this workspace (the same rule as hub_people).
create or replace function public.profile_names(p_workspace uuid)
returns table (employee_id uuid, display_name text)
language plpgsql stable security definer set search_path = '' as $$
begin
  if not public.is_workspace_member(p_workspace) then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  return query select p.employee_id, e.display_name from public.hub_people(p_workspace) p join public.employees e on e.id = p.employee_id;
end $$;

revoke execute on function public.profile_get(), public.profile_update(text), public.profile_names(uuid) from public, anon, authenticated;
grant execute on function public.profile_get(), public.profile_update(text), public.profile_names(uuid) to authenticated;
