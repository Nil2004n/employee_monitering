-- Task priority/estimate, task search and sorting, workspace description/icon/colour/target date, task time per task and person
-- (migration 20261216000000_task_fields_workspace_profile.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists tf;
grant usage on schema tf to anon, authenticated;
create or replace function tf.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value or not_null_violation then raise notice '%', label; end $$;
create or replace function tf.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function tf.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function tf.denied(text, text), tf.val(text, text, text), tf.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A. Owner O; Admin M (monitoring on); Admin N (monitoring OFF); employees E1, E2; X is in the tenant but not a member. Tenant 2: workspace C (OT, confirmed account).
insert into tenants(id,name) values ('19000000-0000-0000-0000-000000000001','T1'),('19000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('29000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','FA','A'),('29000000-0000-0000-0000-00000000000c','19000000-0000-0000-0000-000000000002','FC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e9000000-0000-0000-0000-00000000000a','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000a','o@example.test'),('e9000000-0000-0000-0000-00000000000b','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000b','m@example.test'),
 ('e9000000-0000-0000-0000-00000000000f','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000f','n@example.test'),('e9000000-0000-0000-0000-000000000001','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e9000000-0000-0000-0000-000000000002','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-000000000002','e2@example.test'),('e9000000-0000-0000-0000-00000000000d','19000000-0000-0000-0000-000000000001','a9000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e9000000-0000-0000-0000-00000000000e','19000000-0000-0000-0000-000000000002','a9000000-0000-0000-0000-00000000000e','ot@example.test');
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000a','owner',null),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000b','manager',true),
 ('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-00000000000f','manager',false),('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000001','employee',null),
 ('29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000002','employee',null),('29000000-0000-0000-0000-00000000000c','e9000000-0000-0000-0000-00000000000e','owner',null);
insert into auth.users(id,email,email_confirmed_at) values ('a9000000-0000-0000-0000-0000000000c1','creator@example.test',now()) on conflict do nothing;
insert into devices(id,tenant_id,employee_id,hostname) values ('d9000000-0000-0000-0000-000000000001','19000000-0000-0000-0000-000000000001','e9000000-0000-0000-0000-000000000001','d1'),('d9000000-0000-0000-0000-000000000002','19000000-0000-0000-0000-000000000001','e9000000-0000-0000-0000-000000000002','d2');
\set WA '''29000000-0000-0000-0000-00000000000a'''
\set E1 '''e9000000-0000-0000-0000-000000000001'''
\set E2 '''e9000000-0000-0000-0000-000000000002'''

\echo '== task priority and estimated hours'
set role authenticated; select tf.as_user('a9000000-0000-0000-0000-00000000000a');
select task_create(:WA, :E1, 'Alpha plan', 'write the plan', now() + interval '10 days');                                   -- defaults: medium, no estimate
select task_create(:WA, :E1, 'Beta 100% done', 'check the totals', now() + interval '3 days', 'urgent', 2.5);
select task_create(:WA, :E1, 'Gamma_under', 'the needle is in here', null, 'low', 0.25);
select task_create(:WA, :E2, 'Delta peer task', 'for E2 only', now() + interval '20 days', 'high');
select task_create(:WA, :E1, 'Epsilon max', 'long one', null, 'medium', 1000);
select tf.val('PASS a task without a priority is medium with no estimate', $q$select priority || '/' || coalesce(estimated_hours::text, 'none') from task_list('29000000-0000-0000-0000-00000000000a') where title = 'Alpha plan'$q$, 'medium/none');
select tf.val('PASS priority and estimate are stored as given', $q$select priority || '/' || estimated_hours::text from task_list('29000000-0000-0000-0000-00000000000a') where title = 'Beta 100% done'$q$, 'urgent/2.50');
select tf.val('PASS the largest estimate (1000) is accepted', $q$select estimated_hours::text from task_list('29000000-0000-0000-0000-00000000000a') where title = 'Epsilon max'$q$, '1000.00');
select tf.denied('PASS an unknown priority is refused', format($q$select task_create(%L,%L,'t','i',null,'critical')$q$, :WA, :E1));
select tf.denied('PASS a null priority is refused', format($q$select task_create(%L,%L,'t','i',null,null)$q$, :WA, :E1));
select tf.denied('PASS an estimate of 0 is refused', format($q$select task_create(%L,%L,'t','i',null,'low',0)$q$, :WA, :E1));
select tf.denied('PASS a negative estimate is refused', format($q$select task_create(%L,%L,'t','i',null,'low',-1)$q$, :WA, :E1));
select tf.denied('PASS an estimate above 1000 is refused', format($q$select task_create(%L,%L,'t','i',null,'low',1000.01)$q$, :WA, :E1));
select tf.denied('PASS an estimate with three decimals is refused (never silently rounded)', format($q$select task_create(%L,%L,'t','i',null,'low',2.555)$q$, :WA, :E1));
select tf.val('PASS the detail carries priority and estimate', $q$select task_detail((select task_id from task_list('29000000-0000-0000-0000-00000000000a') where title = 'Beta 100% done'))->>'priority' || '/' || (task_detail((select task_id from task_list('29000000-0000-0000-0000-00000000000a') where title = 'Beta 100% done'))->>'estimated_hours')$q$, 'urgent/2.50');
select tf.as_user('a9000000-0000-0000-0000-000000000001');
select tf.denied('PASS an employee cannot publish a task, whatever its priority', format($q$select task_create(%L,%L,'t','i',null,'urgent')$q$, :WA, :E2));
reset role;
select tf.denied('PASS priority and estimate are fixed once published (table owner update refused by the guard)', $q$update tasks set priority = 'low' where title = 'Alpha plan'$q$);
select tf.denied('PASS ... estimate too', $q$update tasks set estimated_hours = 9 where title = 'Alpha plan'$q$);

\echo '== task search and sorting'
set role authenticated; select tf.as_user('a9000000-0000-0000-0000-00000000000a');
select tf.val('PASS search ignores case', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, 'ALPHA')$q$, 'Alpha plan');
select tf.val('PASS search looks in the instructions too', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, 'needle')$q$, 'Gamma_under');
select tf.val('PASS a % in the search is an ordinary character (matches only the title that has one)', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, '%')$q$, 'Beta 100% done');
select tf.val('PASS an _ in the search is an ordinary character', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, '_')$q$, 'Gamma_under');
select tf.val('PASS a backslash in the search is an ordinary character and breaks nothing', $q$select count(*)::text from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, '\')$q$, '0');
select tf.val('PASS no match gives no rows', $q$select count(*)::text from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, 'zzzz')$q$, '0');
select tf.val('PASS spaces around the search are ignored; an empty search means no search', $q$select count(*)::text from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, '   ')$q$, '5');
select tf.denied('PASS a search over 100 characters is refused', format($q$select * from task_list(%L, null, null, 25, null, repeat('x', 101))$q$, :WA));
select tf.val('PASS sort by priority: urgent, high, medium, medium, low', $q$select string_agg(priority, ',' order by ord) from (select priority, row_number() over () ord from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'priority')) s$q$, 'urgent,high,medium,medium,low');
select tf.val('PASS sort by deadline: soonest first, no deadline last', $q$select (array_agg(title))[1] || '|' || (array_agg(title))[2] from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'deadline')$q$, 'Beta 100% done|Alpha plan');
select tf.val('PASS ... and the tasks without a deadline come after those with one', $q$select count(*)::text from (select deadline, row_number() over () r from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'deadline')) s where deadline is null and r <= 3$q$, '0');
select tf.val('PASS sort by title is alphabetical', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'title')$q$, 'Alpha plan,Beta 100% done,Delta peer task,Epsilon max,Gamma_under');
select tf.val('PASS newest first is the default and oldest reverses it', $q$select ((select (array_agg(title))[1] from task_list('29000000-0000-0000-0000-00000000000a')) <> (select (array_agg(title))[1] from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'oldest')))::text$q$, 'true');
select tf.val('PASS an offset pages any order (second page of the title sort, 2 per page)', $q$select string_agg(title, ',') from task_list('29000000-0000-0000-0000-00000000000a', null, null, 2, null, null, 'title', 2)$q$, 'Delta peer task,Epsilon max');
select tf.denied('PASS an unknown sort is refused', format($q$select * from task_list(%L, null, null, 25, null, null, 'random')$q$, :WA));
select tf.denied('PASS paging by date with a different sort is refused', format($q$select * from task_list(%L, null, null, 25, now(), null, 'title')$q$, :WA));
select tf.denied('PASS a negative offset is refused', format($q$select * from task_list(%L, null, null, 25, null, null, 'title', -1)$q$, :WA));
select tf.denied('PASS an offset above 10000 is refused', format($q$select * from task_list(%L, null, null, 25, null, null, 'title', 10001)$q$, :WA));
select tf.as_user('a9000000-0000-0000-0000-000000000001');
select tf.val('PASS an employee searches only their own tasks (E2''s task is never found)', $q$select count(*)::text from task_list('29000000-0000-0000-0000-00000000000a', null, null, 25, null, 'Delta')$q$, '0');
select tf.val('PASS ... and sees their own four', $q$select count(*)::text from task_list('29000000-0000-0000-0000-00000000000a')$q$, '4');
select tf.as_user('a9000000-0000-0000-0000-00000000000d');
select tf.denied('PASS a same-tenant outsider cannot list or search', format($q$select * from task_list(%L, null, null, 25, null, 'plan')$q$, :WA));
reset role;

\echo '== workspace description, icon, colour and target date'
select tf.val('PASS existing workspaces are unchanged: no description, icon, colour or date', $q$select concat_ws('/', description, icon, color, target_date::text) from workspaces where id = '29000000-0000-0000-0000-00000000000a'$q$, '');
set role authenticated; select tf.as_user('a9000000-0000-0000-0000-0000000000c1');
select tf.denied('PASS an unknown icon is refused at creation', $q$select ws_create('Prof WS','prof-ws-1', 'd', 'skull')$q$);
select tf.denied('PASS a bad colour is refused', $q$select ws_create('Prof WS','prof-ws-2', 'd', 'rocket', 'red')$q$);
select tf.denied('PASS a colour with markup is refused', $q$select ws_create('Prof WS','prof-ws-3', 'd', 'rocket', '#12345"><x')$q$);
select tf.denied('PASS a description over 500 characters is refused', $q$select ws_create('Prof WS','prof-ws-4', repeat('d', 501))$q$);
select tf.denied('PASS a target date out of range is refused', $q$select ws_create('Prof WS','prof-ws-5', 'd', 'rocket', '#aabbcc', date '1999-12-31')$q$);
select ws_create('Prof WS', 'prof-ws-6', '  Build the thing <b>fast</b>  ', 'rocket', '#AABBCC', date '2027-03-01') id \gset
select tf.val('PASS a workspace is created with all four fields (colour lower-cased, description trimmed, markup stored as text)', format($q$select concat_ws('|', description, icon, color, target_date::text) from public.workspaces where id = %L$q$, :'id'), 'Build the thing <b>fast</b>|rocket|#aabbcc|2027-03-01');
select tf.val('PASS creating with only a name and an identifier still works', $q$select (ws_create('Plain WS','plain-ws-1') is not null)::text$q$, 'true');
select tf.val('PASS ws_settings returns the fields to a member', format($q$select concat_ws('|', ws_settings(%L)->>'icon', ws_settings(%L)->>'color', ws_settings(%L)->>'target_date', ws_settings(%L)->>'description')$q$, :'id', :'id', :'id', :'id'), 'rocket|#aabbcc|2027-03-01|Build the thing <b>fast</b>');
select tf.val('PASS hub_my_workspaces returns them for the list', format($q$select concat_ws('|', icon, color) from hub_my_workspaces() where workspace_id = %L$q$, :'id'), 'rocket|#aabbcc');
select ws_profile_update(:'id', 'New text', 'book', '#112233', date '2028-01-31');
select tf.val('PASS the Owner replaces all four fields', format($q$select concat_ws('|', icon, color, target_date::text, description) from hub_my_workspaces() where workspace_id = %L$q$, :'id'), 'book|#112233|2028-01-31|New text');
select ws_profile_update(:'id', null, null, null, null);
select tf.val('PASS null clears every field', format($q$select concat_ws('|', icon, color, target_date::text, description) from hub_my_workspaces() where workspace_id = %L$q$, :'id'), '');
select tf.denied('PASS a bad value in an update is refused and changes nothing', format($q$select ws_profile_update(%L, 'x', 'nope', null, null)$q$, :'id'));
select tf.as_user('a9000000-0000-0000-0000-00000000000b');
select ws_profile_update(:WA, 'Set by an Admin', 'flag', '#0a0b0c', date '2027-06-30');
select tf.val('PASS an Admin may change them (the same people who change the name)', $q$select ws_settings('29000000-0000-0000-0000-00000000000a')->>'description'$q$, 'Set by an Admin');
select tf.as_user('a9000000-0000-0000-0000-000000000001');
select tf.denied('PASS a Collaborator may not', $q$select ws_profile_update('29000000-0000-0000-0000-00000000000a', 'hacked', 'flag', '#000000', null)$q$);
select tf.val('PASS ... but sees the fields of their workspace', $q$select ws_settings('29000000-0000-0000-0000-00000000000a')->>'icon'$q$, 'flag');
select tf.as_user('a9000000-0000-0000-0000-00000000000d');
select tf.denied('PASS a same-tenant outsider cannot read or change them', $q$select ws_profile_update('29000000-0000-0000-0000-00000000000a', 'x', null, null, null)$q$);
select tf.denied('PASS ... nor read the settings', $q$select ws_settings('29000000-0000-0000-0000-00000000000a')$q$);
select tf.as_user('a9000000-0000-0000-0000-00000000000e');
select tf.denied('PASS a manager of another tenant cannot change them', $q$select ws_profile_update('29000000-0000-0000-0000-00000000000a', 'x', null, null, null)$q$);
select tf.val('PASS ... and their own list does not include this workspace', $q$select count(*)::text from hub_my_workspaces() where workspace_id = '29000000-0000-0000-0000-00000000000a'$q$, '0');
select tf.as_user(''); reset role;
set role anon; select tf.as_user('');
select tf.denied('PASS anonymous callers cannot call any of the new functions', $q$select ws_profile_update('29000000-0000-0000-0000-00000000000a','x',null,null,null)$q$);
select tf.denied('PASS ... task_time_report', $q$select * from task_time_report('29000000-0000-0000-0000-00000000000a')$q$);
reset role;

\echo '== task time per task and person'
create temp table ids as select (select id from tasks where title='Alpha plan') as alpha, (select id from tasks where title='Beta 100% done') as beta, (select id from tasks where title='Delta peer task') as delta; grant select on ids to authenticated;
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5a900000-0000-0000-0000-000000000001','19000000-0000-0000-0000-000000000001','29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000001','d9000000-0000-0000-0000-000000000001','2026-05-04 08:00+00','2026-05-04 18:00+00'),
 ('5a900000-0000-0000-0000-000000000002','19000000-0000-0000-0000-000000000001','29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000001','d9000000-0000-0000-0000-000000000001','2026-05-05 08:00+00',null),
 ('5a900000-0000-0000-0000-000000000003','19000000-0000-0000-0000-000000000001','29000000-0000-0000-0000-00000000000a','e9000000-0000-0000-0000-000000000002','d9000000-0000-0000-0000-000000000002','2026-05-04 08:00+00','2026-05-04 18:00+00');
-- E1, 4 May: alpha 09:00-09:30 (stopped), beta 10:00-11:00 (ended by the break), alpha 11:30-12:00 (ended by beta starting) beta 12:00-12:45 (clock-out); 5 May: alpha started 09:00, never ended (open)
insert into session_events(session_id,type,reason,at) select '5a900000-0000-0000-0000-000000000001', v.type, v.reason, v.at::timestamptz from ids, lateral (values
 ('CLOCK_IN',null,'2026-05-04 08:00+00'),('TASK_START',alpha::text,'2026-05-04 09:00+00'),('TASK_STOP',alpha::text,'2026-05-04 09:30+00'),('TASK_START',beta::text,'2026-05-04 10:00+00'),('BREAK_START','tea','2026-05-04 11:00+00'),
 ('RESUME',null,'2026-05-04 11:15+00'),('TASK_START',alpha::text,'2026-05-04 11:30+00'),('TASK_START',beta::text,'2026-05-04 12:00+00'),('CLOCK_OUT',null,'2026-05-04 12:45+00')) v(type,reason,at);
insert into session_events(session_id,type,reason,at) select '5a900000-0000-0000-0000-000000000002', v.type, v.reason, v.at::timestamptz from ids, lateral (values ('CLOCK_IN',null,'2026-05-05 08:00+00'),('TASK_START',alpha::text,'2026-05-05 09:00+00')) v(type,reason,at);
-- E2 worked on delta (15 min) and ALSO has an event naming E1's alpha task (it must count for nobody)
insert into session_events(session_id,type,reason,at) select '5a900000-0000-0000-0000-000000000003', v.type, v.reason, v.at::timestamptz from ids, lateral (values
 ('TASK_START',delta::text,'2026-05-04 09:00+00'),('TASK_STOP',delta::text,'2026-05-04 09:15+00'),('TASK_START',alpha::text,'2026-05-04 10:00+00'),('TASK_STOP',alpha::text,'2026-05-04 11:00+00')) v(type,reason,at);

set role authenticated; select tf.as_user('a9000000-0000-0000-0000-000000000001');
select tf.val('PASS E1 sees their own tasks: alpha 30+30 minutes (3600000 ms), beta 60+45 minutes (6300000 ms)', $q$select string_agg(title || '=' || total_ms, ',' order by title) from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, 'Alpha plan=3600000,Beta 100% done=6300000');
select tf.val('PASS the span counts are two each', $q$select string_agg(span_count::text, ',' order by title) from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, '2,2');
select tf.val('PASS the unfinished alpha span of 5 May is flagged open and not counted', $q$select has_open_span::text from task_time_report('29000000-0000-0000-0000-00000000000a') where title = 'Alpha plan'$q$, 'true');
select tf.val('PASS ... and beta has none', $q$select has_open_span::text from task_time_report('29000000-0000-0000-0000-00000000000a') where title = 'Beta 100% done'$q$, 'false');
select tf.val('PASS the report agrees with task_time_summary for the same task', $q$select ((select total_ms from task_time_report('29000000-0000-0000-0000-00000000000a') where title = 'Beta 100% done') = (select (task_time_summary(beta)->>'total_ms')::bigint from ids))::text$q$, 'true');
select tf.val('PASS ... and for alpha', $q$select ((select total_ms from task_time_report('29000000-0000-0000-0000-00000000000a') where title = 'Alpha plan') = (select (task_time_summary(alpha)->>'total_ms')::bigint from ids))::text$q$, 'true');
select tf.val('PASS E2''s event naming E1''s alpha task counts for nobody', $q$select count(*)::text from task_time_report('29000000-0000-0000-0000-00000000000a') where employee_email = 'e2@example.test'$q$, '0');
select tf.val('PASS filtering by task returns that task only', $q$select string_agg(title, ',') from task_time_report('29000000-0000-0000-0000-00000000000a', null, (select beta from ids))$q$, 'Beta 100% done');
select tf.val('PASS a range clips the spans (4 May 09:15 to 10:30: 15 min of alpha and 30 min of beta)', $q$select string_agg(title || '=' || total_ms, ',' order by title) from task_time_report('29000000-0000-0000-0000-00000000000a', null, null, '2026-05-04 09:15+00', '2026-05-04 10:30+00')$q$, 'Alpha plan=900000,Beta 100% done=1800000');
select tf.val('PASS a range with no work gives nothing', $q$select count(*)::text from task_time_report('29000000-0000-0000-0000-00000000000a', null, null, '2026-06-01 00:00+00', '2026-06-02 00:00+00')$q$, '0');
select tf.denied('PASS a backwards range is refused', format($q$select * from task_time_report(%L, null, null, '2026-05-05 00:00+00', '2026-05-04 00:00+00')$q$, :WA));
select tf.denied('PASS a range over 366 days is refused', format($q$select * from task_time_report(%L, null, null, '2025-01-01 00:00+00', '2026-05-04 00:00+00')$q$, :WA));
select tf.denied('PASS E1 cannot ask for E2''s records', format($q$select * from task_time_report(%L, %L)$q$, :WA, :E2));
select tf.as_user('a9000000-0000-0000-0000-000000000002');
select tf.val('PASS E2 sees only their own task time (delta, 15 minutes)', $q$select string_agg(title || '=' || total_ms, ',') from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, 'Delta peer task=900000');
select tf.as_user('a9000000-0000-0000-0000-00000000000a');
select tf.val('PASS the Owner (monitoring on) sees every member''s task time', $q$select count(*)::text from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, '3');
select tf.val('PASS ... or one person''s', format($q$select count(*)::text from task_time_report(%L, %L)$q$, :WA, :E2), '1');
select tf.as_user('a9000000-0000-0000-0000-00000000000b');
select tf.val('PASS an Admin with monitoring access sees every member''s task time', $q$select count(*)::text from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, '3');
select tf.as_user('a9000000-0000-0000-0000-00000000000f');
select tf.val('PASS an Admin WITHOUT monitoring access sees only their own (none): administration is not a monitoring right', $q$select count(*)::text from task_time_report('29000000-0000-0000-0000-00000000000a')$q$, '0');
select tf.denied('PASS ... and cannot ask for a member''s records', format($q$select * from task_time_report(%L, %L)$q$, :WA, :E1));
select tf.as_user('a9000000-0000-0000-0000-00000000000d');
select tf.denied('PASS a same-tenant outsider is refused', $q$select * from task_time_report('29000000-0000-0000-0000-00000000000a')$q$);
select tf.as_user('a9000000-0000-0000-0000-00000000000e');
select tf.denied('PASS a manager of another tenant is refused', $q$select * from task_time_report('29000000-0000-0000-0000-00000000000a')$q$);
reset role;
select tf.denied('PASS the internal span function is not callable by clients', $q$set local role authenticated; select * from task_spans('29000000-0000-0000-0000-00000000000a', null, null, null)$q$);
\echo 'task_fields_isolation: all checks passed'
