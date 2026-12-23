-- Global search (migration 20261219000000_global_search.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists sr;
grant usage on schema sr to anon, authenticated;
create or replace function sr.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function sr.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function sr.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function sr.denied(text, text), sr.val(text, text, text), sr.as_user(text) to anon, authenticated;

-- Tenant 1: "Alpha Team" (A: manager M, collaborators E1 and E2), "Alpha Lab" (B: only E1 and manager N), "Alpha Gone" (D: deleted, with E1 and M). X is in the tenant but in no workspace.
-- Tenant 2: "Alpha Other" (C: O), which must never be found by tenant 1.
insert into tenants(id,name) values ('1a000000-0000-0000-0000-000000000001','T1'),('1a000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values
 ('2a000000-0000-0000-0000-00000000000a','1a000000-0000-0000-0000-000000000001','SA','Alpha Team'),('2a000000-0000-0000-0000-00000000000b','1a000000-0000-0000-0000-000000000001','SB','Alpha Lab'),
 ('2a000000-0000-0000-0000-00000000000d','1a000000-0000-0000-0000-000000000001','SD','Alpha Gone'),('2a000000-0000-0000-0000-00000000000c','1a000000-0000-0000-0000-000000000002','SC','Alpha Other');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('ea000000-0000-0000-0000-00000000000a','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000a','m@example.test'),
 ('ea000000-0000-0000-0000-00000000000f','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000f','n@example.test'),
 ('ea000000-0000-0000-0000-000000000001','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-000000000001','eva.one@example.test'),
 ('ea000000-0000-0000-0000-000000000002','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-000000000002','eli.two@example.test'),
 ('ea000000-0000-0000-0000-00000000000d','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000d','x@example.test'),
 ('ea000000-0000-0000-0000-00000000000e','1a000000-0000-0000-0000-000000000002','aa000000-0000-0000-0000-00000000000e','o.eva@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-00000000000a','manager'),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000001','employee'),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000002','employee'),
 ('2a000000-0000-0000-0000-00000000000b','ea000000-0000-0000-0000-00000000000f','manager'),('2a000000-0000-0000-0000-00000000000b','ea000000-0000-0000-0000-000000000001','employee'),
 ('2a000000-0000-0000-0000-00000000000d','ea000000-0000-0000-0000-00000000000a','manager'),('2a000000-0000-0000-0000-00000000000d','ea000000-0000-0000-0000-000000000001','employee'),
 ('2a000000-0000-0000-0000-00000000000c','ea000000-0000-0000-0000-00000000000e','manager');
update employees set display_name = 'Evangeline Q' where id = 'ea000000-0000-0000-0000-000000000001';
\set WA '''2a000000-0000-0000-0000-00000000000a'''
\set WB '''2a000000-0000-0000-0000-00000000000b'''
\set WD '''2a000000-0000-0000-0000-00000000000d'''
\set E1 '''ea000000-0000-0000-0000-000000000001'''
\set E2 '''ea000000-0000-0000-0000-000000000002'''

-- Tasks: published by the managers through the existing function.
set role authenticated; select sr.as_user('aa000000-0000-0000-0000-00000000000a');
select task_create(:WA, :E1, 'Budget review for Eva', 'secretword is only in the instructions'); select task_create(:WA, :E2, 'Budget review for Eli', 'second'); select task_create(:WA, :E1, 'Plain task', 'third');
select task_create(:WA, :E1, 'Many one', 'x'); select task_create(:WA, :E1, 'Many two', 'x'); select task_create(:WA, :E1, 'Many three', 'x');
select task_create(:WD, :E1, 'Budget in the deleted workspace', 'gone');
select sr.as_user('aa000000-0000-0000-0000-00000000000f');
select task_create(:WB, :E1, 'Budget in the lab', 'lab');
reset role;
update workspaces set deleted_at = now() where id = :WD;
-- A malformed membership: a tenant-2 employee listed in a tenant-1 workspace. Every helper ignores such a row, so search must too (as the person, and as someone else's search result).
insert into workspace_members(workspace_id,employee_id,role) values (:WA, 'ea000000-0000-0000-0000-00000000000e', 'employee');

\echo '== a manager'
set role authenticated; select sr.as_user('aa000000-0000-0000-0000-00000000000a');
select sr.val('PASS finds their workspaces by name (Alpha Team, not the deleted one, not another tenant''s)', $q$select string_agg(title, ',' order by title) from search_all('alpha') where kind = 'workspace'$q$, 'Alpha Team');
select sr.val('PASS finds every matching task of a workspace they manage', $q$select count(*)::text from search_all('budget review') where kind = 'task'$q$, '2');
select sr.val('PASS never finds a task of a deleted workspace', $q$select count(*)::text from search_all('deleted workspace') where kind = 'task'$q$, '0');
select sr.val('PASS does not search task instructions', $q$select count(*)::text from search_all('secretword')$q$, '0');
select sr.val('PASS finds a person by email (a collaborator of the workspace they manage)', $q$select count(*)::text from search_all('eli.two') where kind = 'person'$q$, '1');
select sr.val('PASS finds a person by the name they chose', $q$select title from search_all('evangeline') where kind = 'person'$q$, 'Evangeline Q');
select sr.val('PASS ... showing the person''s role in that workspace', $q$select detail from search_all('evangeline') where kind = 'person'$q$, 'employee');
select sr.val('PASS finds a person by a part of the email, matching case-insensitively', $q$select count(*)::text from search_all('EVA.ONE') where kind = 'person'$q$, '1');
select sr.val('PASS does not find people of another tenant', $q$select count(*)::text from search_all('o.eva') where kind = 'person'$q$, '0');
select sr.val('PASS does not find the people of the workspace they do not belong to', $q$select count(*)::text from search_all('n@example') where kind = 'person'$q$, '0');
select sr.val('PASS a task result names its workspace and status', $q$select workspace_name || '/' || detail from search_all('plain task') where kind = 'task'$q$, 'Alpha Team/todo');

\echo '== a collaborator'
select sr.as_user('aa000000-0000-0000-0000-000000000001');
select sr.val('PASS sees only their own tasks: Eva''s budget task, not Eli''s, plus the lab''s', $q$select string_agg(title, ',' order by title) from search_all('budget') where kind = 'task'$q$, 'Budget in the lab,Budget review for Eva');
select sr.val('PASS finds both of their live workspaces', $q$select string_agg(title, ',' order by title) from search_all('alpha') where kind = 'workspace'$q$, 'Alpha Lab,Alpha Team');
select sr.val('PASS does not find the other collaborator', $q$select count(*)::text from search_all('eli.two') where kind = 'person'$q$, '0');
select sr.val('PASS finds the managers of their workspaces', $q$select count(*)::text from search_all('example.test') where kind = 'person' and detail = 'manager'$q$, '2');
select sr.val('PASS finds themselves by name', $q$select count(*)::text from search_all('evangeline') where kind = 'person'$q$, '2');
select sr.as_user('aa000000-0000-0000-0000-000000000002');
select sr.val('PASS the other collaborator sees only Eli''s task', $q$select string_agg(title, ',') from search_all('budget') where kind = 'task'$q$, 'Budget review for Eli');

\echo '== outsiders'
select sr.as_user('aa000000-0000-0000-0000-00000000000d');
select sr.val('PASS a colleague of the tenant in no workspace finds nothing', $q$select count(*)::text from search_all('alpha')$q$, '0');
select sr.val('PASS ... of any kind', $q$select count(*)::text from search_all('example.test')$q$, '0');
select sr.as_user('aa000000-0000-0000-0000-00000000000e');
select sr.val('PASS a member of another tenant finds only their own workspace', $q$select string_agg(title, ',') from search_all('alpha')$q$, 'Alpha Other');
select sr.val('PASS ... and no task of tenant 1', $q$select count(*)::text from search_all('budget')$q$, '0');
reset role;
set role anon;
select sr.denied('PASS anon cannot search', $q$select * from search_all('alpha')$q$);
reset role;

\echo '== input rules'
set role authenticated; select sr.as_user('aa000000-0000-0000-0000-00000000000a');
select sr.denied('PASS one character is refused', $q$select * from search_all('a')$q$);
select sr.denied('PASS a blank query is refused', $q$select * from search_all('   ')$q$);
select sr.denied('PASS a null query is refused', $q$select * from search_all(null)$q$);
select sr.denied('PASS 101 characters are refused', $q$select * from search_all(repeat('a', 101))$q$);
select sr.denied('PASS a limit of 0 is refused', $q$select * from search_all('alpha', 0)$q$);
select sr.denied('PASS a limit of 26 is refused', $q$select * from search_all('alpha', 26)$q$);
select sr.val('PASS wildcards are literal: % % matches nothing', $q$select count(*)::text from search_all('%%')$q$, '0');
select sr.val('PASS ... and so are underscores', $q$select count(*)::text from search_all('__')$q$, '0');
select sr.val('PASS ... and a backslash', $q$select count(*)::text from search_all('\\')$q$, '0');
select sr.val('PASS the limit applies per kind', $q$select count(*)::text from search_all('many', 2) where kind = 'task'$q$, '2');
select sr.val('PASS without hitting the limit all matches are returned', $q$select count(*)::text from search_all('many', 25) where kind = 'task'$q$, '3');
select sr.val('PASS a quote in the text is just text', $q$select count(*)::text from search_all('o''brien"')$q$, '0');
reset role;

\echo '== archived workspaces stay searchable, read only'
update workspaces set archived_at = now() where id = :WA;
set role authenticated; select sr.as_user('aa000000-0000-0000-0000-00000000000a');
select sr.val('PASS an archived workspace is found and says so', $q$select detail from search_all('alpha team') where kind = 'workspace'$q$, 'archived');
reset role;
\echo 'SEARCH TESTS PASSED'
