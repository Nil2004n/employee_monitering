-- Classroom-style roles, class code and membership management. Ordinary roles (and anon) for checked statements. Any mismatch aborts.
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

-- T1: WA (owner O, teacher C, students S1 S2), WB (owner X, S1 a TEACHER there), N has no membership, T2: Z.
insert into tenants(id,name) values ('19000000-0000-0000-0000-000000000001','T1'),('19000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('29000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','CA','A'),('29000000-0000-0000-0000-00000000000b','19000000-0000-0000-0000-000000000001','CB','B'),('29000000-0000-0000-0000-00000000000c','19000000-0000-0000-0000-000000000002','CC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e9000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000a','o@example.test'),('e9000000-0000-0000-0000-00000000000c','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000c','c@example.test'),
 ('e9000000-0000-0000-0000-000000000001','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000001','s1@example.test'),('e9000000-0000-0000-0000-000000000002','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000002','s2@example.test'),
 ('e9000000-0000-0000-0000-00000000000d','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000d','x@example.test'),('e9000000-0000-0000-0000-00000000000f','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000f','n@example.test'),
 ('e9000000-0000-0000-0000-00000000000e','19000000-0000-0000-0000-000000000002','a9000000-0000-0000-0000-00000000000e','z@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000a','owner'),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000c','manager'),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000001','employee'),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000002','employee'),
 ('29000000-0000-0000-0000-00000000000b','e9000000-0000-0000-0000-00000000000d','owner'),('29000000-0000-0000-0000-00000000000b','e9000000-0000-0000-0000-000000000001','manager'),('29000000-0000-0000-0000-00000000000c','e9000000-0000-0000-0000-00000000000e','owner');
\set WA '''29000000-0000-0000-0000-00000000000a'''
\set WB '''29000000-0000-0000-0000-00000000000b'''
\set O '''e9000000-0000-0000-0000-00000000000a'''
\set C '''e9000000-0000-0000-0000-00000000000c'''
\set S1 '''e9000000-0000-0000-0000-000000000001'''
\set S2 '''e9000000-0000-0000-0000-000000000002'''
\set N '''e9000000-0000-0000-0000-00000000000f'''
\echo '== privileges'
select t.val('PASS the code table has no client privilege', $q$select count(*)::text from information_schema.role_table_grants where table_name='workspace_join_codes' and grantee in ('anon','authenticated')$q$, '0');
select t.val('PASS anonymous may execute none of the new functions', $q$select count(*)::text from pg_proc p where p.proname in ('hub_join','hub_join_set','hub_join_info','hub_set_role','hub_remove_member','is_workspace_owner') and has_function_privilege('anon', p.oid, 'EXECUTE')$q$, '0');
select t.denied('PASS a second owner of one workspace is impossible', format($q$insert into workspace_members(workspace_id,employee_id,role) values (%L,%L,'owner')$q$, :WA, :C));
select t.denied('PASS an unknown role value is impossible', format($q$update workspace_members set role='admin' where workspace_id=%L and employee_id=%L$q$, :WA, :S1));
set role anon; select t.as_user('');
select t.denied('PASS anonymous cannot join', $q$select hub_join('aaaaaaaaaaaa')$q$); select t.denied('PASS ... nor change a role', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S1)); select t.denied('PASS ... nor remove', format('select hub_remove_member(%L,%L)', :WA, :S1));
reset role;
\echo '== the owner is a teacher for every existing rule'
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000a');
select t.val('PASS the owner is a teacher and the owner', format($q$select is_workspace_manager(%L)::text||'/'||is_workspace_owner(%L)::text$q$, :WA, :WA), 'true/true');
select t.val('PASS the owner sees all 4 members, owner listed first', format($q$select count(*)||'/'||(array_agg(role order by ordinality))[1] from hub_people(%L) with ordinality$q$, :WA), '4/owner');
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c');
select t.val('PASS a co-teacher is a teacher but not the owner', format($q$select is_workspace_manager(%L)::text||'/'||is_workspace_owner(%L)::text$q$, :WA, :WA), 'true/false');
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000002');
select t.val('PASS a student is neither, and sees the 2 teachers and themselves only', format($q$select is_workspace_manager(%L)::text||'/'||is_workspace_owner(%L)::text||'/'||(select count(*) from hub_people(%L))$q$, :WA, :WA, :WA), 'false/false/3');
reset role;
\echo '== the class code'
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000001');
select t.denied('PASS a student cannot read the class code', format('select * from hub_join_info(%L)', :WA)); select t.denied('PASS ... nor turn it on', format('select hub_join_set(%L,true)', :WA));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000e');
select t.denied('PASS another tenant''s owner cannot read this class''s code', format('select * from hub_join_info(%L)', :WA));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000d');
select t.denied('PASS the owner of B cannot read the code of A', format('select * from hub_join_info(%L)', :WA));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c');
select t.val('PASS before anyone creates a code there is none', format('select count(*)::text from hub_join_info(%L)', :WA), '0');
select t.rows('PASS a teacher creates the code, switched OFF', format('select hub_join_set(%L,false)', :WA), 1);
create temp table cd as select (select code from hub_join_info(:WA)) code; grant select on cd to authenticated;
select t.val('PASS the code is 12 lowercase hex characters and disabled', format($q$select (code ~ '^[0-9a-f]{12}$')::text||'/'||(select enabled::text from hub_join_info(%L)) from cd$q$, :WA), 'true/false');
reset role;
\echo '== joining'
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000f');
select t.denied('PASS a disabled code does not work', $q$select hub_join((select code from cd))$q$); select t.denied('PASS a wrong code does not work', $q$select hub_join('000000000000')$q$); select t.denied('PASS an empty code does not work', $q$select hub_join('')$q$); select t.denied('PASS a null code does not work', $q$select hub_join(null)$q$);
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c'); select t.rows('PASS the teacher switches the code ON', format('select hub_join_set(%L,true)', :WA), 1); reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000e');
select t.denied('PASS a member of another tenant cannot join with a valid code', $q$select hub_join((select code from cd))$q$);
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000f');
select t.rows('PASS N joins with the code (upper case and spaces tolerated)', $q$select hub_join('  '||upper((select code from cd))||' ')$q$, 1);
select t.val('PASS N is a student (not a teacher)', format($q$select is_workspace_manager(%L)::text||'/'||(select role from hub_my_workspaces() where workspace_id=%L)$q$, :WA, :WA), 'false/employee');
select t.rows('PASS joining again changes nothing', $q$select hub_join((select code from cd))$q$, 1);
reset role;
select t.val('PASS exactly one membership row exists for N', format($q$select count(*)::text from workspace_members where workspace_id=%L and employee_id=%L$q$, :WA, :N), '1');
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c');
select t.rows('PASS a teacher joining with the code stays a teacher', $q$select hub_join((select code from cd))$q$, 1);
select t.val('PASS ... role unchanged', format($q$select role from hub_my_workspaces() where workspace_id=%L$q$, :WA), 'manager');
create temp table cd2 as select hub_join_set(:WA, true, true) code; grant select on cd2 to authenticated;
select t.val('PASS rotating issues a different code and keeps it enabled', format($q$select ((select code from cd2) <> (select code from cd))::text||'/'||(select enabled::text from hub_join_info(%L))$q$, :WA), 'true/true');
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000002'); select t.denied('PASS the old code no longer works', $q$select hub_join((select code from cd))$q$);
reset role;
\echo '== roles: who can change what'
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000002');
select t.denied('PASS a student cannot promote anyone', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S1)); select t.denied('PASS ... nor themselves', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S2)); select t.denied('PASS ... nor take ownership', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :S2));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000001');
select t.denied('PASS S1, a TEACHER of B but a student of A, cannot promote in A (roles are per workspace)', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S2));
select t.denied('PASS ... nor read A''s code', format('select * from hub_join_info(%L)', :WA)); select t.denied('PASS ... nor remove a student of A', format('select hub_remove_member(%L,%L)', :WA, :S2));
select t.rows('PASS ... but in B, where they are a teacher, they can manage the code', format('select hub_join_set(%L,false)', :WB), 1);
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c');
select t.denied('PASS a teacher cannot make anyone the owner', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :C)); select t.denied('PASS ... nor demote the owner', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :O));
select t.denied('PASS ... nor remove the owner', format('select hub_remove_member(%L,%L)', :WA, :O));
select t.denied('PASS an Admin (teacher) can no longer promote a student', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S2));
reset role; set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000a'); select t.rows('PASS only the Owner promotes a student to teacher', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S2), 1); reset role; set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000c');
select t.denied('PASS a teacher cannot demote another teacher', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :S2));
select t.denied('PASS ... nor remove another teacher', format('select hub_remove_member(%L,%L)', :WA, :S2));
select t.denied('PASS a role outside the three is refused', format($q$select hub_set_role(%L,%L,'admin')$q$, :WA, :S1)); select t.denied('PASS a non-member target is refused', format($q$select hub_set_role(%L,'e9000000-0000-0000-0000-0000000000ff','manager')$q$, :WA));
select t.denied('PASS a person of another tenant cannot be targeted', format($q$select hub_set_role(%L,'e9000000-0000-0000-0000-00000000000e','manager')$q$, :WA));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000d');
select t.denied('PASS the owner of B has no power in A', format($q$select hub_set_role(%L,%L,'manager')$q$, :WA, :S1)); select t.denied('PASS ... nor removal', format('select hub_remove_member(%L,%L)', :WA, :S1));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000a');
select t.rows('PASS the owner demotes a teacher', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :S2), 1);
select t.denied('PASS ownership cannot be set through hub_set_role at all', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :S2));
select t.denied('PASS the owner cannot remove themselves (transfer first)', format('select hub_remove_member(%L,%L)', :WA, :O));
select t.rows('PASS the owner hands ownership to a teacher through the confirmed transfer', format($q$select ws_transfer_ownership(%L,%L,'CA')$q$, :WA, :C), 1);
select t.val('PASS the roles swapped: C owns, O is a teacher, exactly one owner', format($q$select string_agg(role||':'||(employee_id=%L)::text, ',' order by role) from hub_people(%L) where role in ('owner','manager')$q$, :C, :WA), 'manager:false,owner:true');
select t.val('PASS O is now only a teacher', format('select is_workspace_owner(%L)::text', :WA), 'false');
select t.denied('PASS the former owner cannot take ownership back', format($q$select hub_set_role(%L,%L,'owner')$q$, :WA, :O));
select t.denied('PASS ... nor demote the new owner', format($q$select hub_set_role(%L,%L,'employee')$q$, :WA, :C));
reset role;
\echo '== leaving and removing'
set role authenticated; select t.as_user('a9000000-0000-0000-0000-000000000002');
select t.denied('PASS a student cannot remove another student', format('select hub_remove_member(%L,%L)', :WA, :S1)); select t.denied('PASS ... nor a teacher', format('select hub_remove_member(%L,%L)', :WA, :O));
select t.rows('PASS a student can leave', format('select hub_remove_member(%L,%L)', :WA, :S2), 1);
select t.denied('PASS after leaving there is no access', format('select * from hub_people(%L)', :WA));
reset role;
set role authenticated; select t.as_user('a9000000-0000-0000-0000-00000000000a');
select t.rows('PASS a teacher removes a student', format('select hub_remove_member(%L,%L)', :WA, :N), 1);
select t.denied('PASS ... but not the owner', format('select hub_remove_member(%L,%L)', :WA, :C));
select t.rows('PASS a co-teacher may leave', format('select hub_remove_member(%L,%L)', :WA, :O), 1);
reset role;
select t.val('PASS the workspace still has exactly its owner and S1', format($q$select string_agg(role, ',' order by role) from workspace_members where workspace_id=%L$q$, :WA), 'employee,owner');
select t.val('PASS the other workspace was not touched', format($q$select string_agg(role, ',' order by role) from workspace_members where workspace_id=%L$q$, :WB), 'manager,owner');
\echo 'classroom isolation: done'
