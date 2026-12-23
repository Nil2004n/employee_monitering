-- Workspace administration: sign-up onboarding, workspace creation, invitations, Owner/Admin/Collaborator, ownership transfer, monitoring kept separate. Ordinary roles (and anon) for checked statements. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists t;
grant usage on schema t to anon, authenticated;
create or replace function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int; begin execute q; get diagnostics n = row_count; if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if; raise notice '%', label; end $$;
create or replace function t.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or unique_violation or not_null_violation or invalid_parameter_value or serialization_failure or object_not_in_prerequisite_state then raise notice '%', label; end $$;
create or replace function t.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function t.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;

create table public.base as select (select count(*) from public.tenants) t, (select count(*) from public.employees) e, (select count(*) from public.workspaces) w;
-- T1: WA (Owner O with an EXPLICIT no-monitoring flag, Admin A with the legacy NULL flag, Collaborators C1 C2, X also Owner of WB where O is a Collaborator). T2: WC (Owner Z).
-- Auth accounts without an employee record (new sign-ups): U N M R S V (confirmed), P (NOT confirmed).
insert into tenants(id,name) values ('1c000000-0000-0000-0000-000000000001','T1'),('1c000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2c000000-0000-0000-0000-00000000000a','1c000000-0000-0000-0000-000000000001','WA','A'),('2c000000-0000-0000-0000-00000000000b','1c000000-0000-0000-0000-000000000001','WB','B'),('2c000000-0000-0000-0000-00000000000c','1c000000-0000-0000-0000-000000000002','WC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('ec000000-0000-0000-0000-00000000000a','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000a','o@wa.test'),('ec000000-0000-0000-0000-00000000000b','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000b','a@wa.test'),
 ('ec000000-0000-0000-0000-000000000001','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000001','c1@wa.test'),('ec000000-0000-0000-0000-000000000002','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000002','c2@wa.test'),
 ('ec000000-0000-0000-0000-00000000000d','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000d','x@wa.test'),('ec000000-0000-0000-0000-00000000000e','1c000000-0000-0000-0000-000000000002','ac000000-0000-0000-0000-00000000000e','z@wa.test');
insert into auth.users(id,email,email_confirmed_at) values
 ('ac000000-0000-0000-0000-00000000000a','o@wa.test',now()),('ac000000-0000-0000-0000-00000000000b','a@wa.test',now()),('ac000000-0000-0000-0000-000000000001','c1@wa.test',now()),('ac000000-0000-0000-0000-000000000002','c2@wa.test',now()),
 ('ac000000-0000-0000-0000-00000000000d','x@wa.test',now()),('ac000000-0000-0000-0000-00000000000e','z@wa.test',now()),
 ('ac000000-0000-0000-0000-00000000000f','u@wa.test',now()),('ac000000-0000-0000-0000-000000000011','n@wa.test',now()),('ac000000-0000-0000-0000-000000000012','m@wa.test',now()),
 ('ac000000-0000-0000-0000-000000000013','r@wa.test',now()),('ac000000-0000-0000-0000-000000000014','s@wa.test',now()),('ac000000-0000-0000-0000-000000000015','v@wa.test',now()),
 ('ac000000-0000-0000-0000-000000000010','p@wa.test',null),
 ('ac000000-0000-0000-0000-000000000017','j3@wa.test',now()),('ac000000-0000-0000-0000-000000000018','j4@wa.test',now()),('ac000000-0000-0000-0000-000000000019','e2x@wa.test',now());
insert into employees(id,tenant_id,auth_user_id,email) values ('ec000000-0000-0000-0000-000000000019','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000019','e2x@wa.test'),('ec000000-0000-0000-0000-00000000001a','1c000000-0000-0000-0000-000000000002','ac000000-0000-0000-0000-000000000019','e2x@wa.test');
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-00000000000a','owner',false),('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-00000000000b','manager',null),
 ('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000001','employee',null),('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000002','employee',null),('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-00000000000d','employee',null),
 ('2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-00000000000d','owner',false),('2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-00000000000a','employee',null),('2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-000000000001','employee',null),
 ('2c000000-0000-0000-0000-00000000000c','ec000000-0000-0000-0000-00000000000e','owner',null);
insert into devices(id,tenant_id,employee_id,hostname,os) values ('dc000000-0000-0000-0000-000000000001','1c000000-0000-0000-0000-000000000001','ec000000-0000-0000-0000-000000000001','synthetic-host','Linux'),('dc000000-0000-0000-0000-00000000000d','1c000000-0000-0000-0000-000000000001','ec000000-0000-0000-0000-00000000000d','synthetic-host-x','Linux');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('6a000000-0000-0000-0000-000000000001','1c000000-0000-0000-0000-000000000001','2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000001','dc000000-0000-0000-0000-000000000001','2026-03-24 08:00+00','2026-03-24 16:00+00'),
 ('6a000000-0000-0000-0000-00000000000d','1c000000-0000-0000-0000-000000000001','2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-00000000000d','dc000000-0000-0000-0000-00000000000d','2026-03-24 08:00+00','2026-03-24 16:00+00');
insert into session_events(id,session_id,type,at) values (gen_random_uuid(),'6a000000-0000-0000-0000-000000000001','CLOCK_IN','2026-03-24 08:00+00'),(gen_random_uuid(),'6a000000-0000-0000-0000-000000000001','CLOCK_OUT','2026-03-24 16:00+00');
insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,state) values ('7c000000-0000-0000-0000-000000000001','2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000001','ec000000-0000-0000-0000-00000000000a','A task','x','assigned');
insert into task_assignees(task_id,employee_id) values ('7c000000-0000-0000-0000-000000000001','ec000000-0000-0000-0000-000000000001');   -- a task inserted directly needs its assignee row (task_create makes it)
create table public.tk(name text primary key, tok text, iid uuid); grant all on public.tk to authenticated;
\set WA '''2c000000-0000-0000-0000-00000000000a'''
\set WB '''2c000000-0000-0000-0000-00000000000b'''
\set WC '''2c000000-0000-0000-0000-00000000000c'''
\set O '''ec000000-0000-0000-0000-00000000000a'''
\set A '''ec000000-0000-0000-0000-00000000000b'''
\set C1 '''ec000000-0000-0000-0000-000000000001'''
\set C2 '''ec000000-0000-0000-0000-000000000002'''
\set X '''ec000000-0000-0000-0000-00000000000d'''
\set Z '''ec000000-0000-0000-0000-00000000000e'''
\set SESS '''6a000000-0000-0000-0000-000000000001'''
\set SESSX '''6a000000-0000-0000-0000-00000000000d'''
\echo '== privileges: no table access; anonymous may run nothing here'
select t.val('PASS the invitation table has no client privilege', $q$select count(*)::text from information_schema.role_table_grants where table_name='workspace_invitations' and grantee in ('anon','authenticated')$q$, '0');
select t.val('PASS anonymous may execute none of the new functions', $q$select count(*)::text from pg_proc p where p.pronamespace='public'::regnamespace and (p.proname like 'ws\_%' or p.proname in ('hub_set_role','is_workspace_monitor')) and has_function_privilege('anon', p.oid, 'EXECUTE')$q$, '0');
select t.val('PASS the first-owner rule: the existing one-owner index is still there and the monitoring flag is nullable', $q$select (select count(*) from pg_indexes where indexname='workspace_members_one_owner')::text||'/'||(select is_nullable from information_schema.columns where table_name='workspace_members' and column_name='monitoring_access')$q$, '1/YES');
set role anon; select t.as_user('');
select t.denied('PASS anonymous cannot create a workspace', $q$select ws_create('x name','x-slug-1')$q$); select t.denied('PASS ... nor accept an invitation', $q$select ws_invite_accept('abc')$q$); select t.denied('PASS ... nor look one up', $q$select ws_invite_lookup('abc')$q$);
reset role;
\echo '== sign-up attaches nobody to anything'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.val('PASS a freshly signed-up account has no workspace', 'select count(*)::text from hub_my_workspaces()', '0');
select t.denied('PASS ... cannot read any workspace members', format('select * from hub_people(%L)', :WA)); select t.denied('PASS ... nor settings', format('select ws_settings(%L)', :WA)); select t.denied('PASS ... nor permissions', format('select ws_my_permissions(%L)', :WA));
select t.denied('PASS ... and a random invitation token is refused', $q$select ws_invite_accept('0123456789abcdef')$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.rows('PASS (setup) the Owner of A turns the class code on', format('select hub_join_set(%L,true)', :WA), 1);
create temp table cc as select code from hub_join_info(:WA); grant select on cc to authenticated;
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.denied('PASS a wrong class code still gets the plain refusal', $q$select hub_join('000000000000')$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000012');
select t.rows('PASS a NEW account (no employee record) joins A with the valid class code', $q$select hub_join((select code from cc))$q$, 1);
select t.val('PASS ... as a Collaborator, with an employee record created in A''s organisation and no monitoring access', format($q$select (select role from hub_my_workspaces() where workspace_id=%L)||'/'||(select count(*) from employees where auth_user_id='ac000000-0000-0000-0000-000000000012' and tenant_id='1c000000-0000-0000-0000-000000000001' and email='m@wa.test')$q$, :WA), 'employee/1');
select t.rows('PASS joining again changes nothing', $q$select hub_join((select code from cc))$q$, 1);
select t.denied('PASS ... it grants no Admin powers', format('select * from ws_members(%L)', :WA));
reset role;
select t.val('PASS ... exactly one membership', format($q$select count(*)::text from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L and e.auth_user_id='ac000000-0000-0000-0000-000000000012'$q$, :WA), '1');
delete from workspace_members where employee_id = (select id from employees where auth_user_id='ac000000-0000-0000-0000-000000000012'); delete from employees where auth_user_id='ac000000-0000-0000-0000-000000000012';
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000010');
select t.denied('PASS an UNCONFIRMED account cannot join with a class code', $q$select hub_join((select code from cc))$q$);
reset role;
\echo '== joining with the class code: all or nothing, no residue, no extra rights, the agent's lookups still work'
create temp table snap as select employee_id, role, monitoring_access from public.workspace_members where workspace_id = '2c000000-0000-0000-0000-00000000000a'; grant select on snap to authenticated;
create function public.t_fail_member() returns trigger language plpgsql as $$ begin raise exception 'forced failure after the employee record exists' using errcode = '55000'; end $$;
create trigger t_fail_member before insert on public.workspace_members for each row execute function public.t_fail_member();
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000017');
select t.denied('PASS a failure while creating the membership fails the whole join', $q$select hub_join((select code from cc))$q$);
reset role;
select t.val('PASS ... the employee record created a moment earlier did not survive (employee and membership succeed or fail together)', $q$select count(*)::text from employees where auth_user_id = 'ac000000-0000-0000-0000-000000000017'$q$, '0');
drop trigger t_fail_member on public.workspace_members; drop function public.t_fail_member();
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000019');
select t.denied('PASS an account with two employee records cannot join (one employee record per account)', $q$select hub_join((select code from cc))$q$);
reset role;
select t.val('PASS ... nothing was created for it', $q$select (select count(*) from employees where auth_user_id='ac000000-0000-0000-0000-000000000019')||'/'||(select count(*) from workspace_members m join employees e on e.id=m.employee_id where e.auth_user_id='ac000000-0000-0000-0000-000000000019')$q$, '2/0');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.rows('PASS (setup) the Owner switches the class code off', format('select hub_join_set(%L,false)', :WA), 1);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000018');
select t.denied('PASS a new account cannot join while the code is off', $q$select hub_join((select code from cc))$q$);
reset role;
select t.val('PASS ... and no employee record or membership was left behind', $q$select count(*)::text from employees where auth_user_id = 'ac000000-0000-0000-0000-000000000018'$q$, '0');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a'); select t.rows('PASS (setup) the Owner switches it on again', format('select hub_join_set(%L,true)', :WA), 1); reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000017');
select t.rows('PASS the new account now joins', $q$select hub_join((select code from cc))$q$, 1);
select t.val('PASS ... as a Collaborator who can neither manage, monitor nor invite', format($q$select (ws_my_permissions(%L)->>'role')||'/'||(ws_my_permissions(%L)->>'can_monitor')||'/'||(ws_my_permissions(%L)->>'can_manage_members')||'/'||(ws_my_permissions(%L)->>'can_set_roles')$q$, :WA, :WA, :WA, :WA), 'employee/false/false/false');
select t.val('PASS the agent''s lookup after the join: exactly one employee record (id, organisation, email) for the account', $q$select count(*)||'/'||(count(*) filter (where id is not null and tenant_id = '1c000000-0000-0000-0000-000000000001' and email = 'j3@wa.test')) from employees where auth_user_id = auth.uid()$q$, '1/1');
select t.val('PASS the agent''s membership lookup (workspace id, code, name, organisation) returns the workspace it joined', $q$select w.code||'/'||w.tenant_id from workspace_members m join workspaces w on w.id = m.workspace_id where m.employee_id = (select id from employees where auth_user_id = auth.uid())$q$, 'WA/1c000000-0000-0000-0000-000000000001');
reset role;
-- joining again, and members who already have a role: nothing changes
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a'); select t.rows('PASS the Owner using the code on their own workspace changes nothing', $q$select hub_join((select code from cc))$q$, 1); reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b'); select t.rows('PASS an Admin using the code changes nothing', $q$select hub_join((select code from cc))$q$, 1); reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000001'); select t.rows('PASS a Collaborator using the code changes nothing', $q$select hub_join((select code from cc))$q$, 1); reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000017'); select t.rows('PASS the new member joining again changes nothing', $q$select hub_join((select code from cc))$q$, 1); reset role;
select t.val('PASS no existing member''s role or monitoring access changed, and exactly one membership was added (the new account)', format($q$select (select count(*) from workspace_members m join snap s using (employee_id) where m.workspace_id=%L and (m.role is distinct from s.role or m.monitoring_access is distinct from s.monitoring_access))||'/'||((select count(*) from workspace_members where workspace_id=%L)-(select count(*) from snap))$q$, :WA, :WA), '0/1');
select t.val('PASS a class code never grants monitoring access: the new membership carries no grant (flag is not true) and its role is the lowest one', $q$select (m.monitoring_access is not true)::text||'/'||m.role from workspace_members m join employees e on e.id=m.employee_id where e.auth_user_id='ac000000-0000-0000-0000-000000000017'$q$, 'true/employee');
delete from workspace_members where employee_id = (select id from employees where auth_user_id='ac000000-0000-0000-0000-000000000017'); delete from employees where auth_user_id='ac000000-0000-0000-0000-000000000017';
delete from employees where auth_user_id='ac000000-0000-0000-0000-000000000019'; 
drop table snap;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000011');
reset role;
\echo '== creating a workspace: one transaction, creator from the session'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000010');
select t.denied('PASS an unconfirmed account cannot create a workspace', $q$select ws_create('Unconfirmed','unconfirmed-1')$q$);
reset role;
select t.val('PASS (baseline) 2 tenants, 6 employees, 3 workspaces', $q$select ((select count(*) from tenants)-(select t from base))||'/'||((select count(*) from employees)-(select e from base))||'/'||((select count(*) from workspaces)-(select w from base))$q$, '2/6/3');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.denied('PASS bad names and identifiers are refused', $q$select ws_create('','good-slug')$q$); select t.denied('PASS ... too short', $q$select ws_create('Name','ab')$q$); select t.denied('PASS ... spaces', $q$select ws_create('Name','bad slug')$q$); select t.denied('PASS ... leading hyphen', $q$select ws_create('Name','-bad-slug')$q$);
select t.denied('PASS ... an over-long name', $q$select ws_create(repeat('n',81),'long-name-ws')$q$);
create temp table w1 as select ws_create('Alpha Lab','alpha-lab') id; grant select on w1 to authenticated;
select t.val('PASS U creates "Alpha Lab" and is its Owner at once', $q$select role||'/'||name from hub_my_workspaces() where workspace_id=(select id from w1)$q$, 'owner/Alpha Lab');
reset role;
select t.val('PASS the creation made one tenant, one employee (U''s verified email) and one workspace; the Owner has NO monitoring access', $q$select ((select count(*) from tenants)-(select t from base))||'/'||((select count(*) from employees)-(select e from base))||'/'||((select count(*) from workspaces)-(select w from base))||'/'||(select e.email from employees e where e.auth_user_id='ac000000-0000-0000-0000-00000000000f')||'/'||(select code from workspaces where id=(select id from w1))||'/'||(select monitoring_access::text from workspace_members where workspace_id=(select id from w1))$q$, '3/7/4/u@wa.test/ALPHA-LAB/false');
select t.val('PASS the new organisation is a NEW tenant, not T1 or T2', $q$select (t.id not in ('1c000000-0000-0000-0000-000000000001','1c000000-0000-0000-0000-000000000002'))::text from tenants t join workspaces w on w.tenant_id=t.id where w.id=(select id from w1)$q$, 'true');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.denied('PASS the same identifier again is refused (409), in any letter case', $q$select ws_create('Alpha 2','ALPHA-LAB')$q$);
select t.rows('PASS a second workspace reuses U''s own organisation', $q$select ws_create('Beta Lab','beta-lab')$q$, 1);
reset role;
select t.val('PASS ... no extra tenant or employee was created', $q$select ((select count(*) from tenants)-(select t from base))||'/'||((select count(*) from employees)-(select e from base))||'/'||((select count(*) from workspaces)-(select w from base))$q$, '3/7/5');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000011');
select t.denied('PASS a failing create leaves nothing behind: N asks for a taken identifier', $q$select ws_create('Gamma','alpha-lab')$q$);
reset role;
select t.val('PASS ... no tenant, employee or workspace remained (all-or-nothing)', $q$select ((select count(*) from tenants)-(select t from base))||'/'||((select count(*) from employees)-(select e from base))||'/'||((select count(*) from workspaces)-(select w from base))||'/'||(select count(*) from employees where auth_user_id='ac000000-0000-0000-0000-000000000011')$q$, '3/7/5/0');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.val('PASS U cannot see A or any other workspace of another organisation', format($q$select count(*)::text from hub_my_workspaces() where workspace_id in (%L,%L,%L)$q$, :WA, :WB, :WC), '0');
select t.denied('PASS U cannot read A''s People', format('select * from hub_people(%L)', :WA));
select t.denied('PASS U, who now has an organisation of their own, cannot join A with its class code: one account, one organisation', $q$select hub_join((select code from cc))$q$);
select t.denied('PASS direct inserts into workspaces, tenants, employees and memberships are refused', $q$insert into workspaces(tenant_id,code,name) values ((select tenant_id from employees where auth_user_id=auth.uid()),'DIRECT','x')$q$);
select t.denied('PASS ... memberships', format($q$insert into workspace_members(workspace_id,employee_id,role) values (%L,(select id from employees where auth_user_id=auth.uid()),'owner')$q$, :WA));
select t.rows('PASS creating up to 10 owned workspaces works', $q$select ws_create('W'||g, 'limit-ws-'||g) from generate_series(1,8) g$q$, 8);
select t.denied('PASS the 11th is refused', $q$select ws_create('Too many','limit-ws-9')$q$);
reset role;
\echo '== invitations: who may invite whom'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000001');
select t.denied('PASS a Collaborator cannot invite', format($q$select ws_invite(%L,'n@wa.test','employee')$q$, :WA)); select t.denied('PASS ... or list invitations', format('select * from ws_invitations(%L)', :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000e');
select t.denied('PASS an outsider of another organisation cannot invite into A', format($q$select ws_invite(%L,'n@wa.test','employee')$q$, :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin cannot invite an Admin', format($q$select ws_invite(%L,'m@wa.test','manager')$q$, :WA));
select t.denied('PASS ... an unknown role', format($q$select ws_invite(%L,'n@wa.test','owner')$q$, :WA)); select t.denied('PASS ... an invalid email', format($q$select ws_invite(%L,'not-an-email','employee')$q$, :WA));
select t.denied('PASS ... or someone who is already a member (their role is never changed by an invitation)', format($q$select ws_invite(%L,'C2@Wa.Test','employee')$q$, :WA));
insert into public.tk select 'N', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'  N@Wa.Test ','employee') r) q;
select t.val('PASS an Admin invites a Collaborator (email normalised, role fixed, seven days)', $q$select (select count(*) from tk where name='N')::text$q$, '1');
select t.denied('PASS a second invitation to the same address while one is pending is refused (409)', format($q$select ws_invite(%L,'n@wa.test','employee')$q$, :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
insert into public.tk select 'M', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'m@wa.test','manager') r) q;
insert into public.tk select 'P', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'p@wa.test','employee') r) q;
insert into public.tk select 'R', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'r@wa.test','employee') r) q;
insert into public.tk select 'S', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'s@wa.test','employee') r) q;
insert into public.tk select 'V', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'v@wa.test','manager') r) q;
select t.val('PASS the Owner invited an Admin and Collaborators (5 more)', $q$select count(*)::text from tk$q$, '6');
select t.val('PASS the Owner sees 6 pending invitations', format('select count(*)::text from ws_invitations(%L)', :WA), '6');
select t.val('PASS ... and the list carries no token column', $q$select count(*)::text from jsonb_object_keys((select to_jsonb(i) from ws_invitations('2c000000-0000-0000-0000-00000000000a') i limit 1)) k where k like '%token%'$q$, '0');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.val('PASS an Admin sees them too but may manage only the Collaborator invitations (4 of 6)', format($q$select count(*)::text||'/'||(count(*) filter (where can_manage))::text from ws_invitations(%L)$q$, :WA), '6/4');
reset role;
\echo '== accepting: only the intended, verified account; once'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000012');
select t.denied('PASS M cannot use N''s invitation (wrong account)', $q$select ws_invite_accept((select tok from tk where name='N'))$q$); select t.denied('PASS ... nor look it up', $q$select ws_invite_lookup((select tok from tk where name='N'))$q$);
select t.val('PASS M''s own invitation shows workspace, role and expiry to M', $q$select ((ws_invite_lookup((select tok from tk where name='M')))->>'role')||'/'||((ws_invite_lookup((select tok from tk where name='M')))->>'workspace_name')$q$, 'manager/A');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000010');
select t.denied('PASS an UNCONFIRMED account cannot accept even with the right address and token', $q$select ws_invite_accept((select tok from tk where name='P'))$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000f');
select t.denied('PASS U (right kind of account, wrong address) cannot accept N''s invitation', $q$select ws_invite_accept((select tok from tk where name='N'))$q$);
reset role;
select t.val('PASS (baseline) A has 5 members', format($q$select count(*)::text from workspace_members where workspace_id=%L$q$, :WA), '5');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000011');
select t.rows('PASS N accepts as a Collaborator', $q$select ws_invite_accept((select tok from tk where name='N'))$q$, 1);
select t.val('PASS ... and sees the workspace as a Collaborator', format($q$select role from hub_my_workspaces() where workspace_id=%L$q$, :WA), 'employee');
select t.denied('PASS the same invitation cannot be accepted twice', $q$select ws_invite_accept((select tok from tk where name='N'))$q$);
reset role;
select t.val('PASS exactly one new membership and one new employee record (in A''s organisation, with N''s email)', format($q$select (select count(*) from workspace_members where workspace_id=%L)||'/'||(select count(*) from employees where auth_user_id='ac000000-0000-0000-0000-000000000011' and tenant_id='1c000000-0000-0000-0000-000000000001' and email='n@wa.test')$q$, :WA), '6/1');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000012');
select t.rows('PASS M accepts as an Admin', $q$select ws_invite_accept((select tok from tk where name='M'))$q$, 1);
select t.val('PASS ... M is an Admin with NO monitoring access', format($q$select (ws_my_permissions(%L)->>'role')||'/'||(ws_my_permissions(%L)->>'can_monitor')$q$, :WA, :WA), 'manager/false');
select t.denied('PASS ... M cannot read the Collaborator''s sessions', format('select * from mon_sessions(%L,%L)', :WA, :C1)); select t.denied('PASS ... nor a session in detail', format('select mon_session_detail(%L)', :SESS));
select t.val('PASS ... but can read the Collaborator''s task history (administration, not monitoring)', format('select count(*)::text from profile_history(%L,%L)', :WA, :C1), '1');
reset role;
\echo '== revoked, expired, replaced and stale invitations'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin cannot revoke an Admin invitation', $q$select ws_invite_revoke((select iid from tk where name='V'))$q$); select t.denied('PASS ... nor resend it', $q$select ws_invite_resend((select iid from tk where name='V'))$q$);
select t.rows('PASS an Admin revokes a Collaborator invitation (R)', $q$select ws_invite_revoke((select iid from tk where name='R'))$q$, 1);
select t.denied('PASS a revoked invitation cannot be revoked or resent again', $q$select ws_invite_resend((select iid from tk where name='R'))$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000013');
select t.denied('PASS R cannot accept a revoked invitation', $q$select ws_invite_accept((select tok from tk where name='R'))$q$);
reset role;
update workspace_invitations set expires_at = now() - interval '1 minute' where id = (select iid from tk where name='S');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000014');
select t.denied('PASS S cannot accept an expired invitation', $q$select ws_invite_accept((select tok from tk where name='S'))$q$); select t.denied('PASS ... nor look it up', $q$select ws_invite_lookup((select tok from tk where name='S'))$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.val('PASS the Owner/Admin list shows the expired one as expired', format($q$select state from ws_invitations(%L) where email='s@wa.test'$q$, :WA), 'expired');
create temp table old_s as select tok from tk where name='S'; grant select on old_s to authenticated;
create temp table new_s as select ws_invite_resend((select iid from tk where name='S'))->>'token' tok; grant select on new_s to authenticated;
select t.val('PASS resending issues a new token for the same invitation', $q$select ((select tok from new_s) <> (select tok from old_s))::text$q$, 'true');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000014');
select t.denied('PASS the old link no longer works', $q$select ws_invite_accept((select tok from old_s))$q$);
select t.rows('PASS the resent link works for S, and the role is still Collaborator (a resend changes no role)', $q$select ws_invite_accept((select tok from new_s))$q$, 1);
select t.val('PASS ... S is a Collaborator', format($q$select role from hub_my_workspaces() where workspace_id=%L$q$, :WA), 'employee');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS an invitation to someone who is now a member is refused; their role stays', format($q$select ws_invite(%L,'s@wa.test','manager')$q$, :WA));
select t.denied('PASS an accepted invitation cannot be resent', $q$select ws_invite_resend((select iid from tk where name='N'))$q$);
reset role;
select t.val('PASS S and N are still Collaborators and M is still an Admin', format($q$select string_agg(e.email||':'||m.role, ',' order by e.email) from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L and e.email in ('s@wa.test','n@wa.test','m@wa.test')$q$, :WA), 'm@wa.test:manager,n@wa.test:employee,s@wa.test:employee');
\echo '== accounts of another organisation cannot be invited in'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
insert into public.tk select 'Z', r->>'token', (r->>'id')::uuid from (select ws_invite(:WA,'z@wa.test','employee') r) q;
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000e');
select t.denied('PASS Z (employee of another organisation, right address) cannot join A', $q$select ws_invite_accept((select tok from tk where name='Z'))$q$);
reset role;
select t.val('PASS ... A has no member from T2', format($q$select count(*)::text from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L and e.tenant_id='1c000000-0000-0000-0000-000000000002'$q$, :WA), '0');
create table public.eid as select id, email from public.employees; grant select on public.eid to authenticated;
\echo '== roles: only the Owner'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin cannot promote a Collaborator to Admin', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :C1)); select t.denied('PASS ... nor themselves to Owner', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :A));
select t.denied('PASS ... nor demote the Owner', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :O)); select t.denied('PASS ... nor demote another Admin', format($q$select hub_set_role(%L,(select id from eid where email='m@wa.test'),'employee')$q$, :WA));
select t.denied('PASS ... nor remove the Owner', format('select hub_remove_member(%L,%L)', :WA, :O)); select t.denied('PASS ... nor another Admin', format('select hub_remove_member(%L,(select id from eid where email=''m@wa.test''))', :WA));
select t.denied('PASS ... nor change monitoring access', format('select ws_set_monitoring(%L,%L,true)', :WA, :A)); select t.denied('PASS ... nor transfer ownership', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :A));
select t.rows('PASS an Admin removes a Collaborator (N)', format('select hub_remove_member(%L,(select id from eid where email=''n@wa.test''))', :WA), 1);
reset role;
select t.val('PASS the denied requests changed nothing: roles are O owner, A and M admin, C1 C2 X S collaborators', format($q$select string_agg(e.email||':'||m.role, ',' order by e.email) from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L$q$, :WA), 'a@wa.test:manager,c1@wa.test:employee,c2@wa.test:employee,m@wa.test:manager,o@wa.test:owner,s@wa.test:employee,x@wa.test:employee');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000001');
select t.denied('PASS a Collaborator cannot change roles', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :C1)); select t.denied('PASS ... remove anyone', format('select hub_remove_member(%L,%L)', :WA, :C2)); select t.denied('PASS ... list members for management', format('select * from ws_members(%L)', :WA));
select t.denied('PASS ... edit settings', format($q$select ws_settings_update(%L,'Hijack','UTC')$q$, :WA)); select t.denied('PASS ... or invite', format($q$select ws_invite(%L,'q@wa.test','employee')$q$, :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS the Owner cannot set the role owner directly', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :C1)); select t.denied('PASS ... nor demote themself', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :O));
select t.denied('PASS ... nor leave', format('select hub_remove_member(%L,%L)', :WA, :O)); select t.denied('PASS ... nor remove themself', format('select hub_remove_member(%L,%L)', :WA, :O));
select t.denied('PASS an unknown role is refused', format($q$select hub_set_role(%L,%L,'admin')$q$, :WA, :C1));
select t.rows('PASS the Owner appoints an Admin (C1)', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :C1), 1);
select t.val('PASS ... the new Admin has no monitoring access', format($q$select monitoring::text from ws_members(%L) where employee_id=%L$q$, :WA, :C1), 'false');
select t.rows('PASS the Owner removes an Admin (M)', format('select hub_remove_member(%L,(select id from eid where email=''m@wa.test''))', :WA), 1);
select t.rows('PASS the Owner demotes an Admin back to Collaborator (C1)', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :C1), 1);
reset role;
\echo '== an invitation dies when its inviter may no longer grant that role'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000015');
select t.val('PASS V can still read the Admin invitation the Owner sent', $q$select (ws_invite_lookup((select tok from tk where name='V')))->>'role'$q$, 'manager');
reset role;
\echo '== ownership transfer'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS a wrong confirmation is refused', format($q$select ws_transfer_ownership(%L,%L,'wa')$q$, :WA, :C2)); select t.denied('PASS ... a missing one', format($q$select ws_transfer_ownership(%L,%L,null)$q$, :WA, :C2));
select t.denied('PASS ... a transfer to yourself', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :O)); select t.denied('PASS ... to someone who is not a member of the workspace', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :Z));
select t.denied('PASS ... to nobody', format($q$select ws_transfer_ownership(%L,null,'WA')$q$, :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin cannot transfer', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :A));
reset role;
select t.val('PASS (baseline) one Owner', format($q$select count(*)::text from workspace_members where workspace_id=%L and role='owner'$q$, :WA), '1');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.rows('PASS the Owner transfers ownership to a Collaborator (C2) with the typed identifier', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :C2), 1);
reset role;
select t.val('PASS exactly one Owner: C2; the former Owner O is now an Admin', format($q$select (select count(*) from workspace_members where workspace_id=%L and role='owner')||'/'||(select e.email from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L and m.role='owner')||'/'||(select role from workspace_members where workspace_id=%L and employee_id=%L)$q$, :WA, :WA, :WA, :O), '1/c2@wa.test/manager');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS the former Owner can no longer transfer', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :O)); select t.denied('PASS ... change roles', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :C1));
select t.denied('PASS ... invite an Admin', format($q$select ws_invite(%L,'q@wa.test','manager')$q$, :WA)); select t.denied('PASS ... grant monitoring', format('select ws_set_monitoring(%L,%L,true)', :WA, :O));
select t.denied('PASS ... remove an Admin or the Owner', format('select hub_remove_member(%L,%L)', :WA, :C2));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000015');
select t.denied('PASS the former Owner''s pending Admin invitation (V) no longer works: its sender cannot grant Admin any more', $q$select ws_invite_accept((select tok from tk where name='V'))$q$);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000002');
select t.rows('PASS the new Owner can manage roles (appoints O''s colleague X... as Admin)', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :X), 1);
select t.rows('PASS ... and can transfer to an Admin (back to O), which makes C2 an Admin', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :O), 1);
reset role;
select t.val('PASS one Owner again (O); C2 and X are Admins', format($q$select string_agg(e.email||':'||m.role, ',' order by e.email) from workspace_members m join employees e on e.id=m.employee_id where m.workspace_id=%L and m.role in ('owner','manager')$q$, :WA), 'a@wa.test:manager,c2@wa.test:manager,o@wa.test:owner,x@wa.test:manager');
\echo '== monitoring is not an administration right'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS the Owner (explicit no-monitoring) cannot read a Collaborator''s sessions', format('select * from mon_sessions(%L,%L)', :WA, :C1)); select t.denied('PASS ... nor a session in detail', format('select mon_session_detail(%L)', :SESS));
select t.denied('PASS ... nor telemetry, findings, activity, rating or screenshots', format('select mon_telemetry(%L)', :SESS)); select t.denied('PASS ... timesheets', format($q$select * from mon_timesheet(%L,%L,'2026-03-23','2026-03-29')$q$, :WA, :C1));
select t.val('PASS ... but can read the Collaborator''s task history and permissions say so', format($q$select (select count(*) from profile_history(%L,%L))||'/'||(ws_my_permissions(%L)->>'can_monitor')$q$, :WA, :C1, :WA), '1/false');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.val('PASS the legacy Admin A (monitoring flag NULL) keeps reading exactly as before', format('select count(*)::text from mon_sessions(%L,%L)', :WA, :C1), '1');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS monitoring cannot be granted to a Collaborator', format('select ws_set_monitoring(%L,%L,true)', :WA, :C1)); select t.denied('PASS ... or to a non-member', format('select ws_set_monitoring(%L,%L,true)', :WA, :Z));
select t.rows('PASS the Owner explicitly grants monitoring to themself', format('select ws_set_monitoring(%L,%L,true)', :WA, :O), 1);
select t.val('PASS ... and now reads the sessions', format('select count(*)::text from mon_sessions(%L,%L)', :WA, :C1), '1');
select t.rows('PASS the Owner withdraws the legacy Admin''s monitoring access', format('select ws_set_monitoring(%L,%L,false)', :WA, :A), 1);
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.denied('PASS ... A can no longer read the sessions', format('select * from mon_sessions(%L,%L)', :WA, :C1));
select t.val('PASS ... but is still an Admin who can invite a Collaborator', format($q$select (ws_invite(%L,'w1@wa.test','employee')->>'role')$q$, :WA), 'employee');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000001');
select t.val('PASS a Collaborator always reads their OWN session', format('select count(*)::text from mon_sessions(%L,%L)', :WA, :C1), '1');
select t.denied('PASS ... and never a colleague''s', format('select * from mon_sessions(%L,%L)', :WA, :C2));
reset role;
\echo '== Owner of A who is a Collaborator in B'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS O cannot manage B: members', format('select * from ws_members(%L)', :WB)); select t.denied('PASS ... invite into B', format($q$select ws_invite(%L,'q@wa.test','employee')$q$, :WB)); select t.denied('PASS ... change roles in B', format($q$select hub_set_role(%L,%L,'manager')$q$, :WB, :C1));
select t.denied('PASS ... grant monitoring in B', format('select ws_set_monitoring(%L,%L,true)', :WB, :O)); select t.denied('PASS ... transfer B', format($q$select ws_transfer_ownership(%L,%L,'WB')$q$, :WB, :O));
select t.denied('PASS ... read X''s session in B through A''s monitoring grant', format('select * from mon_sessions(%L,%L)', :WB, :X)); select t.denied('PASS ... or the same session by id', format('select mon_session_detail(%L)', :SESSX));
select t.denied('PASS ... or B''s settings changes', format($q$select ws_settings_update(%L,'Hijack','UTC')$q$, :WB));
select t.val('PASS O''s role in B is Collaborator', format($q$select ws_my_permissions(%L)->>'role'$q$, :WB), 'employee');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000d');
select t.denied('PASS X, Owner of B but only an Admin of A after the earlier step, still cannot change roles in A', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :C1)) ;
reset role;
\echo '== tenant isolation'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.denied('PASS an Owner cannot touch a workspace of another organisation', format('select * from ws_members(%L)', :WC)); select t.denied('PASS ... settings', format('select ws_settings(%L)', :WC));
select t.denied('PASS ... invite into it', format($q$select ws_invite(%L,'q@wa.test','employee')$q$, :WC));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000e');
select t.denied('PASS the Owner of C has no power in A or B', format('select * from ws_members(%L)', :WA)); select t.denied('PASS ...', format($q$select ws_transfer_ownership(%L,%L,'WA')$q$, :WA, :Z));
reset role;
\echo '== an account with two employee records is refused (the agent and the schema assume one)'
insert into auth.users(id,email,email_confirmed_at) values ('ac000000-0000-0000-0000-000000000016','d@wa.test',now());
insert into employees(id,tenant_id,auth_user_id,email) values ('ec000000-0000-0000-0000-000000000016','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000016','d@wa.test'),('ec000000-0000-0000-0000-000000000017','1c000000-0000-0000-0000-000000000002','ac000000-0000-0000-0000-000000000016','d@wa.test');
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
insert into public.tk select 'D', r->>'token', (r->>'id')::uuid from (select ws_invite('2c000000-0000-0000-0000-00000000000a','d@wa.test','employee') r) q;
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000016');
select t.denied('PASS such an account cannot create a workspace', $q$select ws_create('Dup records','dup-records')$q$); select t.denied('PASS ... nor accept an invitation', $q$select ws_invite_accept((select tok from tk where name='D'))$q$);
reset role;
\echo '== settings and the permission summary'
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000b');
select t.rows('PASS an Admin edits the routine settings', format($q$select ws_settings_update(%L,'Renamed A','Europe/Berlin')$q$, :WA), 1);
select t.val('PASS ... and they take effect', format($q$select (ws_settings(%L)->>'name')||'/'||(ws_settings(%L)->>'timezone')||'/'||(ws_settings(%L)->>'can_edit')$q$, :WA, :WA, :WA), 'Renamed A/Europe/Berlin/true');
select t.denied('PASS an unknown timezone is refused', format($q$select ws_settings_update(%L,'A','Mars/Base')$q$, :WA)); select t.denied('PASS ... an empty name', format($q$select ws_settings_update(%L,'  ','UTC')$q$, :WA));
select t.val('PASS Admin permissions: manage members, invite Collaborators only, no role changes, no transfer', format($q$select concat_ws(',', p->>'can_manage_members', p->>'can_invite_admin', p->>'can_invite_collaborator', p->>'can_set_roles', p->>'can_transfer_ownership', p->>'can_leave') from (select ws_my_permissions(%L) p) q $q$, :WA), 'true,false,true,false,false,true');
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-000000000001');
select t.val('PASS a Collaborator is told: nothing to manage', format($q$select concat_ws(',', p->>'can_manage_members', p->>'can_invite_collaborator', p->>'can_set_roles', p->>'can_edit_settings', p->>'can_leave') from (select ws_my_permissions(%L) p) q $q$, :WA), 'false,false,false,false,true');
select t.val('PASS ... but may read the workspace settings', format($q$select (ws_settings(%L)->>'can_edit')$q$, :WA), 'false');
select t.denied('PASS ... and cannot edit them', format($q$select ws_settings_update(%L,'Hijack','UTC')$q$, :WA));
reset role;
set role authenticated; select t.as_user('ac000000-0000-0000-0000-00000000000a');
select t.val('PASS Owner permissions: everything but leaving', format($q$select concat_ws(',', p->>'can_manage_members', p->>'can_invite_admin', p->>'can_set_roles', p->>'can_transfer_ownership', p->>'can_grant_monitoring', p->>'can_leave') from (select ws_my_permissions(%L) p) q $q$, :WA), 'true,true,true,true,true,false');
reset role;
\echo '== existing behaviour is untouched'
\echo 'workspace admin isolation: done'
