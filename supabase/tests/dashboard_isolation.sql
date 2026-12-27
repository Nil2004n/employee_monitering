-- Dashboard summary, cross-workspace lists and the task completion date (migration 20261222000000_dashboard_overview.sql). Ordinary roles only for checked calls.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists db;
grant usage on schema db to anon, authenticated;
create or replace function db.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function db.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function db.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function db.denied(text, text), db.val(text, text, text), db.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A "Alpha" (Owner M, Admin D, Collaborators E1 and E2), B "Beta" (Admin N, Collaborator E1). X is in the tenant but in no workspace. Tenant 2: workspace C (O).
insert into tenants(id,name) values ('1d000000-0000-0000-0000-000000000001','T1'),('1d000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2d000000-0000-0000-0000-00000000000a','1d000000-0000-0000-0000-000000000001','DA','Alpha'),('2d000000-0000-0000-0000-00000000000b','1d000000-0000-0000-0000-000000000001','DB','Beta'),
  ('2d000000-0000-0000-0000-00000000000c','1d000000-0000-0000-0000-000000000002','DC','Gamma');
insert into employees(id,tenant_id,auth_user_id,email,display_name) values
 ('ed000000-0000-0000-0000-00000000000a','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-00000000000a','m@example.test','Mona Owner'),
 ('ed000000-0000-0000-0000-00000000000b','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-00000000000b','d@example.test',null),
 ('ed000000-0000-0000-0000-00000000000f','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-00000000000f','n@example.test',null),
 ('ed000000-0000-0000-0000-000000000001','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-000000000001','e1@example.test',null),
 ('ed000000-0000-0000-0000-000000000002','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-000000000002','e2@example.test',null),
 ('ed000000-0000-0000-0000-00000000000d','1d000000-0000-0000-0000-000000000001','ad000000-0000-0000-0000-00000000000d','x@example.test',null),
 ('ed000000-0000-0000-0000-00000000000e','1d000000-0000-0000-0000-000000000002','ad000000-0000-0000-0000-00000000000e','o@example.test',null);
insert into workspace_members(workspace_id,employee_id,role) values
 ('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-00000000000a','owner'),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-00000000000b','manager'),
 ('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000001','employee'),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000002','employee'),
 ('2d000000-0000-0000-0000-00000000000b','ed000000-0000-0000-0000-00000000000f','manager'),('2d000000-0000-0000-0000-00000000000b','ed000000-0000-0000-0000-000000000001','employee'),
 ('2d000000-0000-0000-0000-00000000000c','ed000000-0000-0000-0000-00000000000e','owner');
\set WA '''2d000000-0000-0000-0000-00000000000a'''
\set WB '''2d000000-0000-0000-0000-00000000000b'''
\set WC '''2d000000-0000-0000-0000-00000000000c'''
\set E1 '''ed000000-0000-0000-0000-000000000001'''
\set E2 '''ed000000-0000-0000-0000-000000000002'''
\set EM '''ed000000-0000-0000-0000-00000000000a'''
\set EN '''ed000000-0000-0000-0000-00000000000f'''

-- Tasks are inserted directly (a past deadline cannot be published): each with its assignee row, as task_create makes it.
insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,state,deadline,status,priority) values
 ('7d000000-0000-0000-0000-0000000000a1',:WA,:E1,:EM,'Alpha overdue','plain words','assigned', now() - interval '1 day', 'todo', 'high'),
 ('7d000000-0000-0000-0000-0000000000a2',:WA,:E1,:EM,'Alpha due today','mentions needle here','assigned', date_trunc('day', now()) + interval '23 hours 59 minutes', 'in_progress', 'medium'),
 ('7d000000-0000-0000-0000-0000000000a3',:WA,:E1,:EM,'Alpha done now','x','accepted', null, 'completed', 'low'),
 ('7d000000-0000-0000-0000-0000000000a4',:WA,:E1,:EM,'Alpha done last month','x','accepted', null, 'completed', 'low'),
 ('7d000000-0000-0000-0000-0000000000a5',:WA,:E2,:EM,'Alpha for Eli','x','assigned', null, 'todo', 'medium'),
 ('7d000000-0000-0000-0000-0000000000a6',:WA,:E1,:EM,'Alpha next week','x','assigned', now() + interval '3 days', 'todo', 'low'),
 ('7d000000-0000-0000-0000-0000000000b1',:WB,:E1,:EN,'Beta in review','x','submitted', null, 'in_review', 'medium');
insert into task_assignees(task_id,employee_id) select id, assignee_employee_id from tasks;
update tasks set completed_at = date_trunc('month', now()) - interval '1 month' + interval '5 days' where id = '7d000000-0000-0000-0000-0000000000a4';
insert into devices(id,tenant_id,employee_id,hostname) values ('dd000000-0000-0000-0000-000000000001','1d000000-0000-0000-0000-000000000001',:E1,'d1');
-- E1 worked 2 hours in Alpha and 1 hour in Beta, two days ago (UTC noon: the same day in the workspace's time zone, which defaults to UTC)
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5d000000-0000-0000-0000-000000000001','1d000000-0000-0000-0000-000000000001',:WA,:E1,'dd000000-0000-0000-0000-000000000001', date_trunc('day', now()) - interval '2 days' + interval '10 hours', date_trunc('day', now()) - interval '2 days' + interval '12 hours'),
 ('5d000000-0000-0000-0000-000000000002','1d000000-0000-0000-0000-000000000001',:WB,:E1,'dd000000-0000-0000-0000-000000000001', date_trunc('day', now()) - interval '2 days' + interval '13 hours', date_trunc('day', now()) - interval '2 days' + interval '14 hours');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5d000000-0000-0000-0000-000000000003','1d000000-0000-0000-0000-000000000001',:WA,:E1,'dd000000-0000-0000-0000-000000000001', date_trunc('month', now()) - interval '1 day' + interval '8 hours', date_trunc('month', now()) - interval '1 day' + interval '9 hours');
insert into session_events(session_id,type,at) select s.id, v.t, case v.t when 'CLOCK_IN' then s.clock_in_at else s.clock_out_at end from work_sessions s cross join (values ('CLOCK_IN'),('CLOCK_OUT')) v(t);

\echo '== the completion date'
select db.val('PASS a task inserted as completed gets a completion date', $q$select (completed_at is not null)::text from tasks where id = '7d000000-0000-0000-0000-0000000000a3'$q$, 'true');
select db.val('PASS a task that is not completed has none', $q$select count(*)::text from tasks where status <> 'completed' and completed_at is not null$q$, '0');
set role authenticated; select db.as_user('ad000000-0000-0000-0000-00000000000a');
select task_set_status('7d000000-0000-0000-0000-0000000000a5', 'completed', 'done early');
reset role;
select db.val('PASS an Owner completing a task records the time', $q$select (abs(extract(epoch from now() - completed_at)) < 60)::text from tasks where id = '7d000000-0000-0000-0000-0000000000a5'$q$, 'true');
set role authenticated; select db.as_user('ad000000-0000-0000-0000-00000000000a'); select task_set_status('7d000000-0000-0000-0000-0000000000a5', 'on_hold', 'reopened'); reset role;
select db.val('PASS moving it out of Completed clears the date', $q$select (completed_at is null)::text from tasks where id = '7d000000-0000-0000-0000-0000000000a5'$q$, 'true');
set role authenticated; select db.as_user('ad000000-0000-0000-0000-00000000000a'); select task_set_status('7d000000-0000-0000-0000-0000000000a5', 'todo'); reset role;
select db.val('PASS an earlier completion date is not touched by unrelated updates', $q$select (completed_at < date_trunc('month', now())) ::text from tasks where id = '7d000000-0000-0000-0000-0000000000a4'$q$, 'true');
select db.denied('PASS a client cannot write the column', $q$set role authenticated; update tasks set completed_at = now()$q$);
reset role;

\echo '== dash_overview: the person''s own figures'
set role authenticated; select db.as_user('ad000000-0000-0000-0000-000000000001');
select db.val('PASS Eli One sees his two workspaces', $q$select jsonb_array_length(dash_overview()->'workspaces')::text$q$, '2');
select db.val('PASS Alpha: five tasks of his, three open, one overdue, one due today', $q$select (w->'counts'->>'total') || '/' || (w->'counts'->>'open') || '/' || (w->'counts'->>'overdue') || '/' || (w->'counts'->>'due_today') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '5/3/1/1');
select db.val('PASS ... one completed this month and one last month', $q$select (w->'counts'->>'completed_this_month') || '/' || (w->'counts'->>'completed_last_month') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '1/1');
select db.val('PASS ... by status', $q$select ((w->'counts'->'by_status') = '{"todo": 2, "on_hold": 0, "in_review": 0, "completed": 2, "in_progress": 1}'::jsonb)::text from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, 'true');
select db.val('PASS Beta: one task, in review, none overdue', $q$select (w->'counts'->>'total') || '/' || (w->'counts'->>'open') || '/' || (w->'counts'->>'overdue') || '/' || (w->'counts'->'by_status'->>'in_review') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Beta'$q$, '1/1/0/1');
select db.val('PASS the other collaborator''s task is not counted (Alpha total stays 5)', $q$select (w->'counts'->>'total') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '5');
select db.val('PASS his role and zone are reported', $q$select (w->>'role') || '/' || (w->>'timezone') || '/' || (w->>'is_manager') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, 'employee/UTC/false');
select db.val('PASS six months by default, oldest first, ending in this month', $q$select jsonb_array_length(w->'monthly')::text || '/' || (w->'monthly'->5->>'month') = jsonb_array_length(w->'monthly')::text || '/' || to_char(now(), 'YYYY-MM') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, 'true');
select db.val('PASS tasks created this month', $q$select (w->'monthly'->5->>'created') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '5');
select db.val('PASS tasks completed this month and last month', $q$select (w->'monthly'->5->>'completed') || '/' || (w->'monthly'->4->>'completed') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '1/1');
select db.val('PASS tracked time over the months adds up to the three hours he worked in Alpha (two, and one on the last day of last month)', $q$select (select sum((m->>'tracked_ms')::bigint) from jsonb_array_elements(w->'monthly') m)::text from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '10800000');
select db.val('PASS ... and one hour in Beta', $q$select (select sum((m->>'tracked_ms')::bigint) from jsonb_array_elements(w->'monthly') m)::text from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Beta'$q$, '3600000');
select db.val('PASS the day list adds up to the same three hours', $q$select (select sum((d->>'ms')::bigint) from jsonb_array_elements(w->'days') d)::text from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '10800000');
select db.val('PASS twelve months can be asked for', $q$select jsonb_array_length(w->'monthly')::text from jsonb_array_elements(dash_overview(12)->'workspaces') w where w->>'name' = 'Alpha'$q$, '12');
select db.denied('PASS zero months is refused', $q$select dash_overview(0)$q$);
select db.denied('PASS thirteen months is refused', $q$select dash_overview(13)$q$);
select db.as_user('ad000000-0000-0000-0000-00000000000a');
select db.val('PASS the Owner''s dashboard is personal: no task is assigned to her, no time is tracked', $q$select (w->'counts'->>'total') || '/' || (w->>'is_manager') || '/' || (select coalesce(sum((m->>'tracked_ms')::bigint), 0) from jsonb_array_elements(w->'monthly') m) from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Alpha'$q$, '0/true/0');
select db.val('PASS ... and sees only her own workspace', $q$select jsonb_array_length(dash_overview()->'workspaces')::text$q$, '1');
select db.as_user('ad000000-0000-0000-0000-000000000002');
select db.val('PASS the other collaborator sees only his one task, in one workspace', $q$select jsonb_array_length(dash_overview()->'workspaces')::text || '/' || (dash_overview()->'workspaces'->0->'counts'->>'total')$q$, '1/1');
select db.val('PASS ... with none of Eli One''s time', $q$select (select coalesce(sum((m->>'tracked_ms')::bigint), 0) from jsonb_array_elements(dash_overview()->'workspaces'->0->'monthly') m)::text$q$, '0');
select db.as_user('ad000000-0000-0000-0000-00000000000d');
select db.val('PASS a colleague in no workspace gets an empty summary', $q$select jsonb_array_length(dash_overview()->'workspaces')::text$q$, '0');
select db.as_user('ad000000-0000-0000-0000-00000000000e');
select db.val('PASS another organisation sees only its own workspace and none of the numbers', $q$select jsonb_array_length(dash_overview()->'workspaces')::text || '/' || (dash_overview()->'workspaces'->0->>'name') || '/' || (dash_overview()->'workspaces'->0->'counts'->>'total')$q$, '1/Gamma/0');
select db.denied('PASS the helper that lists live memberships is not callable by clients', $q$select * from my_live_workspaces()$q$);
reset role;
set role anon;
select db.denied('PASS anon cannot ask', $q$select dash_overview()$q$);
reset role;

\echo '== task_list_all'
set role authenticated; select db.as_user('ad000000-0000-0000-0000-000000000001');
select db.val('PASS the assigned scope lists his six tasks (five Alpha, one Beta), with the total', $q$select count(*)::text || '/' || max(total_count) from task_list_all()$q$, '6/6');
select db.val('PASS the default order puts open tasks first, soonest deadline first, none last', $q$select string_agg(title, '|' order by n) from (select title, row_number() over () n from task_list_all()) x$q$, 'Alpha overdue|Alpha due today|Alpha next week|Beta in review|Alpha done now|Alpha done last month');
select db.val('PASS paging: two rows, total still six', $q$select count(*)::text || '/' || max(total_count) from task_list_all('assigned', null, null, null, 'deadline', 2, 0)$q$, '2/6');
select db.val('PASS ... the last page', $q$select count(*)::text from task_list_all('assigned', null, null, null, 'deadline', 2, 4)$q$, '2');
select db.val('PASS a workspace filter', $q$select count(*)::text from task_list_all('assigned', '2d000000-0000-0000-0000-00000000000b')$q$, '1');
select db.val('PASS a status filter', $q$select count(*)::text from task_list_all('assigned', null, 'completed')$q$, '2');
select db.val('PASS search in the title', $q$select count(*)::text from task_list_all('assigned', null, null, 'overdue')$q$, '1');
select db.val('PASS search in the instructions, ignoring case', $q$select title from task_list_all('assigned', null, null, 'NEEDLE')$q$, 'Alpha due today');
select db.val('PASS wildcards in the search are literal', $q$select count(*)::text from task_list_all('assigned', null, null, '%%')$q$, '0');
select db.val('PASS sort by title', $q$select title from task_list_all('assigned', null, null, null, 'title') limit 1$q$, 'Alpha done last month');
select db.val('PASS sort by workspace puts Alpha before Beta', $q$select workspace_name from task_list_all('assigned', null, null, null, 'workspace') offset 5 limit 1$q$, 'Beta');
select db.val('PASS sort by priority puts the high one first', $q$select title from task_list_all('assigned', null, null, null, 'priority') limit 1$q$, 'Alpha overdue');
select db.val('PASS a row carries workspace, role, zone, assignees and the completion date', $q$select workspace_name || '/' || workspace_role || '/' || workspace_timezone || '/' || (assignees->0->>'email') || '/' || (completed_at is not null)::text from task_list_all('assigned', null, 'completed') where title = 'Alpha done now'$q$, 'Alpha/employee/UTC/e1@example.test/true');
select db.val('PASS the managed scope is empty for a Collaborator', $q$select count(*)::text from task_list_all('managed')$q$, '0');
select db.val('PASS the all scope is the same six', $q$select count(*)::text from task_list_all('all')$q$, '6');
select db.denied('PASS an unknown scope is refused', $q$select * from task_list_all('everything')$q$);
select db.denied('PASS an unknown status is refused', $q$select * from task_list_all('assigned', null, 'done')$q$);
select db.denied('PASS an unknown sort is refused', $q$select * from task_list_all('assigned', null, null, null, 'random')$q$);
select db.denied('PASS limit 0 is refused', $q$select * from task_list_all('assigned', null, null, null, 'deadline', 0)$q$);
select db.denied('PASS limit 101 is refused', $q$select * from task_list_all('assigned', null, null, null, 'deadline', 101)$q$);
select db.denied('PASS a negative offset is refused', $q$select * from task_list_all('assigned', null, null, null, 'deadline', 25, -1)$q$);
select db.denied('PASS a 101-character search is refused', $q$select * from task_list_all('assigned', null, null, repeat('a', 101))$q$);
select db.as_user('ad000000-0000-0000-0000-000000000002');
select db.val('PASS the other collaborator sees only his task, even asking for everything', $q$select count(*)::text from task_list_all('all')$q$, '1');
select db.val('PASS ... and nothing as a manager', $q$select count(*)::text from task_list_all('managed')$q$, '0');
select db.as_user('ad000000-0000-0000-0000-00000000000a');
select db.val('PASS the Owner sees every task of Alpha when she manages', $q$select count(*)::text from task_list_all('managed')$q$, '6');
select db.val('PASS ... none as an assignee', $q$select count(*)::text from task_list_all('assigned')$q$, '0');
select db.val('PASS ... and none of Beta''s task', $q$select count(*)::text from task_list_all('all') where workspace_name = 'Beta'$q$, '0');
select db.val('PASS the Owner sees the role Owner on each row', $q$select string_agg(distinct workspace_role, ',') from task_list_all('managed')$q$, 'owner');
select db.as_user('ad000000-0000-0000-0000-00000000000f');
select db.val('PASS the Admin of Beta sees only Beta''s one task', $q$select count(*)::text || '/' || max(workspace_name) from task_list_all('managed')$q$, '1/Beta');
select db.as_user('ad000000-0000-0000-0000-00000000000d');
select db.val('PASS a colleague in no workspace sees nothing', $q$select count(*)::text from task_list_all('all')$q$, '0');
select db.as_user('ad000000-0000-0000-0000-00000000000e');
select db.val('PASS another organisation sees nothing of tenant 1', $q$select count(*)::text from task_list_all('all')$q$, '0');
reset role;
set role anon;
select db.denied('PASS anon cannot list', $q$select * from task_list_all()$q$);
reset role;

\echo '== people_all'
set role authenticated; select db.as_user('ad000000-0000-0000-0000-000000000001');
select db.val('PASS a Collaborator sees the Owner, the Admin and himself in Alpha, the Admin and himself in Beta', $q$select count(*)::text || '/' || max(total_count) from people_all()$q$, '5/5');
select db.val('PASS ... not the other Collaborator', $q$select count(*)::text from people_all('e2@')$q$, '0');
select db.val('PASS search by email part', $q$select count(*)::text from people_all('m@example')$q$, '1');
select db.val('PASS search by the name a person chose', $q$select email from people_all('mona')$q$, 'm@example.test');
select db.val('PASS search is case-insensitive and literal (a percent sign matches nothing)', $q$select (select count(*) from people_all('MONA'))::text || '/' || (select count(*) from people_all('%'))$q$, '1/0');
select db.val('PASS the Owner is listed first in her workspace, then the Admin, then himself', $q$select string_agg(role, ',' order by n) from (select role, row_number() over () n from people_all(null, '2d000000-0000-0000-0000-00000000000a')) x$q$, 'owner,manager,employee');
select db.val('PASS a workspace filter', $q$select count(*)::text from people_all(null, '2d000000-0000-0000-0000-00000000000b')$q$, '2');
select db.val('PASS is_me marks himself and can_manage is false', $q$select count(*) filter (where is_me)::text || '/' || count(*) filter (where can_manage) from people_all()$q$, '2/0');
select db.as_user('ad000000-0000-0000-0000-00000000000a');
select db.val('PASS the Owner sees all four members of Alpha', $q$select count(*)::text || '/' || max(total_count) from people_all()$q$, '4/4');
select db.val('PASS paging: two rows, total still four', $q$select count(*)::text || '/' || max(total_count) from people_all(null, null, 2, 0)$q$, '2/4');
select db.val('PASS ... the second page', $q$select count(*)::text from people_all(null, null, 2, 2)$q$, '2');
select db.val('PASS can_manage is true for an Owner', $q$select bool_and(can_manage)::text from people_all()$q$, 'true');
select db.denied('PASS limit 0 is refused', $q$select * from people_all(null, null, 0)$q$);
select db.denied('PASS limit 101 is refused', $q$select * from people_all(null, null, 101)$q$);
select db.denied('PASS a negative offset is refused', $q$select * from people_all(null, null, 25, -1)$q$);
select db.denied('PASS a 101-character search is refused', $q$select * from people_all(repeat('a', 101))$q$);
select db.as_user('ad000000-0000-0000-0000-00000000000d');
select db.val('PASS a colleague in no workspace sees nobody', $q$select count(*)::text from people_all()$q$, '0');
select db.as_user('ad000000-0000-0000-0000-00000000000e');
select db.val('PASS another organisation sees only its own member', $q$select string_agg(email, ',') from people_all()$q$, 'o@example.test');
reset role;
set role anon;
select db.denied('PASS anon cannot list people', $q$select * from people_all()$q$);
reset role;
-- a malformed membership (a tenant-2 employee listed in a tenant-1 workspace) is ignored, as everywhere else
insert into workspace_members(workspace_id,employee_id,role) values (:WA, 'ed000000-0000-0000-0000-00000000000e', 'employee');
set role authenticated; select db.as_user('ad000000-0000-0000-0000-00000000000a');
select db.val('PASS a stale cross-organisation membership is not listed', $q$select count(*)::text from people_all('o@example')$q$, '0');
reset role;

\echo '== deleted and archived workspaces'
update workspaces set archived_at = now() where id = :WB;
set role authenticated; select db.as_user('ad000000-0000-0000-0000-000000000001');
select db.val('PASS an archived workspace is still summarised and marked', $q$select (w->>'archived') from jsonb_array_elements(dash_overview()->'workspaces') w where w->>'name' = 'Beta'$q$, 'true');
select db.val('PASS ... and its tasks are listed as archived', $q$select workspace_archived::text from task_list_all('assigned', '2d000000-0000-0000-0000-00000000000b')$q$, 'true');
reset role;
update workspaces set archived_at = null, deleted_at = now() where id = :WB;
set role authenticated; select db.as_user('ad000000-0000-0000-0000-000000000001');
select db.val('PASS a deleted workspace vanishes from the summary', $q$select jsonb_array_length(dash_overview()->'workspaces')::text$q$, '1');
select db.val('PASS ... from the task list', $q$select count(*)::text from task_list_all('all')$q$, '5');
select db.val('PASS ... and from the people list', $q$select count(*)::text from people_all() where workspace_name = 'Beta'$q$, '0');
reset role;
\echo 'DASHBOARD TESTS PASSED'
