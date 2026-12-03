-- Phase 3a workspace hub: roles, People, announcements. Ordinary roles only (authenticated / anon with a JWT subject),
-- never a superuser for the checked statements. PASS = required. EDIT/LIMIT = documented behaviour. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists t;
grant usage on schema t to anon, authenticated;
create or replace function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int;
begin
  execute q; get diagnostics n = row_count;
  if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if;
  raise notice '%', label;
end $$;
create or replace function t.denied(label text, q text) returns void language plpgsql as $$
begin
  execute q;
  raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or unique_violation or not_null_violation then
  raise notice '%', label;
end $$;
create or replace function t.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text;
begin
  execute q into v;
  if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if;
  raise notice '%', label;
end $$;

-- Fixture (superuser): tenants T1 (workspaces WA, WB) and T2 (WC); people:
--   M  manager of WA and only an employee in WB     E1, E2 employees in WA
--   X  same tenant, member of WB only (an outsider to WA)     O  manager of WC in the OTHER tenant
--   N  signed in but not an employee anywhere
insert into tenants(id,name) values ('13000000-0000-0000-0000-000000000001','T1'), ('13000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values
 ('23000000-0000-0000-0000-00000000000a','13000000-0000-0000-0000-000000000001','WA-CLOCKIN','Workspace A'),
 ('23000000-0000-0000-0000-00000000000b','13000000-0000-0000-0000-000000000001','WB-CLOCKIN','Workspace B'),
 ('23000000-0000-0000-0000-00000000000c','13000000-0000-0000-0000-000000000002','WC-CLOCKIN','Workspace C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e3000000-0000-0000-0000-00000000000a','13000000-0000-0000-0000-000000000001','a3000000-0000-0000-0000-000000000000','m@example.test'),
 ('e3000000-0000-0000-0000-000000000001','13000000-0000-0000-0000-000000000001','a3000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e3000000-0000-0000-0000-000000000002','13000000-0000-0000-0000-000000000001','a3000000-0000-0000-0000-000000000002','e2@example.test'),
 ('e3000000-0000-0000-0000-00000000000d','13000000-0000-0000-0000-000000000001','a3000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e3000000-0000-0000-0000-00000000000e','13000000-0000-0000-0000-000000000002','a3000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-00000000000a','manager'),
 ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-000000000001','employee'),
 ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-000000000002','employee'),
 ('23000000-0000-0000-0000-00000000000b','e3000000-0000-0000-0000-00000000000a','employee'),
 ('23000000-0000-0000-0000-00000000000b','e3000000-0000-0000-0000-00000000000d','manager'),
 ('23000000-0000-0000-0000-00000000000c','e3000000-0000-0000-0000-00000000000e','manager');
insert into announcements(id,workspace_id,author_employee_id,title,body) values
 ('a3a00000-0000-0000-0000-000000000001','23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-00000000000a','Welcome to A','Hello A'),
 ('a3b00000-0000-0000-0000-000000000001','23000000-0000-0000-0000-00000000000b','e3000000-0000-0000-0000-00000000000d','Welcome to B','Hello B'),
 ('a3c00000-0000-0000-0000-000000000001','23000000-0000-0000-0000-00000000000c','e3000000-0000-0000-0000-00000000000e','Welcome to C','Hello C');

create or replace function t.as_user(u text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.sub', u, false);
end $$;
\set WA '''23000000-0000-0000-0000-00000000000a'''
\set WB '''23000000-0000-0000-0000-00000000000b'''
\set WC '''23000000-0000-0000-0000-00000000000c'''

\echo '== schema and privileges'
select t.val('PASS role defaults to employee for a membership that does not name one', $q$select column_default from information_schema.columns where table_name='workspace_members' and column_name='role'$q$, '''employee''::text');
select t.val('PASS role is constrained to manager|employee', $q$select count(*)::text from pg_constraint where conrelid='public.workspace_members'::regclass and pg_get_constraintdef(oid) like '%manager%employee%'$q$, '1');
select t.val('PASS announcements: no client privilege besides select, insert, update, delete', $q$select string_agg(p, ',' order by p) from (select distinct privilege_type p from information_schema.role_table_grants where table_name='announcements' and grantee in ('anon','authenticated')) x$q$, 'DELETE,INSERT,SELECT,UPDATE');
select t.val('PASS anon holds no privilege on announcements', $q$select count(*)::text from information_schema.role_table_grants where table_name='announcements' and grantee='anon'$q$, '0');
select t.val('PASS RLS is enabled on announcements', $q$select relrowsecurity::text from pg_class where oid='public.announcements'::regclass$q$, 'true');

\echo '== anonymous'
set role anon; select t.as_user('');
select t.denied('PASS anonymous cannot read announcements', 'select * from announcements');
select t.denied('PASS anonymous cannot list announcements through the API', format('select * from hub_list_announcements(%L)', :WA));
select t.denied('PASS anonymous cannot call hub_my_workspaces', 'select * from hub_my_workspaces()');
select t.denied('PASS anonymous cannot call hub_people', format('select * from hub_people(%L)', :WA));
select t.denied('PASS anonymous cannot post', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
select t.denied('PASS anonymous cannot call the role helper', format('select is_workspace_manager(%L)', :WA));
select t.denied('PASS anonymous cannot insert an announcement', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-00000000000a','x','y')$q$, :WA));
reset role;

\echo '== a signed-in user who is not an employee (N)'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-0000000000ff');
select t.rows('PASS N sees no workspace', 'select * from hub_my_workspaces()', 0);
select t.rows('PASS N reads no announcement row', 'select * from announcements', 0);
select t.denied('PASS N is refused the announcement list', format('select * from hub_list_announcements(%L)', :WA));
select t.denied('PASS N is refused the people list', format('select * from hub_people(%L)', :WA));
select t.denied('PASS N cannot post', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
reset role;

\echo '== manager M (manager of A, employee in B)'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000000');
select t.rows('PASS M sees both workspaces', 'select * from hub_my_workspaces()', 2);
select t.val('PASS M is manager in A', format($q$select role from hub_my_workspaces() where workspace_id=%L$q$, :WA), 'manager');
select t.val('PASS M is only an employee in B (roles are workspace-scoped)', format($q$select role from hub_my_workspaces() where workspace_id=%L$q$, :WB), 'employee');
select t.rows('PASS M reads the people list of A (M, E1, E2)', format('select * from hub_people(%L)', :WA), 3);
select t.rows('PASS M as an employee of B sees B''s manager and self only', format('select * from hub_people(%L)', :WB), 2);
select t.rows('PASS M lists A announcements', format('select * from hub_list_announcements(%L)', :WA), 1);
select t.val('PASS the list tells M that M can manage A', format('select bool_or(can_manage)::text from hub_list_announcements(%L)', :WA), 'true');
select t.val('PASS the list tells M that M cannot manage B', format('select bool_or(can_manage)::text from hub_list_announcements(%L)', :WB), 'false');
select t.rows('PASS M posts in A through the API', format($q$select hub_post_announcement(%L,'Standup moved','Now at 10:00')$q$, :WA), 1);
select t.rows('PASS M inserts directly in A as themselves', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-00000000000a','Direct','Row')$q$, :WA), 1);
select t.val('PASS the post is attributed to M by the database', format($q$select author_email from hub_list_announcements(%L) where title='Standup moved'$q$, :WA), 'm@example.test');
select t.denied('PASS M cannot post in B (only an employee there)', format($q$select hub_post_announcement(%L,'x','y')$q$, :WB));
select t.denied('PASS M cannot insert in B directly', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-00000000000a','x','y')$q$, :WB));
select t.denied('PASS M cannot post in C (other tenant)', format($q$select hub_post_announcement(%L,'x','y')$q$, :WC));
select t.denied('PASS M cannot attribute a post to someone else', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-000000000001','x','y')$q$, :WA));
select t.rows('PASS M edits an announcement in A', $q$select hub_update_announcement((select id from announcements where title='Direct'),'Direct (edited)','Row v2') is null$q$, 1);
select t.val('PASS the edit shows', format($q$select body from hub_list_announcements(%L) where title='Direct (edited)'$q$, :WA), 'Row v2');
select t.denied('PASS M cannot edit B''s announcement by id', $q$select hub_update_announcement('a3b00000-0000-0000-0000-000000000001','pwn','pwn')$q$);
select t.rows('PASS direct update of B''s announcement affects 0 rows', $q$update announcements set title='pwn' where id='a3b00000-0000-0000-0000-000000000001'$q$, 0);
select t.denied('PASS M cannot delete B''s announcement by id', $q$select hub_delete_announcement('a3b00000-0000-0000-0000-000000000001')$q$);
select t.denied('PASS M cannot delete C''s announcement by id', $q$select hub_delete_announcement('a3c00000-0000-0000-0000-000000000001')$q$);
select t.denied('PASS M cannot move an announcement of A to B', $q$update announcements set workspace_id='23000000-0000-0000-0000-00000000000b' where title='Direct (edited)'$q$);
select t.denied('PASS M cannot move an announcement of A to C', $q$update announcements set workspace_id='23000000-0000-0000-0000-00000000000c' where title='Direct (edited)'$q$);
select t.denied('PASS M cannot re-attribute an announcement', $q$update announcements set author_employee_id='e3000000-0000-0000-0000-000000000001' where title='Direct (edited)'$q$);
select t.denied('PASS an empty title is refused', format($q$select hub_post_announcement(%L,'   ','y')$q$, :WA));
select t.denied('PASS a 121-character title is refused', format($q$select hub_post_announcement(%L,repeat('x',121),'y')$q$, :WA));
select t.denied('PASS a 5001-character body is refused', format($q$select hub_post_announcement(%L,'t',repeat('x',5001))$q$, :WA));
select t.rows('PASS markup is stored as plain text (the UI must escape it)', format($q$select hub_post_announcement(%L,'<img src=x onerror=alert(1)>','<script>alert(1)</script>')$q$, :WA), 1);
select t.rows('PASS M deletes an announcement in A', $q$select hub_delete_announcement((select id from announcements where title='Direct (edited)')) is null$q$, 1);
\echo '== no client path to roles or memberships (even for a manager)'
select t.denied('PASS M cannot grant a role', $q$update workspace_members set role='manager' where employee_id='e3000000-0000-0000-0000-000000000001'$q$);
select t.denied('PASS M cannot add a member', $q$insert into workspace_members(workspace_id,employee_id,role) values ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-00000000000d','employee')$q$);
select t.denied('PASS M cannot remove a member', $q$delete from workspace_members where employee_id='e3000000-0000-0000-0000-000000000001'$q$);
select t.rows('PASS M cannot read E1''s employee row directly (only through the People API)', $q$select * from employees where id='e3000000-0000-0000-0000-000000000001'$q$, 0);
reset role;

\echo '== employee E1 (member of A)'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000001');
select t.rows('PASS E1 sees only workspace A', 'select * from hub_my_workspaces()', 1);
select t.val('PASS E1 is an employee', 'select role from hub_my_workspaces()', 'employee');
select t.rows('PASS E1 reads A''s announcements', format('select * from hub_list_announcements(%L)', :WA), 3);
select t.rows('PASS E1 reads the rows directly too (RLS)', format('select * from announcements where workspace_id=%L', :WA), 3);
select t.val('PASS the list tells E1 that E1 cannot manage', format('select bool_or(can_manage)::text from hub_list_announcements(%L)', :WA), 'false');
select t.rows('PASS E1 sees the manager and self in People, not E2', format('select * from hub_people(%L)', :WA), 2);
select t.val('PASS E1''s people list does not contain E2', format($q$select count(*)::text from hub_people(%L) where email='e2@example.test'$q$, :WA), '0');
select t.denied('PASS E1 cannot post (API)', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
select t.denied('PASS E1 cannot insert directly', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-000000000001','x','y')$q$, :WA));
select t.denied('PASS E1 cannot post claiming to be the manager', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-00000000000a','x','y')$q$, :WA));
select t.denied('PASS E1 cannot edit (API)', $q$select hub_update_announcement('a3a00000-0000-0000-0000-000000000001','pwn','pwn')$q$);
select t.rows('PASS E1 cannot edit directly (0 rows)', $q$update announcements set title='pwn' where id='a3a00000-0000-0000-0000-000000000001'$q$, 0);
select t.denied('PASS E1 cannot delete (API)', $q$select hub_delete_announcement('a3a00000-0000-0000-0000-000000000001')$q$);
select t.rows('PASS E1 cannot delete directly (0 rows)', $q$delete from announcements where id='a3a00000-0000-0000-0000-000000000001'$q$, 0);
select t.denied('PASS E1 cannot promote self', $q$update workspace_members set role='manager' where employee_id='e3000000-0000-0000-0000-000000000001'$q$);
select t.denied('PASS E1 cannot insert a manager membership for self', $q$insert into workspace_members(workspace_id,employee_id,role) values ('23000000-0000-0000-0000-00000000000b','e3000000-0000-0000-0000-000000000001','manager')$q$);
select t.denied('PASS E1 cannot add self to B', $q$insert into workspace_members(workspace_id,employee_id) values ('23000000-0000-0000-0000-00000000000b','e3000000-0000-0000-0000-000000000001')$q$);
select t.denied('PASS E1 cannot read B''s announcements by changing the id', format('select * from hub_list_announcements(%L)', :WB));
select t.rows('PASS E1 reads 0 B announcement rows directly', format('select * from announcements where workspace_id=%L', :WB), 0);
select t.rows('PASS E1 cannot fetch B''s announcement by its id', $q$select * from announcements where id='a3b00000-0000-0000-0000-000000000001'$q$, 0);
select t.denied('PASS E1 is refused B''s people list', format('select * from hub_people(%L)', :WB));
select t.rows('PASS E1 sees no workspace row for B or C', $q$select * from workspaces where id in ('23000000-0000-0000-0000-00000000000b','23000000-0000-0000-0000-00000000000c')$q$, 0);
select t.denied('PASS E1 cannot TRUNCATE announcements', 'truncate announcements');
select t.denied('PASS E1 cannot rename the workspace', $q$update workspaces set name='x' where id='23000000-0000-0000-0000-00000000000a'$q$);
reset role;

\echo '== same-tenant outsider X (member of B only)'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-00000000000d');
select t.denied('PASS X cannot list A announcements by changing the workspace id', format('select * from hub_list_announcements(%L)', :WA));
select t.rows('PASS X reads 0 A announcement rows directly', format('select * from announcements where workspace_id=%L', :WA), 0);
select t.rows('PASS X cannot fetch A''s announcement by id', $q$select * from announcements where id='a3a00000-0000-0000-0000-000000000001'$q$, 0);
select t.denied('PASS X is refused A''s people list', format('select * from hub_people(%L)', :WA));
select t.denied('PASS X cannot post in A', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
select t.denied('PASS X cannot insert in A directly even naming A''s manager', format($q$insert into announcements(workspace_id,author_employee_id,title,body) values (%L,'e3000000-0000-0000-0000-00000000000a','x','y')$q$, :WA));
select t.denied('PASS X cannot edit A''s announcement', $q$select hub_update_announcement('a3a00000-0000-0000-0000-000000000001','pwn','pwn')$q$);
select t.denied('PASS X cannot delete A''s announcement', $q$select hub_delete_announcement('a3a00000-0000-0000-0000-000000000001')$q$);
select t.rows('PASS X cannot resolve A''s clock-in code to a workspace', $q$select * from workspaces where code='WA-CLOCKIN'$q$, 0);
select t.rows('PASS X sees only B in the landing list', 'select * from hub_my_workspaces()', 1);
select t.rows('PASS X (manager of B) manages B: posts', format($q$select hub_post_announcement(%L,'B news','for B')$q$, :WB), 1);
select t.rows('PASS X sees B''s whole roster as B''s manager', format('select * from hub_people(%L)', :WB), 2);
reset role;

\echo '== manager O of another tenant'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-00000000000e');
select t.denied('PASS O cannot read A (other tenant)', format('select * from hub_list_announcements(%L)', :WA));
select t.rows('PASS O sees no A rows directly', format('select * from announcements where workspace_id=%L', :WA), 0);
select t.denied('PASS O cannot post in A', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
select t.denied('PASS O cannot edit A''s announcement', $q$select hub_update_announcement('a3a00000-0000-0000-0000-000000000001','pwn','pwn')$q$);
select t.denied('PASS O cannot delete A''s announcement', $q$select hub_delete_announcement('a3a00000-0000-0000-0000-000000000001')$q$);
select t.denied('PASS O is refused A''s people list', format('select * from hub_people(%L)', :WA));
select t.rows('PASS O manages C: posts', format($q$select hub_post_announcement(%L,'C news','for C')$q$, :WC), 1);
reset role;

\echo '== a non-existent workspace id looks the same as one the caller does not belong to'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000001');
select t.denied('PASS unknown workspace id: list refused', $q$select * from hub_list_announcements('99999999-9999-9999-9999-999999999999')$q$);
select t.denied('PASS unknown workspace id: people refused', $q$select * from hub_people('99999999-9999-9999-9999-999999999999')$q$);
select t.denied('PASS unknown announcement id: update refused', $q$select hub_update_announcement('99999999-9999-9999-9999-999999999999','x','y')$q$);
reset role;

\echo '== the clock-in code is not a credential; roles are revocable; a cross-tenant membership grants nothing'
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000001');
select t.rows('PASS a member can read the clock-in code of their own workspace (the agent needs it)', $q$select * from workspaces where code='WA-CLOCKIN'$q$, 1);
select t.denied('PASS knowing the code lets nobody join: a member cannot add anyone', $q$insert into workspace_members(workspace_id,employee_id) values ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-00000000000d')$q$);
reset role;
update workspace_members set role='employee' where workspace_id='23000000-0000-0000-0000-00000000000a' and employee_id='e3000000-0000-0000-0000-00000000000a';
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000000');
select t.denied('PASS a demoted manager loses manager rights at once', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
select t.rows('PASS ... and still reads as a member', format('select * from hub_list_announcements(%L)', :WA), 3);
reset role;
update workspace_members set role='manager' where workspace_id='23000000-0000-0000-0000-00000000000a' and employee_id='e3000000-0000-0000-0000-00000000000a';
delete from workspace_members where workspace_id='23000000-0000-0000-0000-00000000000a' and employee_id='e3000000-0000-0000-0000-000000000002';
set role authenticated; select t.as_user('a3000000-0000-0000-0000-000000000002');
select t.denied('PASS a removed member reads nothing', format('select * from hub_list_announcements(%L)', :WA));
reset role;
insert into workspace_members(workspace_id,employee_id,role) values ('23000000-0000-0000-0000-00000000000a','e3000000-0000-0000-0000-00000000000e','manager');
set role authenticated; select t.as_user('a3000000-0000-0000-0000-00000000000e');
select t.denied('PASS a mistaken cross-tenant manager membership grants no access', format('select * from hub_list_announcements(%L)', :WA));
select t.denied('PASS ... and no manager rights', format($q$select hub_post_announcement(%L,'x','y')$q$, :WA));
reset role;
\echo 'hub isolation: done'
