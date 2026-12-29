-- Task time: the reading of TASK_START / TASK_STOP session events (migration 20261215000000_task_time.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists tt;
grant usage on schema tt to anon, authenticated;
create or replace function tt.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function tt.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function tt.err(q text) returns text language plpgsql as $$ begin execute q; return 'allowed'; exception when others then return sqlerrm; end $$;
create or replace function tt.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function tt.denied(text, text), tt.val(text, text, text), tt.err(text), tt.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A (manager M; employees E1, E2; X is in the tenant but not a member), workspace B. Tenant 2: workspace C (O).
insert into tenants(id,name) values ('18000000-0000-0000-0000-000000000001','T1'),('18000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('28000000-0000-0000-0000-00000000000a','18000000-0000-0000-0000-000000000001','KTA','A'),('28000000-0000-0000-0000-00000000000b','18000000-0000-0000-0000-000000000001','KTB','B'),('28000000-0000-0000-0000-00000000000c','18000000-0000-0000-0000-000000000002','KTC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e8000000-0000-0000-0000-00000000000a','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-00000000000a','m@example.test'),('e8000000-0000-0000-0000-000000000001','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e8000000-0000-0000-0000-000000000002','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-000000000002','e2@example.test'),('e8000000-0000-0000-0000-00000000000d','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e8000000-0000-0000-0000-00000000000e','18000000-0000-0000-0000-000000000002','a8000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-00000000000a','manager'),('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','employee'),('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000002','employee'),
 ('28000000-0000-0000-0000-00000000000b','e8000000-0000-0000-0000-000000000001','employee'),('28000000-0000-0000-0000-00000000000c','e8000000-0000-0000-0000-00000000000e','manager');
insert into devices(id,tenant_id,employee_id,hostname) values ('d8000000-0000-0000-0000-000000000001','18000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-000000000001','d1'),('d8000000-0000-0000-0000-000000000002','18000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-000000000002','d2');
\set WA '''28000000-0000-0000-0000-00000000000a'''
\set E1 '''e8000000-0000-0000-0000-000000000001'''
\set E2 '''e8000000-0000-0000-0000-000000000002'''

\echo '== tasks are published by the manager (existing function), then the assignee works on them'
set role authenticated; select tt.as_user('a8000000-0000-0000-0000-00000000000a');
select task_create(:WA, :E1, 'Task one', 'first'); select task_create(:WA, :E1, 'Task two', 'second'); select task_create(:WA, :E2, 'Task three', 'third');
reset role;
create temp table ids as select (select id from tasks where title='Task one') as t1, (select id from tasks where title='Task two') as t2, (select id from tasks where title='Task three') as t3;
grant select on ids to authenticated;

-- Sessions and events as the agent uploads them (inserted here as the table owner).
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5a800000-0000-0000-0000-000000000001','18000000-0000-0000-0000-000000000001','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','d8000000-0000-0000-0000-000000000001','2026-04-10 08:00+00','2026-04-10 18:00+00'),
 ('5a800000-0000-0000-0000-000000000003','18000000-0000-0000-0000-000000000001','28000000-0000-0000-0000-00000000000b','e8000000-0000-0000-0000-000000000001','d8000000-0000-0000-0000-000000000001','2026-04-10 08:00+00','2026-04-10 18:00+00'),
 ('5a800000-0000-0000-0000-000000000004','18000000-0000-0000-0000-000000000001','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000002','d8000000-0000-0000-0000-000000000002','2026-04-10 08:00+00','2026-04-10 18:00+00');
insert into session_events(session_id,type,reason,at) select '5a800000-0000-0000-0000-000000000001', v.type, v.reason, v.at::timestamptz from ids, lateral (values
 ('CLOCK_IN', null, '2026-04-10 08:00+00'),
 ('TASK_START', t1::text, '2026-04-10 09:00+00'), ('TASK_STOP', t1::text, '2026-04-10 09:30+00'),                                     -- 30 min, stopped by the person
 ('TASK_START', t1::text, '2026-04-10 10:00+00'), ('BREAK_START', 'lunch', '2026-04-10 10:20+00'), ('RESUME', null, '2026-04-10 10:40+00'),   -- 20 min, ended by the break
 ('TASK_START', t1::text, '2026-04-10 11:00+00'), ('TASK_START', t2::text, '2026-04-10 11:10+00'), ('CLOCK_OUT', null, '2026-04-10 12:00+00')) v(type, reason, at);   -- T1 10 min (ended by T2 starting), T2 50 min (ended by clock-out)
-- an event naming task one inside ANOTHER workspace's session, and in ANOTHER employee's session, counts for nobody
insert into session_events(session_id,type,reason,at) select '5a800000-0000-0000-0000-000000000003', v.type, v.reason, v.at::timestamptz from ids, lateral (values ('TASK_START', t1::text, '2026-04-10 13:00+00'), ('TASK_STOP', t1::text, '2026-04-10 14:00+00')) v(type, reason, at);
insert into session_events(session_id,type,reason,at) select '5a800000-0000-0000-0000-000000000004', v.type, v.reason, v.at::timestamptz from ids, lateral (values ('TASK_START', t1::text, '2026-04-10 09:00+00'), ('TASK_STOP', t1::text, '2026-04-10 10:00+00'),
  ('TASK_START', t3::text, '2026-04-10 11:00+00'), ('TASK_STOP', t3::text, '2026-04-10 11:15+00')) v(type, reason, at);

\echo '== the assignee reads the time of their own tasks'
set role authenticated; select tt.as_user('a8000000-0000-0000-0000-000000000001');
select tt.val('PASS task one: 30 + 20 + 10 minutes, three spans, nothing open', $q$select (task_time_summary(t1)->>'total_ms') || '/' || (task_time_summary(t1)->>'span_count') || '/' || (task_time_summary(t1)->>'has_open_span') from ids$q$, '3600000/3/false');
select tt.val('PASS task two: 50 minutes, ended by the clock-out', $q$select task_time_summary(t2)->>'total_ms' from ids$q$, '3000000');
select tt.val('PASS the spans are listed with their start and end', $q$select (task_time_summary(t1)->'spans'->0->>'ms') from ids$q$, '1800000');
select tt.val('PASS events in another workspace''s session and in another employee''s session do not count for task one', $q$select task_time_summary(t1)->>'total_ms' from ids$q$, '3600000');
select tt.denied('PASS the assignee of task three is someone else: refused', $q$select task_time_summary(t3) from ids$q$);
reset role;

\echo '== a span with no end is open and is not counted'
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values ('5a800000-0000-0000-0000-000000000002','18000000-0000-0000-0000-000000000001','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','d8000000-0000-0000-0000-000000000001','2026-04-11 08:00+00');
insert into session_events(session_id,type,reason,at) select '5a800000-0000-0000-0000-000000000002', v.type, v.reason, v.at::timestamptz from ids, lateral (values ('CLOCK_IN', null, '2026-04-11 08:00+00'), ('TASK_START', t1::text, '2026-04-11 09:00+00')) v(type, reason, at);
set role authenticated; select tt.as_user('a8000000-0000-0000-0000-000000000001');
select tt.val('PASS the unfinished span is reported as open', $q$select (task_time_summary(t1)->>'has_open_span') from ids$q$, 'true');
select tt.val('PASS ... and adds nothing to the total', $q$select task_time_summary(t1)->>'total_ms' from ids$q$, '3600000');
reset role;

\echo '== who may read it'
set role authenticated; select tt.as_user('a8000000-0000-0000-0000-00000000000a');
select tt.val('PASS the manager of the workspace reads task one', $q$select task_time_summary(t1)->>'total_ms' from ids$q$, '3600000');
select tt.val('PASS ... and task three (E2): only that employee''s own 15 minutes', $q$select task_time_summary(t3)->>'total_ms' from ids$q$, '900000');
select tt.as_user('a8000000-0000-0000-0000-000000000002');
select tt.denied('PASS a peer in the same workspace cannot read another person''s task time', $q$select task_time_summary(t1) from ids$q$);
select tt.val('PASS ... but reads their own task three', $q$select task_time_summary(t3)->>'total_ms' from ids$q$, '900000');
select tt.as_user('a8000000-0000-0000-0000-00000000000d');
select tt.denied('PASS a same-tenant outsider (not a member) cannot read it', $q$select task_time_summary(t1) from ids$q$);
select tt.as_user('a8000000-0000-0000-0000-00000000000e');
select tt.denied('PASS a manager of another tenant cannot read it', $q$select task_time_summary(t1) from ids$q$);
select tt.val('PASS a missing task id is refused exactly like a forbidden one', $q$select (tt.err('select task_time_summary(''99999999-9999-9999-9999-999999999999'')') = tt.err('select task_time_summary(t1) from ids'))::text$q$, 'true');
select tt.as_user('');
reset role;
set role anon; select tt.as_user('');
select tt.denied('PASS anonymous callers cannot call it', $q$select task_time_summary('99999999-9999-9999-9999-999999999999')$q$);
reset role;
\echo 'task_time_isolation: all checks passed'
