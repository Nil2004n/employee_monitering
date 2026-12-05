-- Joining with the class code now works for a NEW account (signed up, email on record, no employee record yet), as Classroom does.
-- Before: hub_join only accepted an account that already had an employee record in the workspace's organisation, so a freshly signed-up person could never use a code.
-- Now, with a valid, enabled code:
--   * an account with NO employee record gets one in the workspace's organisation (email from its Auth account) and joins as a COLLABORATOR, nothing more;
--   * an account whose single employee record is in the workspace's organisation joins as before;
--   * an account that belongs to ANOTHER organisation is refused with a clear message (one account = one organisation);
--   * an account with several employee records is refused (55000).
-- A wrong, disabled or rotated code gets the same refusal as before (no oracle). The code is the credential: the Owner or an Admin turns it off or resets it at any time.
-- It never grants Admin or Owner, and never any monitoring access. Joining twice changes nothing.
create or replace function public.hub_join(p_code text) returns uuid language plpgsql security definer set search_path = '' as $$
declare w uuid; ten uuid; emp uuid; n int; mail text;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  perform pg_advisory_xact_lock(hashtext(auth.uid()::text));
  select c.workspace_id, ws.tenant_id into w, ten
  from public.workspace_join_codes c join public.workspaces ws on ws.id = c.workspace_id
  where c.code = lower(btrim(coalesce(p_code, ''))) and c.enabled;
  if w is null then raise exception 'invalid or disabled class code' using errcode = '42501'; end if;
  select count(*) into n from public.employees e where e.auth_user_id = auth.uid();
  if n > 1 then raise exception 'this account has more than one employee record; contact the administrator' using errcode = '55000'; end if;
  if n = 1 then
    select e.id into emp from public.employees e where e.auth_user_id = auth.uid() and e.tenant_id = ten;
    if emp is null then raise exception 'this account already belongs to another organisation and cannot join with this code' using errcode = '42501'; end if;
  else
    select u.email into mail from auth.users u where u.id = auth.uid() and u.email_confirmed_at is not null;
    if mail is null then raise exception 'confirm your email address before joining' using errcode = '42501'; end if;
    insert into public.employees (tenant_id, auth_user_id, email) values (ten, auth.uid(), mail) returning id into emp;
  end if;
  insert into public.workspace_members (workspace_id, employee_id, role, monitoring_access) values (w, emp, 'employee', false) on conflict (workspace_id, employee_id) do nothing;
  return w;
end $$;
revoke execute on function public.hub_join(text) from public, anon, authenticated;
grant execute on function public.hub_join(text) to authenticated;
