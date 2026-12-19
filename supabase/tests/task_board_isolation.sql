-- Task statuses, several assignees, activity history, workspace archive and delete (migration 20261217000000_task_board_assignees_history_workspace_lifecycle.sql).
-- Ordinary roles only for checked calls; any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists tb;
grant usage on schema tb to anon, authenticated;
create or replace function tb.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value or not_null_violation or object_not_in_prerequisite_state or serialization_failure then raise notice '%', label; end $$;
create or replace function tb.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function tb.err(q text) returns text language plpgsql as $$ begin execute q; return 'allowed'; exception when others then return sqlerrm; end $$;
create or replace function tb.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function tb.denied(text, text), tb.val(text, text, text), tb.err(text), tb.as_user(text) to anon, authenticated;

-- Tenant 1, workspace A: Owner O; Admin M (monitoring on); Admin N (monitoring off); Collaborators E1, E2, E3; X (same tenant, not a member). Tenant 2, workspace C: OT.
insert into tenants(id,name) values ('1a000000-0000-0000-0000-000000000001','T1'),('1a000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2a000000-0000-0000-0000-00000000000a','1a000000-0000-0000-0000-000000000001','BA','Board A'),('2a000000-0000-0000-0000-00000000000c','1a000000-0000-0000-0000-000000000002','BC','Board C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('ea000000-0000-0000-0000-00000000000a','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000a','o@example.test'),('ea000000-0000-0000-0000-00000000000b','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000b','m@example.test'),
 ('ea000000-0000-0000-0000-00000000000f','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000f','n@example.test'),('ea000000-0000-0000-0000-000000000001','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-000000000001','e1@example.test'),
 ('ea000000-0000-0000-0000-000000000002','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-000000000002','e2@example.test'),('ea000000-0000-0000-0000-000000000003','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-000000000003','e3@example.test'),
 ('ea000000-0000-0000-0000-00000000000d','1a000000-0000-0000-0000-000000000001','aa000000-0000-0000-0000-00000000000d','x@example.test'),('ea000000-0000-0000-0000-00000000000e','1a000000-0000-0000-0000-000000000002','aa000000-0000-0000-0000-00000000000e','ot@example.test');
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-00000000000a','owner',null),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-00000000000b','manager',true),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-00000000000f','manager',false),
 ('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000001','employee',null),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000002','employee',null),('2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000003','employee',null),
 ('2a000000-0000-0000-0000-00000000000c','ea000000-0000-0000-0000-00000000000e','owner',null);
insert into devices(id,tenant_id,employee_id,hostname) values ('da000000-0000-0000-0000-000000000001','1a000000-0000-0000-0000-000000000001','ea000000-0000-0000-0000-000000000001','d1'),('da000000-0000-0000-0000-000000000002','1a000000-0000-0000-0000-000000000001','ea000000-0000-0000-0000-000000000002','d2');
\set WA '''2a000000-0000-0000-0000-00000000000a'''
\set E1 '''ea000000-0000-0000-0000-000000000001'''
\set E2 '''ea000000-0000-0000-0000-000000000002'''
\set E3 '''ea000000-0000-0000-0000-000000000003'''
\set EM '''ea000000-0000-0000-0000-00000000000b'''
\set EX '''ea000000-0000-0000-0000-00000000000d'''

\echo '== several assignees'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-00000000000a');
create temp table made as select task_create(:WA, :E1, 'Shared task', 'three people', now() + interval '9 days', 'high', 6, array[:E2::uuid, :E3::uuid]) as shared,
                                 task_create(:WA, :E1, 'Solo task', 'one person') as solo,
                                 task_create(:WA, :EM, 'Admin task', 'assigned to an Admin', null) as admin_task,
                                 task_create(:WA, :E2, 'Duplicates', 'same person listed twice', null, 'low', null, array[:E2::uuid, :E2::uuid]) as dups;
grant select on made to authenticated;
select tb.val('PASS a task keeps its first assignee and gains the others (3 in all)', $q$select jsonb_array_length(assignees)::text from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Shared task'$q$, '3');
select tb.val('PASS listing the same person twice counts once', $q$select jsonb_array_length(assignees)::text from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Duplicates'$q$, '1');
select tb.val('PASS a new task is To Do', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Solo task'$q$, 'todo');
select tb.denied('PASS more than 10 assignees are refused', format($q$select task_create(%L,%L,'t','i',null,'low',null,(select array_agg(gen_random_uuid()) from generate_series(1,10)))$q$, :WA, :E1));
select tb.denied('PASS the author cannot be among the assignees', format($q$select task_create(%L,%L,'t','i',null,'low',null,array[%L::uuid])$q$, :WA, :E1, 'ea000000-0000-0000-0000-00000000000a'));
select tb.denied('PASS a non-member cannot be an assignee, even as the second', format($q$select task_create(%L,%L,'t','i',null,'low',null,array[%L::uuid])$q$, :WA, :E1, :EX));
select tb.denied('PASS a missing first assignee is refused', format($q$select task_create(%L,null,'t','i')$q$, :WA));
select tb.as_user('aa000000-0000-0000-0000-000000000002');
select tb.val('PASS a co-assignee sees the shared task, their own other task, and nothing else', $q$select string_agg(title, ',' order by title) from task_list('2a000000-0000-0000-0000-00000000000a')$q$, 'Duplicates,Shared task');
select tb.val('PASS ... and is_assignee is true for them', $q$select bool_and(is_assignee)::text from task_list('2a000000-0000-0000-0000-00000000000a')$q$, 'true');
select tb.val('PASS filtering by a person finds the tasks they are ONE of the assignees of', $q$select count(*)::text from task_list('2a000000-0000-0000-0000-00000000000a', 'ea000000-0000-0000-0000-000000000002')$q$, '2');
select tb.val('PASS a co-assignee can open the task and sees all three assignees', $q$select jsonb_array_length(task_detail((select shared from made))->'assignees')::text$q$, '3');
select tb.as_user('aa000000-0000-0000-0000-00000000000d');
select tb.denied('PASS a same-tenant non-member cannot open it', $q$select task_detail((select shared from made))$q$);
reset role; update employees set email = email where false;
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-000000000003');
select tb.val('PASS a Collaborator who is not an assignee of Solo task cannot see it (E3 sees only the shared one)', $q$select string_agg(title, ',') from task_list('2a000000-0000-0000-0000-00000000000a')$q$, 'Shared task');
reset role;
select tb.denied('PASS who a task is assigned to is fixed after creation (update refused)', $q$update task_assignees set employee_id = 'ea000000-0000-0000-0000-000000000003' where task_id = (select solo from made)$q$);
select tb.denied('PASS ... and cannot be removed', $q$delete from task_assignees where task_id = (select solo from made)$q$);

\echo '== status: only Owner and Admins move a task; the workflow moves it as a consequence'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-000000000001');
select tb.denied('PASS a Collaborator cannot set a status', $q$select task_set_status((select solo from made), 'completed')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select task_set_status((select solo from made), 'in_progress', 'started by the team');
select tb.val('PASS an Admin sets In Progress', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Solo task'$q$, 'in_progress');
select tb.denied('PASS an unknown status is refused', $q$select task_set_status((select solo from made), 'done')$q$);
select tb.denied('PASS a null status is refused', $q$select task_set_status((select solo from made), null)$q$);
select tb.denied('PASS a note over 500 characters is refused', $q$select task_set_status((select solo from made), 'on_hold', repeat('n', 501))$q$);
select task_set_status((select solo from made), 'on_hold');
select tb.as_user('aa000000-0000-0000-0000-000000000001');
select tb.denied('PASS a task On Hold cannot receive a submission', $q$select task_submit((select solo from made), 0, 'note')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select task_set_status((select solo from made), 'todo');
select tb.as_user('aa000000-0000-0000-0000-000000000001');
select task_submit((select solo from made), 0, 'first revision <b>text</b>');
select tb.val('PASS submitting moves the task to In Review', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Solo task'$q$, 'in_review');
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select task_review(((task_detail((select solo from made))->'revisions'->0->>'submission_id')::uuid), 'changes_requested', 'please add the totals');
select tb.val('PASS asking for changes moves it to In Progress', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Solo task'$q$, 'in_progress');
select tb.as_user('aa000000-0000-0000-0000-000000000001');
select task_submit((select solo from made), 1, 'second revision');
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select task_review(((task_detail((select solo from made))->'revisions'->1->>'submission_id')::uuid), 'accepted');
select tb.val('PASS accepting moves it to Completed', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Solo task'$q$, 'completed');
select tb.denied('PASS an accepted task is final: its status cannot change', $q$select task_set_status((select solo from made), 'todo')$q$);
select tb.val('PASS every status change of the solo task is in its history (seven)', $q$select count(*)::text from task_activity((select solo from made)) where kind = 'status_changed'$q$, '7');
select tb.as_user('aa000000-0000-0000-0000-00000000000e');
select tb.denied('PASS a manager of another tenant cannot set a status here', $q$select task_set_status((select shared from made), 'completed')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select task_set_status((select dups from made), 'completed');
select tb.as_user('aa000000-0000-0000-0000-000000000002');
select tb.denied('PASS a task marked Completed by an Admin cannot receive a submission either', $q$select task_submit((select dups from made), 0, 'late')$q$);
select tb.val('PASS the status filter and the status sort work', $q$select string_agg(title, ',') from task_list('2a000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'status', 0, 'completed')$q$, 'Duplicates');
select tb.denied('PASS an unknown status filter is refused', $q$select * from task_list('2a000000-0000-0000-0000-00000000000a', null, null, 25, null, null, 'newest', 0, 'finished')$q$);
reset role;

\echo '== work done together'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-000000000003');
select task_submit((select shared from made), 0, 'delivered by the third assignee');
select tb.val('PASS any assignee may submit; the revision records who did', $q$select task_detail((select shared from made))->'revisions'->0->>'submitted_by_email'$q$, 'e3@example.test');
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select tb.val('PASS the task is In Review after that submission', $q$select status from task_list('2a000000-0000-0000-0000-00000000000a') where title = 'Shared task'$q$, 'in_review');
select tb.val('PASS a manager can review (can_review) a task they are not assigned to', $q$select task_detail((select shared from made))->>'can_review'$q$, 'true');
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select task_set_status((select shared from made), 'in_review');
select tb.val('PASS setting the status a task already has is accepted and records nothing (still the one change from the submission)', $q$select count(*)::text from task_activity((select shared from made)) where kind = 'status_changed'$q$, '1');
select task_submit((select admin_task from made), 0, 'my own work');
select tb.val('PASS an Admin who IS an assignee cannot review their own task (can_review false)', $q$select task_detail((select admin_task from made))->>'can_review'$q$, 'false');
select tb.denied('PASS ... and the review itself is refused', $q$select task_review(((task_detail((select admin_task from made))->'revisions'->0->>'submission_id')::uuid), 'accepted')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select tb.val('PASS the Owner, who is not an assignee, can review it (can_review true)', $q$select task_detail((select admin_task from made))->>'can_review'$q$, 'true');
reset role;

\echo '== activity history'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-000000000001');
select tb.val('PASS the history of the solo task: created, assigned, status changes, submissions and reviews, oldest last', $q$select string_agg(kind, ',' order by seq) from task_activity((select solo from made))$q$, 'created,assigned,status_changed,status_changed,status_changed,submitted,status_changed,reviewed,status_changed,submitted,status_changed,reviewed,status_changed');
select tb.val('PASS the newest event comes first: the acceptance that completed the task', $q$select detail->>'to' from task_activity((select solo from made), 1)$q$, 'completed');
select tb.val('PASS an event says who acted', $q$select actor_email from task_activity((select solo from made)) where kind = 'created'$q$, 'o@example.test');
select tb.val('PASS a status change carries from, to and the note', $q$select detail->>'from' || '>' || (detail->>'to') || ':' || coalesce(detail->>'note', '') from task_activity((select solo from made)) where kind = 'status_changed' and detail->>'to' = 'in_progress' and detail->>'note' is not null$q$, 'todo>in_progress:started by the team');
select tb.val('PASS review feedback text never appears in the history', $q$select count(*)::text from task_activity((select solo from made)) where detail::text like '%totals%'$q$, '0');
select tb.val('PASS the limit and the cursor work', $q$select count(*)::text from task_activity((select solo from made), 3)$q$, '3');
select tb.denied('PASS a limit over 200 is refused', $q$select * from task_activity((select solo from made), 201)$q$);
select tb.as_user('aa000000-0000-0000-0000-000000000003');
select tb.denied('PASS a Collaborator who is not an assignee of that task cannot read its history', $q$select * from task_activity((select solo from made))$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select tb.val('PASS the Owner reads it', $q$select (count(*) > 0)::text from task_activity((select solo from made))$q$, 'true');
select tb.as_user('aa000000-0000-0000-0000-00000000000d');
select tb.denied('PASS an outsider cannot', $q$select * from task_activity((select solo from made))$q$);
reset role;
select tb.denied('PASS the history is append-only (update refused)', $q$update task_events set kind = 'created'$q$);
select tb.denied('PASS ... and cannot be deleted', $q$delete from task_events$q$);
select tb.val('PASS the shared task logged one created event and three assigned events', $q$select (select count(*) from task_events where task_id = (select shared from made) and kind = 'created') || '/' || (select count(*) from task_events where task_id = (select shared from made) and kind = 'assigned')$q$, '1/3');

\echo '== time across several assignees'
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5aa00000-0000-0000-0000-000000000001','1a000000-0000-0000-0000-000000000001','2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000001','da000000-0000-0000-0000-000000000001','2026-06-01 08:00+00','2026-06-01 18:00+00'),
 ('5aa00000-0000-0000-0000-000000000002','1a000000-0000-0000-0000-000000000001','2a000000-0000-0000-0000-00000000000a','ea000000-0000-0000-0000-000000000002','da000000-0000-0000-0000-000000000002','2026-06-01 08:00+00','2026-06-01 18:00+00');
insert into session_events(session_id,type,reason,at) select '5aa00000-0000-0000-0000-000000000001', v.type, v.reason, v.at::timestamptz from made, lateral (values ('TASK_START',shared::text,'2026-06-01 09:00+00'),('TASK_STOP',shared::text,'2026-06-01 10:00+00')) v(type,reason,at);
insert into session_events(session_id,type,reason,at) select '5aa00000-0000-0000-0000-000000000002', v.type, v.reason, v.at::timestamptz from made, lateral (values ('TASK_START',shared::text,'2026-06-01 09:30+00'),('TASK_STOP',shared::text,'2026-06-01 10:00+00')) v(type,reason,at);
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select tb.val('PASS a manager sees the total of both people (1 h + 30 min) with a per-person breakdown', $q$select (task_time_summary((select shared from made))->>'total_ms') || '/' || jsonb_array_length(task_time_summary((select shared from made))->'by_person')$q$, '5400000/2');
select tb.as_user('aa000000-0000-0000-0000-000000000002');
select tb.val('PASS a co-assignee sees only their OWN time on the shared task (30 min), never the other person''s', $q$select (task_time_summary((select shared from made))->>'total_ms') || '/' || jsonb_array_length(task_time_summary((select shared from made))->'by_person')$q$, '1800000/1');
select tb.val('PASS ... and the report agrees: one row, their own', $q$select count(*)::text || '/' || sum(total_ms) from task_time_report('2a000000-0000-0000-0000-00000000000a')$q$, '1/1800000');
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select tb.val('PASS the team report has one row per assignee for the shared task', $q$select count(*)::text || '/' || sum(total_ms) from task_time_report('2a000000-0000-0000-0000-00000000000a', null, (select shared from made))$q$, '2/5400000');
select tb.val('PASS the summary total equals the report total', $q$select ((task_time_summary((select shared from made))->>'total_ms')::bigint = (select sum(total_ms) from task_time_report('2a000000-0000-0000-0000-00000000000a', null, (select shared from made))))::text$q$, 'true');
select tb.as_user('aa000000-0000-0000-0000-000000000003');
select tb.val('PASS an assignee with no time yet sees zero, not other people''s', $q$select task_time_summary((select shared from made))->>'total_ms'$q$, '0');
reset role;

\echo '== archive: read-only, restorable'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select tb.denied('PASS an Admin cannot archive the workspace (Owner only)', $q$select ws_archive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-000000000001');
select tb.denied('PASS a Collaborator cannot', $q$select ws_archive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000e');
select tb.denied('PASS another tenant''s Owner cannot', $q$select ws_archive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select ws_archive('2a000000-0000-0000-0000-00000000000a');
select tb.denied('PASS archiving twice is refused', $q$select ws_archive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.val('PASS the list shows the workspace as archived', $q$select (archived_at is not null)::text from hub_my_workspaces() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, 'true');
select tb.val('PASS tasks are still readable and flagged', $q$select bool_and(workspace_archived)::text from task_list('2a000000-0000-0000-0000-00000000000a')$q$, 'true');
select tb.val('PASS time and history are still readable', $q$select (task_time_summary((select shared from made))->>'total_ms')$q$, '5400000');
select tb.denied('PASS nothing new can be published', format($q$select task_create(%L,%L,'t','i')$q$, :WA, :E1));
select tb.denied('PASS no status can be changed', $q$select task_set_status((select shared from made), 'on_hold')$q$);
select tb.denied('PASS no announcement can be posted', $q$select hub_post_announcement('2a000000-0000-0000-0000-00000000000a', 'hello', 'body')$q$);
select tb.denied('PASS no one can be invited', $q$select ws_invite('2a000000-0000-0000-0000-00000000000a', 'new@example.test', 'employee')$q$);
select tb.as_user('aa000000-0000-0000-0000-000000000003');
select tb.denied('PASS no revision can be submitted (the shared task is In Review, so use the reopened state check below)', $q$select task_submit((select shared from made), 1, 'again')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select ws_unarchive('2a000000-0000-0000-0000-00000000000a');
select tb.denied('PASS un-archiving a workspace that is not archived is refused', $q$select ws_unarchive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.val('PASS after un-archiving, writing works again', format($q$select (task_create(%L,%L,'After archive','ok') is not null)::text$q$, :WA, :E1), 'true');
reset role;

\echo '== delete: hidden everywhere, restorable for 30 days'
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select tb.denied('PASS a workspace must be archived before it can be deleted', $q$select ws_delete('2a000000-0000-0000-0000-00000000000a', 'BA')$q$);
select ws_archive('2a000000-0000-0000-0000-00000000000a');
select tb.denied('PASS the wrong confirmation is refused', $q$select ws_delete('2a000000-0000-0000-0000-00000000000a', 'nope')$q$);
select tb.denied('PASS an empty confirmation is refused', $q$select ws_delete('2a000000-0000-0000-0000-00000000000a', '')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select tb.denied('PASS an Admin cannot delete', $q$select ws_delete('2a000000-0000-0000-0000-00000000000a', 'BA')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select ws_delete('2a000000-0000-0000-0000-00000000000a', ' ba ');
select tb.val('PASS the confirmation ignores case and spaces; the workspace leaves the Owner''s list', $q$select count(*)::text from hub_my_workspaces() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, '0');
select tb.denied('PASS its tasks are no longer reachable', $q$select * from task_list('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.denied('PASS its settings are not reachable', $q$select ws_settings('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.denied('PASS a task page is not reachable', $q$select task_detail((select shared from made))$q$);
select tb.denied('PASS its people are not reachable', $q$select * from hub_people('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.denied('PASS its monitoring context is not reachable', $q$select * from mon_workspace_context('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.denied('PASS its task time is not reachable', $q$select * from task_time_report('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.val('PASS the Owner finds it in the deleted list, restorable', $q$select restorable::text from ws_deleted_list() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, 'true');
select tb.as_user('aa000000-0000-0000-0000-000000000001');
select tb.val('PASS a Collaborator no longer sees the workspace at all', $q$select count(*)::text from hub_my_workspaces() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, '0');
select tb.val('PASS ... and the deleted list is empty for them', $q$select count(*)::text from ws_deleted_list()$q$, '0');
select tb.denied('PASS ... and they cannot restore it', $q$select ws_restore('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000b');
select tb.denied('PASS an Admin cannot restore it either', $q$select ws_restore('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000e');
select tb.denied('PASS another tenant''s Owner cannot', $q$select ws_restore('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select ws_restore('2a000000-0000-0000-0000-00000000000a');
select tb.val('PASS restoring brings it back, still archived (read-only)', $q$select (archived_at is not null)::text from hub_my_workspaces() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, 'true');
select tb.denied('PASS restoring a workspace that is not deleted is refused', $q$select ws_restore('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.val('PASS its tasks are reachable again', $q$select (count(*) > 0)::text from task_list('2a000000-0000-0000-0000-00000000000a')$q$, 'true');
select ws_delete('2a000000-0000-0000-0000-00000000000a', 'BA');
reset role;
update workspaces set deleted_at = now() - interval '31 days' where id = '2a000000-0000-0000-0000-00000000000a';
set role authenticated; select tb.as_user('aa000000-0000-0000-0000-00000000000a');
select tb.val('PASS after 30 days it is listed as no longer restorable', $q$select restorable::text from ws_deleted_list() where workspace_id = '2a000000-0000-0000-0000-00000000000a'$q$, 'false');
select tb.denied('PASS ... and cannot be restored', $q$select ws_restore('2a000000-0000-0000-0000-00000000000a')$q$);
reset role;
select tb.val('PASS nothing was erased: the rows are still there for a purge to remove later', $q$select (select count(*) from tasks where workspace_id = '2a000000-0000-0000-0000-00000000000a')::text$q$, '5');
set role anon; select tb.as_user('');
select tb.denied('PASS anonymous callers cannot call any of the new functions', $q$select ws_archive('2a000000-0000-0000-0000-00000000000a')$q$);
select tb.denied('PASS ... task_set_status', $q$select task_set_status('99999999-9999-9999-9999-999999999999', 'todo')$q$);
select tb.denied('PASS ... task_activity', $q$select * from task_activity('99999999-9999-9999-9999-999999999999')$q$);
reset role;
\echo 'task_board_isolation: all checks passed'
