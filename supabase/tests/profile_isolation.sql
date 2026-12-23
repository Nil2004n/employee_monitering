-- Profile display name (migration 20261218000000_profile_display_name.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists pf;
grant usage on schema pf to anon, authenticated;
create or replace function pf.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function pf.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function pf.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function pf.denied(text, text), pf.val(text, text, text), pf.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A (manager M, employees E1 and E2); X is in the tenant but in no workspace. Tenant 2: workspace B holds E1 again (same person, second employees row) and O.
insert into tenants(id,name) values ('19000000-0000-0000-0000-000000000001','T1'),('19000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('29000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','PA','A'),('29000000-0000-0000-0000-00000000000b','19000000-0000-0000-0000-000000000002','PB','B');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e9000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000a','m@example.test'),
 ('e9000000-0000-0000-0000-000000000001','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e9000000-0000-0000-0000-000000000002','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000002','e2@example.test'),
 ('e9000000-0000-0000-0000-00000000000d','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e9000000-0000-0000-0000-0000000000b1','19000000-0000-0000-0000-000000000002','a9000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e9000000-0000-0000-0000-00000000000e','19000000-0000-0000-0000-000000000002','a9000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000a','manager'),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000001','employee'),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000002','employee'),
 ('29000000-0000-0000-0000-00000000000b','e9000000-0000-0000-0000-0000000000b1','employee'),('29000000-0000-0000-0000-00000000000b','e9000000-0000-0000-0000-00000000000e','manager');
\set WA '''29000000-0000-0000-0000-00000000000a'''
\set WB '''29000000-0000-0000-0000-00000000000b'''

\echo '== a person edits their own profile'
set role authenticated; select pf.as_user('a9000000-0000-0000-0000-000000000001');
select pf.val('PASS nothing is set at first', $q$select (profile_get()->>'display_name') is null$q$, 'true');
select pf.val('PASS the name is saved, trimmed', $q$select profile_update('  Eva One  ')->>'display_name'$q$, 'Eva One');
select pf.val('PASS the account email is returned unchanged', $q$select profile_get()->>'email'$q$, 'e1@example.test');
select pf.denied('PASS a name of 81 characters is refused', $q$select profile_update(repeat('a', 81))$q$);
select pf.denied('PASS a name with a control character is refused', $q$select profile_update(E'bad\nname')$q$);
select pf.val('PASS refused edits changed nothing', $q$select profile_get()->>'display_name'$q$, 'Eva One');
reset role;
select pf.val('PASS the same person has the same name in their second tenant row', $q$select display_name from employees where id = 'e9000000-0000-0000-0000-0000000000b1'$q$, 'Eva One');
select pf.val('PASS other people were not touched', $q$select count(*)::text from employees where display_name is not null$q$, '2');

\echo '== who can read the name'
set role authenticated; select pf.as_user('a9000000-0000-0000-0000-00000000000a');
select pf.val('PASS the manager sees the name of a member of their workspace', $q$select display_name from profile_names('29000000-0000-0000-0000-00000000000a') where employee_id = 'e9000000-0000-0000-0000-000000000001'$q$, 'Eva One');
select pf.denied('PASS the manager of A cannot ask for workspace B', $q$select * from profile_names('29000000-0000-0000-0000-00000000000b')$q$);
select pf.val('PASS the manager sees their own name as empty before setting one', $q$select coalesce(display_name, 'none') from profile_names('29000000-0000-0000-0000-00000000000a') where employee_id = 'e9000000-0000-0000-0000-00000000000a'$q$, 'none');
select pf.val('PASS the table itself still shows the manager only their own row', $q$select count(*)::text from employees$q$, '1');
select pf.as_user('a9000000-0000-0000-0000-000000000002');
select pf.val('PASS a collaborator sees only the people hub_people shows them (the manager and themselves)', $q$select count(*)::text from profile_names('29000000-0000-0000-0000-00000000000a')$q$, '2');
select pf.val('PASS ... and not the other collaborator''s name', $q$select count(*)::text from profile_names('29000000-0000-0000-0000-00000000000a') where employee_id = 'e9000000-0000-0000-0000-000000000001'$q$, '0');
select pf.as_user('a9000000-0000-0000-0000-00000000000d');
select pf.denied('PASS a tenant colleague in no workspace is refused', $q$select * from profile_names('29000000-0000-0000-0000-00000000000a')$q$);
select pf.as_user('a9000000-0000-0000-0000-00000000000e');
select pf.denied('PASS a member of another tenant is refused', $q$select * from profile_names('29000000-0000-0000-0000-00000000000a')$q$);
select pf.denied('PASS a stranger cannot edit through the table', $q$update employees set display_name = 'Hacked' where id = 'e9000000-0000-0000-0000-000000000001'$q$);
reset role;
set role anon;
select pf.denied('PASS anon cannot read a profile', $q$select profile_get()$q$);
select pf.denied('PASS anon cannot edit a profile', $q$select profile_update('x')$q$);
select pf.denied('PASS anon cannot list names', $q$select * from profile_names('29000000-0000-0000-0000-00000000000a')$q$);
reset role;

\echo '== clearing'
set role authenticated; select pf.as_user('a9000000-0000-0000-0000-000000000001');
select profile_update('  ');
select pf.val('PASS a blank name clears it', $q$select ((profile_get()->>'display_name') is null)::text$q$, 'true');
reset role;
\echo 'PROFILE TESTS PASSED'
