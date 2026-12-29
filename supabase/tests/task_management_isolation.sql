-- Task management (migration 20261229000000_task_management.sql): task numbers, edit, delete, assignees add/remove, comments, drafts, creator in lists, create with status and due date, job title.
-- Ordinary roles only for checked calls; any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists tm;
grant usage on schema tm to anon, authenticated;
create or replace function tm.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
-- the SQLSTATE a statement ends with ('ok' if it works)
create or replace function tm.state(label text, q text, expected text) returns void language plpgsql as $$
declare s text := 'ok'; begin begin execute q; exception when others then s := sqlstate; end;
  if s <> expected then raise exception 'FAIL %: SQLSTATE %, expected %', label, s, expected; end if; raise notice '%', label; end $$;
create or replace function tm.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function tm.val(text, text, text), tm.state(text, text, text), tm.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A (Owner O, Admins M and N, Collaborators E1, E2, E3 and F1..F6), workspace B (Admin N, Collaborator E1). X is in the tenant but in no workspace. Tenant 2: workspace C (OT).
insert into tenants(id,name) values ('1f000000-0000-0000-0000-000000000001','T1'),('1f000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2f000000-0000-0000-0000-00000000000a','1f000000-0000-0000-0000-000000000001','MGA','Mgmt A'),('2f000000-0000-0000-0000-00000000000b','1f000000-0000-0000-0000-000000000001','MGB','Mgmt B'),
  ('2f000000-0000-0000-0000-00000000000c','1f000000-0000-0000-0000-000000000002','MGC','Mgmt C');
insert into employees(id,tenant_id,auth_user_id,email,display_name) values
 ('ef000000-0000-0000-0000-00000000000a','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-00000000000a','o@example.test','Olive Owner'),
 ('ef000000-0000-0000-0000-00000000000b','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-00000000000b','m@example.test',null),
 ('ef000000-0000-0000-0000-00000000000f','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-00000000000f','n@example.test',null),
 ('ef000000-0000-0000-0000-000000000001','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-000000000001','e1@example.test',null),
 ('ef000000-0000-0000-0000-000000000002','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-000000000002','e2@example.test',null),
 ('ef000000-0000-0000-0000-000000000003','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-000000000003','e3@example.test',null),
 ('ef000000-0000-0000-0000-00000000000d','1f000000-0000-0000-0000-000000000001','af000000-0000-0000-0000-00000000000d','x@example.test',null),
 ('ef000000-0000-0000-0000-00000000000e','1f000000-0000-0000-0000-000000000002','af000000-0000-0000-0000-00000000000e','ot@example.test',null);
insert into employees(id,tenant_id,auth_user_id,email)
  select format('ef000000-0000-0000-0000-0000000000f%s', i)::uuid, '1f000000-0000-0000-0000-000000000001', format('af000000-0000-0000-0000-0000000000f%s', i)::uuid, format('f%s@example.test', i) from generate_series(1, 6) i;
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-00000000000a','owner',null),('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-00000000000b','manager',false),
 ('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-00000000000f','manager',false),
 ('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-000000000001','employee',null),('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-000000000002','employee',null),
 ('2f000000-0000-0000-0000-00000000000a','ef000000-0000-0000-0000-000000000003','employee',null),
 ('2f000000-0000-0000-0000-00000000000b','ef000000-0000-0000-0000-00000000000f','manager',false),('2f000000-0000-0000-0000-00000000000b','ef000000-0000-0000-0000-000000000001','employee',null),
 ('2f000000-0000-0000-0000-00000000000c','ef000000-0000-0000-0000-00000000000e','owner',null);
insert into workspace_members(workspace_id,employee_id,role) select '2f000000-0000-0000-0000-00000000000a', format('ef000000-0000-0000-0000-0000000000f%s', i)::uuid, 'employee' from generate_series(1, 6) i;
insert into workspace_settings(workspace_id, timezone) values ('2f000000-0000-0000-0000-00000000000a', 'Asia/Kolkata') on conflict (workspace_id) do update set timezone = excluded.timezone;
insert into devices(id,tenant_id,employee_id,hostname) values ('df000000-0000-0000-0000-000000000001','1f000000-0000-0000-0000-000000000001','ef000000-0000-0000-0000-000000000001','d1');
\set WA '''2f000000-0000-0000-0000-00000000000a'''
\set WB '''2f000000-0000-0000-0000-00000000000b'''
\set WC '''2f000000-0000-0000-0000-00000000000c'''
\set EO '''ef000000-0000-0000-0000-00000000000a'''
\set EM '''ef000000-0000-0000-0000-00000000000b'''
\set EN '''ef000000-0000-0000-0000-00000000000f'''
\set E1 '''ef000000-0000-0000-0000-000000000001'''
\set E2 '''ef000000-0000-0000-0000-000000000002'''
\set E3 '''ef000000-0000-0000-0000-000000000003'''
\set EX '''ef000000-0000-0000-0000-00000000000d'''
\set ET '''ef000000-0000-0000-0000-00000000000e'''
\set UO '''af000000-0000-0000-0000-00000000000a'''
\set UM '''af000000-0000-0000-0000-00000000000b'''
\set UN '''af000000-0000-0000-0000-00000000000f'''
\set U1 '''af000000-0000-0000-0000-000000000001'''
\set U2 '''af000000-0000-0000-0000-000000000002'''
\set U3 '''af000000-0000-0000-0000-000000000003'''
\set UX '''af000000-0000-0000-0000-00000000000d'''
\set UT '''af000000-0000-0000-0000-00000000000e'''
create temp table tk (k text primary key, id uuid);
grant select, insert on tk to authenticated;

\echo '== task numbers: per workspace, from 1, assigned by the database'
set role authenticated; select tm.as_user(:UO);
insert into tk select 't1', task_create(:WA, :E1, 'First', 'do it', now() + interval '9 days', 'medium', 4);
insert into tk select 't2', task_create(:WA, :E1, 'Second', 'do it too');
select tm.as_user(:UN);
insert into tk select 'b1', task_create(:WB, :E1, 'Other workspace', 'x');
select tm.as_user(:UO);
select tm.val('PASS the first task of a workspace is number 1', $q$select task_detail((select id from tk where k='t1'))->>'task_number'$q$, '1');
select tm.val('PASS the second is number 2', $q$select task_detail((select id from tk where k='t2'))->>'task_number'$q$, '2');
select tm.as_user(:UN);
select tm.val('PASS another workspace counts on its own', $q$select task_detail((select id from tk where k='b1'))->>'task_number'$q$, '1');
select tm.as_user(:UO);
select tm.state('PASS a client cannot insert a task directly', format('insert into tasks(workspace_id, assignee_employee_id, created_by_employee_id, title, instructions) values (%L, %L, %L, %L, %L)', :WA, :E1, :EO, 'x', 'y'), '42501');

\echo '== create with a starting status and a due date'
insert into tk select 't3', task_create(:WA, :E1, 'Started', 'already going', null, 'high', null, '{}', 'in_progress');
select tm.val('PASS a task can be created In progress', $q$select task_detail((select id from tk where k='t3'))->>'status'$q$, 'in_progress');
select tm.state('PASS ... but not In review (that follows work)', format('select task_create(%L, %L, %L, %L, null, ''medium'', null, ''{}'', ''in_review'')', :WA, :E1, 'bad', 'bad'), '22023');
select tm.state('PASS ... nor Completed', format('select task_create(%L, %L, %L, %L, null, ''medium'', null, ''{}'', ''completed'')', :WA, :E1, 'bad', 'bad'), '22023');
select tm.state('PASS ... nor an unknown status', format('select task_create(%L, %L, %L, %L, null, ''medium'', null, ''{}'', ''nope'')', :WA, :E1, 'bad', 'bad'), '22023');
insert into tk select 't4', task_create(:WA, :E1, 'Due on a date', 'by a day', null, 'low', null, '{}', 'todo', (current_date + 10));
select tm.val('PASS a due date means the end of that day in the workspace time zone (Asia/Kolkata: 23:59:59 there = 18:29:59 UTC)',
  $q$select to_char((task_detail((select id from tk where k='t4'))->>'deadline')::timestamptz at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS')$q$, to_char(current_date + 10, 'YYYY-MM-DD') || ' 18:29:59');
select tm.state('PASS a deadline and a due date together are refused', format('select task_create(%L, %L, %L, %L, now() + interval ''3 days'', ''medium'', null, ''{}'', ''todo'', current_date + 3)', :WA, :E1, 'bad', 'bad'), '22023');
select tm.state('PASS a due date in the past is refused', format('select task_create(%L, %L, %L, %L, null, ''medium'', null, ''{}'', ''todo'', current_date - 1)', :WA, :E1, 'bad', 'bad'), '22023');
select tm.as_user(:U1);
select tm.state('PASS a Collaborator cannot create a task', format('select task_create(%L, %L, %L, %L)', :WA, :E2, 'bad', 'bad'), '42501');
select tm.as_user(:UO);

\echo '== the creator, the number and the edit rights in the lists and the detail'
select tm.val('PASS task_list shows the creator and the number', format($q$select l.created_by_email || '/' || l.created_by_name || '/' || l.task_number from task_list(%L, null, null, 50) l where l.task_id = (select id from tk where k='t1')$q$, :WA), 'o@example.test/Olive Owner/1');
select tm.val('PASS task_list_all shows them too', format($q$select l.created_by_email || '/' || l.task_number || '/' || l.created_by_id from task_list_all('managed', %L, null, null, 'newest', 100, 0) l where l.task_id = (select id from tk where k='t1')$q$, :WA), 'o@example.test/1/ef000000-0000-0000-0000-00000000000a');
select tm.val('PASS the detail tells an Owner what can be done', $q$select (d->>'can_edit') || (d->>'can_edit_text') || (d->>'can_delete') || ' ' || (d->>'created_by_name') || ' ' || (d->>'comment_count') from (select task_detail((select id from tk where k='t1')) d) x$q$, 'truetruetrue Olive Owner 0');
select tm.val('PASS (a task nobody has worked on can be edited and deleted)', $q$select (d->>'can_edit') || (d->>'can_edit_text') || (d->>'can_delete') from (select task_detail((select id from tk where k='t2')) d) x$q$, 'truetruetrue');
select tm.as_user(:U1);
select tm.val('PASS a Collaborator sees no edit rights', $q$select (d->>'can_edit') || (d->>'can_edit_text') || (d->>'can_delete') from (select task_detail((select id from tk where k='t2')) d) x$q$, 'falsefalsefalse');
select tm.as_user(:UO);

\echo '== edit'
select tm.val('PASS an Owner changes the priority', $q$select task_update((select id from tk where k='t1'), p_priority => 'urgent')::text$q$, '{"changed": ["priority"]}');
select tm.val('PASS ... and it took effect', $q$select task_detail((select id from tk where k='t1'))->>'priority'$q$, 'urgent');
select tm.val('PASS saving the same value again changes nothing', $q$select task_update((select id from tk where k='t1'), p_priority => 'urgent')::text$q$, '{"changed": []}');
select tm.val('PASS ... and writes no second history entry', $q$select count(*)::text from task_activity((select id from tk where k='t1')) where kind = 'updated'$q$, '1');
select tm.val('PASS the history records what changed', $q$select detail->'changes'->'priority'->>'from' || '>' || (detail->'changes'->'priority'->>'to') from task_activity((select id from tk where k='t1')) where kind = 'updated'$q$, 'medium>urgent');
select tm.val('PASS several fields at once: title, clear the deadline, set the estimate',
  $q$select task_update((select id from tk where k='t1'), p_title => 'First (renamed)', p_clear_deadline => true, p_estimated_hours => 5.5)::text$q$, '{"changed": ["title", "deadline", "estimated_hours"]}');
select tm.val('PASS ... the deadline is gone', $q$select ((task_detail((select id from tk where k='t1'))->>'deadline') is null)::text$q$, 'true');
select tm.val('PASS ... the estimate changed', $q$select task_detail((select id from tk where k='t1'))->>'estimated_hours'$q$, '5.50');
select tm.val('PASS the instructions can be edited and the history never copies their text', $q$select task_update((select id from tk where k='t2'), p_instructions => 'secret new wording')::text$q$, '{"changed": ["instructions"]}');
select tm.val('PASS ... (no text in the history)', $q$select (detail::text like '%secret%')::text from task_activity((select id from tk where k='t2')) where kind = 'updated'$q$, 'false');
select tm.val('PASS a due date sets the deadline to the end of that day in the workspace zone', $q$select task_update((select id from tk where k='t2'), p_due_date => current_date + 20)::text$q$, '{"changed": ["deadline"]}');
select tm.val('PASS ... exactly', $q$select to_char((task_detail((select id from tk where k='t2'))->>'deadline')::timestamptz at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS')$q$, to_char(current_date + 20, 'YYYY-MM-DD') || ' 18:29:59');
select tm.state('PASS a deadline in the past is refused', $q$select task_update((select id from tk where k='t2'), p_deadline => now() - interval '1 hour')$q$, '22023');
select tm.state('PASS a deadline and a due date together are refused', $q$select task_update((select id from tk where k='t2'), p_deadline => now() + interval '2 days', p_due_date => current_date + 3)$q$, '22023');
select tm.state('PASS clearing and setting a deadline together is refused', $q$select task_update((select id from tk where k='t2'), p_deadline => now() + interval '2 days', p_clear_deadline => true)$q$, '22023');
select tm.state('PASS an unknown priority is refused', $q$select task_update((select id from tk where k='t2'), p_priority => 'critical')$q$, '22023');
select tm.state('PASS an estimate of zero is refused', $q$select task_update((select id from tk where k='t2'), p_estimated_hours => 0)$q$, '22023');
select tm.state('PASS an estimate with three decimals is refused', $q$select task_update((select id from tk where k='t2'), p_estimated_hours => 1.005)$q$, '22023');
select tm.state('PASS a blank title is refused', $q$select task_update((select id from tk where k='t2'), p_title => '   ')$q$, '22023');
select tm.state('PASS a title of 121 characters is refused', $q$select task_update((select id from tk where k='t2'), p_title => repeat('x', 121))$q$, '22023');
select tm.state('PASS instructions of 5001 characters are refused', $q$select task_update((select id from tk where k='t2'), p_instructions => repeat('x', 5001))$q$, '22023');
select tm.as_user(:UM);
select tm.val('PASS an Admin can edit too', $q$select task_update((select id from tk where k='t2'), p_priority => 'high')::text$q$, '{"changed": ["priority"]}');
select tm.as_user(:UN);
select tm.val('PASS ... so can the other Admin', $q$select task_update((select id from tk where k='t2'), p_priority => 'low')::text$q$, '{"changed": ["priority"]}');
select tm.state('PASS an Admin of workspace B can edit its tasks', $q$select task_update((select id from tk where k='b1'), p_priority => 'low')$q$, 'ok');
select tm.as_user(:UM);
select tm.state('PASS an Admin who is not in the workspace is refused', $q$select task_update((select id from tk where k='b1'), p_priority => 'low')$q$, '42501');
select tm.as_user(:U1);
select tm.state('PASS the assignee (a Collaborator) cannot edit', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '42501');
select tm.as_user(:U2);
select tm.state('PASS another Collaborator cannot edit', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '42501');
select tm.as_user(:UX);
select tm.state('PASS someone in the tenant but not in the workspace cannot edit', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '42501');
select tm.as_user(:UT);
select tm.state('PASS another organisation cannot edit', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '42501');
select tm.state('PASS a missing task answers like a forbidden one', $q$select task_update('00000000-0000-0000-0000-000000000000', p_priority => 'urgent')$q$, '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot call it', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '42501');
reset role; set role authenticated; select tm.as_user(:UO);
select tm.state('PASS a client cannot update the task row directly (no privilege)', format('update tasks set title = %L where id = (select id from tk where k=''t2'')', 'hacked'), '42501');
reset role;
select tm.state('PASS even the table owner cannot change the text outside the functions (guard)', $q$update public.tasks set title = 'hacked' where id = (select id from tk where k='t2')$q$, '42501');
select tm.state('PASS ... nor the priority', $q$update public.tasks set priority = 'urgent' where id = (select id from tk where k='t2')$q$, '42501');
select tm.state('PASS ... nor the number', $q$update public.tasks set task_number = 99 where id = (select id from tk where k='t2')$q$, '42501');
select tm.state('PASS ... nor the workspace', format('update public.tasks set workspace_id = %L where id = (select id from tk where k=''t2'')', :WB), '42501');
select tm.state('PASS ... nor the creator', format('update public.tasks set created_by_employee_id = %L where id = (select id from tk where k=''t2'')', :EM), '42501');
select tm.state('PASS ... nor the first assignee', format('update public.tasks set assignee_employee_id = %L where id = (select id from tk where k=''t2'')', :E2), '42501');
set role authenticated; select tm.as_user(:UO);

\echo '== notifications for an edit (assignees hear, the editor does not, no text)'
select tm.as_user(:U1);
select tm.val('PASS the assignee is told the task was updated', $q$select (count(*) >= 1)::text from notif_list(100) where kind = 'task_updated' and task_id = (select id from tk where k='t1')$q$, 'true');
select tm.val('PASS ... with the title and the changed field names only', $q$select (payload->>'title') || ' ' || (payload->'fields')::text from notif_list(100) where kind = 'task_updated' and task_id = (select id from tk where k='t2') order by created_at desc limit 1$q$, 'Second ["priority"]');
select tm.as_user(:UO);
select tm.val('PASS the person who edited is not told', $q$select count(*)::text from notif_list(100) where kind = 'task_updated'$q$, '0');

\echo '== after work is handed in: the text is fixed, the rest is not; an accepted task is final'
select tm.as_user(:U1);
insert into tk select 's1', ((task_submit((select id from tk where k='t1'), 0, 'my work', '[]'))->>'submission_id')::uuid;
select tm.as_user(:UO);
select tm.state('PASS the title is fixed once work has been handed in', $q$select task_update((select id from tk where k='t1'), p_title => 'New title')$q$, '55000');
select tm.state('PASS the instructions too', $q$select task_update((select id from tk where k='t1'), p_instructions => 'New words')$q$, '55000');
select tm.val('PASS priority, deadline and estimate can still change', $q$select task_update((select id from tk where k='t1'), p_priority => 'low', p_deadline => now() + interval '30 days', p_estimated_hours => 7)::text$q$, '{"changed": ["deadline", "priority", "estimated_hours"]}');
select tm.val('PASS the detail says so', $q$select (d->>'can_edit') || (d->>'can_edit_text') || (d->>'can_delete') from (select task_detail((select id from tk where k='t1')) d) x$q$, 'truefalsefalse');
select tm.state('PASS a task with handed-in work cannot be deleted', $q$select task_delete((select id from tk where k='t1'))$q$, '55000');
select tm.as_user(:UM);
select tm.val('PASS (review) an Admin accepts', $q$select task_review((select id from tk where k='s1'), 'accepted')::text$q$, '');
select tm.as_user(:UO);
select tm.state('PASS an accepted task is final: no edit', $q$select task_update((select id from tk where k='t1'), p_priority => 'high')$q$, '55000');
select tm.state('PASS ... no assignee added', format('select task_assignee_add((select id from tk where k=''t1''), %L)', :E2), '55000');
select tm.state('PASS ... no assignee removed', format('select task_assignee_remove((select id from tk where k=''t1''), %L)', :E1), '55000');
select tm.val('PASS ... and the detail shows no edit right', $q$select (d->>'can_edit') || (d->>'can_delete') from (select task_detail((select id from tk where k='t1')) d) x$q$, 'falsefalse');

\echo '== delete: only a task nobody has worked on'
insert into tk select 't5', task_create(:WA, :E1, 'ToDelete', 'remove me');
select tm.as_user(:U1);
select tm.val('PASS the assignee was told about it', $q$select count(*)::text from notif_list(100) where payload->>'title' = 'ToDelete'$q$, '1');
select tm.state('PASS a Collaborator cannot delete', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
select tm.as_user(:U2);
select tm.state('PASS another Collaborator cannot delete', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
select tm.as_user(:UX);
select tm.state('PASS a member of the tenant outside the workspace cannot delete', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
select tm.as_user(:UT);
select tm.state('PASS another organisation cannot delete', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot delete', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
reset role; set role authenticated;
select tm.as_user(:UM);
select tm.val('PASS an Admin deletes it', $q$select task_delete((select id from tk where k='t5'))::text$q$, '');
select tm.state('PASS ... it is gone (answered like a forbidden one)', $q$select task_detail((select id from tk where k='t5'))$q$, '42501');
select tm.as_user(:U1);
select tm.val('PASS ... and its notifications are gone', $q$select count(*)::text from notif_list(100) where payload->>'title' = 'ToDelete'$q$, '0');
select tm.as_user(:UO);
select tm.state('PASS deleting it again is refused', $q$select task_delete((select id from tk where k='t5'))$q$, '42501');
insert into tk select 't7', task_create(:WA, :E1, 'After the delete', 'numbers are never reused');
select tm.val('PASS the number of a deleted task is not reused (tasks 1-4 and the deleted 5 came first)', $q$select task_detail((select id from tk where k='t7'))->>'task_number'$q$, '6');
reset role;
select tm.val('PASS the deletion is recorded: who, which number and title', format($q$select (select title || '/' || task_number || '/' || deleted_by_employee_id from task_deletions where workspace_id = %L)$q$, :WA), 'ToDelete/5/ef000000-0000-0000-0000-00000000000b');
select tm.val('PASS its history went with it', $q$select count(*)::text from task_events where task_id = (select id from tk where k='t5')$q$, '0');
select tm.state('PASS a task cannot be deleted by a direct statement (even by the owner of the table)', $q$delete from public.tasks where id = (select id from tk where k='t7')$q$, '42501');
select tm.state('PASS the history stays append-only: no delete', $q$delete from public.task_events where task_id = (select id from tk where k='t7')$q$, '42501');
select tm.state('PASS ... the assignees too', $q$delete from public.task_assignees where task_id = (select id from tk where k='t7')$q$, '42501');
select tm.state('PASS ... the deletion record too', $q$delete from public.task_deletions$q$, '42501');
-- tracked time blocks the delete
set role authenticated; select tm.as_user(:UO);
insert into tk select 't8', task_create(:WA, :E1, 'Has time', 'time was tracked');
reset role;
insert into work_sessions(id, tenant_id, workspace_id, employee_id, device_id, clock_in_at) values ('6f000000-0000-0000-0000-000000000001', '1f000000-0000-0000-0000-000000000001', '2f000000-0000-0000-0000-00000000000a', 'ef000000-0000-0000-0000-000000000001', 'df000000-0000-0000-0000-000000000001', now() - interval '2 hours');
insert into session_events(session_id, type, reason, at) values ('6f000000-0000-0000-0000-000000000001', 'TASK_START', (select id::text from tk where k='t8'), now() - interval '1 hour');
set role authenticated; select tm.as_user(:UO);
select tm.state('PASS a task with tracked time cannot be deleted', $q$select task_delete((select id from tk where k='t8'))$q$, '55000');
select tm.val('PASS ... and the detail says it cannot', $q$select (task_detail((select id from tk where k='t8'))->>'can_delete')$q$, 'false');

\echo '== assignees: add and remove on an existing task'
insert into tk select 't9', task_create(:WA, :E1, 'Comment target', 'several people');
select tm.val('PASS adding an assignee', format($q$select task_assignee_add((select id from tk where k='t9'), %L)::text$q$, :E2), '');
select tm.val('PASS ... now two people', $q$select jsonb_array_length(task_detail((select id from tk where k='t9'))->'assignees')::text$q$, '2');
select tm.val('PASS ... the history shows both assignments', $q$select count(*)::text from task_activity((select id from tk where k='t9')) where kind = 'assigned'$q$, '2');
select tm.as_user(:U2);
select tm.val('PASS ... the new assignee was told and can see the task', $q$select (count(*) = 1)::text from notif_list(100) where kind = 'task_assigned' and task_id = (select id from tk where k='t9')$q$, 'true');
select tm.as_user(:UO);
select tm.state('PASS adding the same person twice is refused', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :E2), '55000');
select tm.state('PASS the task''s author cannot be assigned', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :EO), '42501');
select tm.state('PASS someone outside the workspace cannot be assigned', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :EX), '42501');
select tm.state('PASS ... nor a person of another organisation', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :ET), '42501');
select tm.state('PASS ... nor nobody', $q$select task_assignee_add((select id from tk where k='t9'), null)$q$, '22023');
select tm.as_user(:U1);
select tm.state('PASS an assignee cannot add anyone', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :E3), '42501');
select tm.state('PASS ... nor remove anyone', format($q$select task_assignee_remove((select id from tk where k='t9'), %L)$q$, :E2), '42501');
select tm.as_user(:UT);
select tm.state('PASS another organisation cannot change assignees', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :E3), '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot', format($q$select task_assignee_add((select id from tk where k='t9'), %L)$q$, :E3), '42501');
reset role; set role authenticated; select tm.as_user(:UO);
select tm.val('PASS removing an assignee', format($q$select task_assignee_remove((select id from tk where k='t9'), %L)::text$q$, :E2), '');
select tm.val('PASS ... one person is left', $q$select jsonb_array_length(task_detail((select id from tk where k='t9'))->'assignees')::text$q$, '1');
select tm.val('PASS ... the history records it', $q$select count(*)::text from task_activity((select id from tk where k='t9')) where kind = 'unassigned'$q$, '1');
select tm.as_user(:U2);
select tm.state('PASS ... the removed person no longer sees the task', $q$select task_detail((select id from tk where k='t9'))$q$, '42501');
select tm.as_user(:UO);
select tm.state('PASS the last assignee cannot be removed', format($q$select task_assignee_remove((select id from tk where k='t9'), %L)$q$, :E1), '22023');
select tm.state('PASS removing someone who is not assigned is refused', format($q$select task_assignee_remove((select id from tk where k='t9'), %L)$q$, :E3), '55000');
-- the first assignee leaves: the longest-standing remaining one takes the place
insert into tk select 't11', task_create(:WA, :E1, 'Primary leaves', 'x', null, 'medium', null, array[:E2::uuid]);
select tm.val('PASS (set up) two assignees', $q$select jsonb_array_length(task_detail((select id from tk where k='t11'))->'assignees')::text$q$, '2');
select tm.val('PASS the first assignee can be removed', format($q$select task_assignee_remove((select id from tk where k='t11'), %L)::text$q$, :E1), '');
reset role;
select tm.val('PASS ... and the other becomes the first assignee', $q$select assignee_employee_id::text from public.tasks where id = (select id from tk where k='t11')$q$, 'ef000000-0000-0000-0000-000000000002');
set role authenticated; select tm.as_user(:UO);
-- the limit of ten
insert into tk select 't10', task_create(:WA, :E1, 'Ten people', 'x');
select task_assignee_add((select id from tk where k='t10'), e) from unnest(array[:E2::uuid, :E3::uuid, :EM::uuid, :EN::uuid, 'ef000000-0000-0000-0000-0000000000f1'::uuid, 'ef000000-0000-0000-0000-0000000000f2'::uuid,
  'ef000000-0000-0000-0000-0000000000f3'::uuid, 'ef000000-0000-0000-0000-0000000000f4'::uuid, 'ef000000-0000-0000-0000-0000000000f5'::uuid]) e;
select tm.val('PASS ten assignees are possible', $q$select jsonb_array_length(task_detail((select id from tk where k='t10'))->'assignees')::text$q$, '10');
select tm.state('PASS an eleventh is refused', $q$select task_assignee_add((select id from tk where k='t10'), 'ef000000-0000-0000-0000-0000000000f6')$q$, '22023');

\echo '== comments'
select tm.as_user(:U1);
insert into tk select 'c1', task_comment_add((select id from tk where k='t9'), 'one');
select tm.as_user(:UO);
insert into tk select 'c2', task_comment_add((select id from tk where k='t9'), 'two');
select tm.as_user(:UM);
insert into tk select 'c3', task_comment_add((select id from tk where k='t9'), 'three');
select tm.val('PASS an assignee, the Owner and an Admin can all comment (the Admin is not an assignee)', $q$select count(*)::text from tk where k like 'c_'$q$, '3');
select tm.as_user(:U2);
select tm.state('PASS a Collaborator who is not an assignee cannot comment', $q$select task_comment_add((select id from tk where k='t9'), 'nope')$q$, '42501');
select tm.state('PASS ... nor read', $q$select * from task_comment_list((select id from tk where k='t9'))$q$, '42501');
select tm.as_user(:UX);
select tm.state('PASS someone outside the workspace cannot comment', $q$select task_comment_add((select id from tk where k='t9'), 'nope')$q$, '42501');
select tm.as_user(:UT);
select tm.state('PASS another organisation cannot comment', $q$select task_comment_add((select id from tk where k='t9'), 'nope')$q$, '42501');
select tm.state('PASS ... nor read', $q$select * from task_comment_list((select id from tk where k='t9'))$q$, '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot', $q$select task_comment_add((select id from tk where k='t9'), 'nope')$q$, '42501');
reset role; set role authenticated; select tm.as_user(:U1);
select tm.state('PASS a blank comment is refused', $q$select task_comment_add((select id from tk where k='t9'), '   ')$q$, '22023');
select tm.state('PASS a comment of 2001 characters is refused', $q$select task_comment_add((select id from tk where k='t9'), repeat('x', 2001))$q$, '22023');
select tm.val('PASS the list is newest first', $q$select string_agg(body, ',' order by seq desc) from task_comment_list((select id from tk where k='t9'))$q$, 'three,two,one');
select tm.val('PASS ... and marks your own', $q$select count(*)::text from task_comment_list((select id from tk where k='t9')) where mine$q$, '1');
select tm.val('PASS ... with the author''s email', $q$select string_agg(author_email, ',' order by seq desc) from task_comment_list((select id from tk where k='t9'))$q$, 'm@example.test,o@example.test,e1@example.test');
select tm.val('PASS paging backwards with the sequence number', $q$select string_agg(body, ',') from task_comment_list((select id from tk where k='t9'), 1, (select seq from task_comment_list((select id from tk where k='t9')) where body = 'three'))$q$, 'two');
select tm.state('PASS a limit of 0 is refused', $q$select * from task_comment_list((select id from tk where k='t9'), 0)$q$, '22023');
select tm.state('PASS a limit of 101 is refused', $q$select * from task_comment_list((select id from tk where k='t9'), 101)$q$, '22023');
select tm.val('PASS the detail counts the comments', $q$select task_detail((select id from tk where k='t9'))->>'comment_count'$q$, '3');
select tm.val('PASS the assignee heard about the other two comments, not the text', $q$select count(*)::text || ' ' || bool_or(payload::text like '%three%')::text from notif_list(100) where kind = 'task_commented'$q$, '2 false');
select tm.as_user(:UO);
select tm.val('PASS the creator heard about the comments of others (not their own)', $q$select count(*)::text from notif_list(100) where kind = 'task_commented'$q$, '2');
select tm.as_user(:UM);
select tm.val('PASS an Admin who is neither creator nor assignee hears nothing', $q$select count(*)::text from notif_list(100) where kind = 'task_commented'$q$, '0');
select tm.state('PASS a comment cannot be edited', $q$update task_comments set body = 'changed'$q$, '42501');
reset role;
select tm.state('PASS ... even by the owner of the table', $q$update public.task_comments set body = 'changed'$q$, '42501');
select tm.state('PASS ... nor deleted', $q$delete from public.task_comments$q$, '42501');
set role authenticated; select tm.as_user(:U1);
do $$ begin for i in 1..19 loop perform task_comment_add((select id from tk where k = 't9'), 'filler ' || i); end loop; end $$;
select tm.state('PASS at most 20 comments per person per minute', $q$select task_comment_add((select id from tk where k='t9'), 'one too many')$q$, '54000');
select tm.as_user(:UO);

\echo '== drafts'
reset role;
create temp table ctr as select last_number from task_counters where workspace_id = '2f000000-0000-0000-0000-00000000000a';
grant select on ctr to authenticated;
set role authenticated; select tm.as_user(:UO);
insert into tk select 'd1', task_draft_save(:WA, null, 'Draft one', 'later', null, 'high', 2, 'todo', array[:E1::uuid]);
select tm.val('PASS the creator sees the draft', $q$select count(*)::text from task_draft_list()$q$, '1');
select tm.val('PASS ... with its fields', $q$select title || '/' || priority || '/' || estimated_hours || '/' || jsonb_array_length(assignees) from task_draft_list() limit 1$q$, 'Draft one/high/2/1');
reset role;
select tm.val('PASS a draft takes no task number', $q$select ((select last_number from ctr) = (select last_number from task_counters where workspace_id = '2f000000-0000-0000-0000-00000000000a'))::text$q$, 'true');
set role authenticated; select tm.as_user(:UO);
select tm.as_user(:U1);
select tm.val('PASS the assignee named in a draft hears nothing', $q$select count(*)::text from notif_list(100) where payload->>'title' = 'Draft one'$q$, '0');
select tm.state('PASS ... and cannot save drafts (not a manager)', format($q$select task_draft_save(%L, null, 'x', 'y')$q$, :WA), '42501');
select tm.val('PASS ... and sees no drafts', $q$select count(*)::text from task_draft_list()$q$, '0');
select tm.as_user(:UM);
select tm.val('PASS another Admin does not see the draft', $q$select count(*)::text from task_draft_list()$q$, '0');
select tm.state('PASS ... cannot change it', format($q$select task_draft_save(%L, (select id from tk where k='d1'), 'taken', 'over')$q$, :WA), '42501');
select tm.state('PASS ... cannot delete it', $q$select task_draft_delete((select id from tk where k='d1'))$q$, '42501');
select tm.state('PASS ... cannot publish it', $q$select task_draft_publish((select id from tk where k='d1'))$q$, '42501');
select tm.as_user(:UT);
select tm.state('PASS another organisation cannot save a draft in the workspace', format($q$select task_draft_save(%L, null, 'x', 'y')$q$, :WA), '42501');
select tm.val('PASS ... and sees none', $q$select count(*)::text from task_draft_list()$q$, '0');
select tm.as_user(:UX);
select tm.state('PASS someone outside the workspace cannot save a draft', format($q$select task_draft_save(%L, null, 'x', 'y')$q$, :WA), '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot list drafts', $q$select * from task_draft_list()$q$, '42501');
reset role; set role authenticated; select tm.as_user(:UO);
select tm.val('PASS the creator edits the draft', format($q$select (task_draft_save(%L, (select id from tk where k='d1'), 'Draft one v2', 'later still', null, 'low', null, 'in_progress', array['ef000000-0000-0000-0000-000000000001'::uuid, 'ef000000-0000-0000-0000-000000000002'::uuid]) = (select id from tk where k='d1'))::text$q$, :WA), 'true');
select tm.val('PASS ... the list shows the new fields', $q$select title || '/' || priority || '/' || status || '/' || cardinality(assignee_ids) from task_draft_list() limit 1$q$, 'Draft one v2/low/in_progress/2');
select tm.state('PASS an unknown draft priority is refused', format($q$select task_draft_save(%L, null, 'x', 'y', null, 'critical')$q$, :WA), '22023');
select tm.state('PASS a draft cannot start In review', format($q$select task_draft_save(%L, null, 'x', 'y', null, 'medium', null, 'in_review')$q$, :WA), '22023');
select tm.state('PASS a draft estimate must be sensible', format($q$select task_draft_save(%L, null, 'x', 'y', null, 'medium', 2000)$q$, :WA), '22023');
select tm.state('PASS a draft title is at most 120 characters', format($q$select task_draft_save(%L, null, repeat('x', 121), 'y')$q$, :WA), '22023');
select tm.state('PASS a draft has at most 10 assignees', format($q$select task_draft_save(%L, null, 'x', 'y', null, 'medium', null, 'todo', array(select gen_random_uuid() from generate_series(1, 11)))$q$, :WA), '22023');
-- publishing needs everything
insert into tk select 'd2', task_draft_save(:WA, null, '', 'no title', null, 'medium', null, 'todo', array[:E1::uuid]);
select tm.state('PASS a draft without a title cannot be published', $q$select task_draft_publish((select id from tk where k='d2'))$q$, '22023');
insert into tk select 'd3', task_draft_save(:WA, null, 'No assignee', 'text', null, 'medium', null, 'todo', '{}');
select tm.state('PASS ... nor one without an assignee', $q$select task_draft_publish((select id from tk where k='d3'))$q$, '22023');
insert into tk select 'd4', task_draft_save(:WA, null, 'Past deadline', 'text', now() - interval '1 day', 'medium', null, 'todo', array[:E1::uuid]);
select tm.state('PASS ... nor one whose deadline has passed', $q$select task_draft_publish((select id from tk where k='d4'))$q$, '22023');
insert into tk select 'd5', task_draft_save(:WA, null, 'Self assigned', 'text', null, 'medium', null, 'todo', array[:EO::uuid]);
select tm.state('PASS ... nor one that assigns the author', $q$select task_draft_publish((select id from tk where k='d5'))$q$, '42501');
select tm.val('PASS (a refused publish keeps the draft)', $q$select count(*)::text from task_draft_list() where title in ('Past deadline', 'Self assigned', 'No assignee', '')$q$, '4');
insert into tk select 'dp', task_draft_publish((select id from tk where k='d1'));
select tm.val('PASS publishing makes a task with the draft''s fields', $q$select (d->>'title') || '/' || (d->>'priority') || '/' || (d->>'status') || '/' || jsonb_array_length(d->'assignees') from (select task_detail((select id from tk where k='dp')) d) x$q$, 'Draft one v2/low/in_progress/2');
select tm.val('PASS ... it has the next number', $q$select task_detail((select id from tk where k='dp'))->>'task_number'$q$, '11');
select tm.val('PASS ... and the draft is gone', $q$select count(*)::text from task_draft_list() where title = 'Draft one v2'$q$, '0');
select tm.as_user(:U1);
select tm.val('PASS only now is the assignee told', $q$select count(*)::text from notif_list(100) where kind = 'task_assigned' and payload->>'title' = 'Draft one v2'$q$, '1');
select tm.as_user(:UO);
select tm.val('PASS the creator deletes a draft', $q$select task_draft_delete((select id from tk where k='d2'))::text$q$, '');
select tm.state('PASS ... and cannot delete it twice', $q$select task_draft_delete((select id from tk where k='d2'))$q$, '42501');
select tm.val('PASS no draft ever appears in a task list or a count', $q$select count(*)::text from task_list_all('managed', null, null, null, 'newest', 100, 0) where title in ('Past deadline', 'Self assigned', 'No assignee')$q$, '0');
do $$ begin for i in 1..60 loop begin perform task_draft_save('2f000000-0000-0000-0000-00000000000a', null, 'bulk ' || i); exception when sqlstate '22023' then exit; end; end loop; end $$;
select tm.val('PASS at most 50 drafts per workspace', $q$select count(*)::text from task_draft_list('2f000000-0000-0000-0000-00000000000a')$q$, '50');
reset role;
delete from public.task_drafts;
set role authenticated; select tm.as_user(:UO);

\echo '== job title'
select tm.as_user(:U1);
select tm.val('PASS a person sets their job title', $q$select profile_set_job_title('Product Designer')->>'job_title'$q$, 'Product Designer');
select tm.val('PASS ... profile_get returns it', $q$select profile_get()->>'job_title'$q$, 'Product Designer');
select tm.as_user(:UO);
select tm.val('PASS people who may see the person see the title', format($q$select job_title from profile_names(%L) where employee_id = %L$q$, :WA, :E1), 'Product Designer');
select tm.as_user(:U1);
select tm.state('PASS a title of 81 characters is refused', $q$select profile_set_job_title(repeat('x', 81))$q$, '22023');
select tm.state('PASS a control character is refused', $q$select profile_set_job_title('a' || chr(7))$q$, '22023');
select tm.val('PASS a blank title clears it', $q$select (profile_set_job_title('  ')->>'job_title' is null)::text$q$, 'true');
reset role; set role anon;
select tm.state('PASS anonymous cannot set one', $q$select profile_set_job_title('x')$q$, '42501');
reset role; set role authenticated; select tm.as_user(:UO);

\echo '== archived workspaces are read-only for all of it'
reset role; update public.workspaces set archived_at = now() where id = '2f000000-0000-0000-0000-00000000000a';
set role authenticated; select tm.as_user(:UO);
select tm.state('PASS no edit', $q$select task_update((select id from tk where k='t2'), p_priority => 'urgent')$q$, '55000');
select tm.state('PASS no delete', $q$select task_delete((select id from tk where k='t2'))$q$, '55000');
select tm.state('PASS no assignee added', format($q$select task_assignee_add((select id from tk where k='t2'), %L)$q$, :E3), '55000');
select tm.state('PASS no assignee removed', format($q$select task_assignee_remove((select id from tk where k='t10'), %L)$q$, :E2), '55000');
select tm.state('PASS no comment', $q$select task_comment_add((select id from tk where k='t9'), 'late')$q$, '55000');
select tm.state('PASS no draft', format($q$select task_draft_save(%L, null, 'x', 'y')$q$, :WA), '55000');
select tm.val('PASS ... but reading still works', $q$select count(*)::text from task_comment_list((select id from tk where k='t9'), 100)$q$, '22');
reset role; update public.workspaces set archived_at = null where id = '2f000000-0000-0000-0000-00000000000a';
set role authenticated; select tm.as_user(:UO);

\echo '== no client privilege on the new tables, and the internals are not callable'
select tm.state('PASS task_comments is closed to clients', $q$select * from task_comments$q$, '42501');
select tm.state('PASS task_drafts is closed to clients', $q$select * from task_drafts$q$, '42501');
select tm.state('PASS task_deletions is closed to clients', $q$select * from task_deletions$q$, '42501');
select tm.state('PASS task_counters is closed to clients', $q$select * from task_counters$q$, '42501');
select tm.state('PASS the guard functions are not callable', $q$select tasks_guard()$q$, '42501');
select tm.state('PASS ... nor the notification trigger', $q$select notif_from_comment()$q$, '42501');
reset role; set role anon;
select tm.state('PASS anonymous cannot create a task either', $q$select task_create('2f000000-0000-0000-0000-00000000000a', 'ef000000-0000-0000-0000-000000000001', 'x', 'y')$q$, '42501');
select tm.state('PASS ... nor list drafts or comments', $q$select * from task_comment_list('00000000-0000-0000-0000-000000000000')$q$, '42501');
reset role;
-- the grant layer itself (the functions also refuse anonymous callers on their own)
select tm.val('PASS no client function of this migration is executable by anonymous', $q$select count(*)::text from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname in ('task_create','task_update','task_delete','task_assignee_add','task_assignee_remove','task_comment_add','task_comment_list','task_draft_save','task_draft_list','task_draft_delete','task_draft_publish','profile_set_job_title','profile_get','profile_names','task_list','task_list_all','task_detail') and has_function_privilege('anon', p.oid, 'execute')$q$, '0');
select tm.val('PASS all 17 are executable by signed-in users', $q$select count(*)::text from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname in ('task_create','task_update','task_delete','task_assignee_add','task_assignee_remove','task_comment_add','task_comment_list','task_draft_save','task_draft_list','task_draft_delete','task_draft_publish','profile_set_job_title','profile_get','profile_names','task_list','task_list_all','task_detail') and has_function_privilege('authenticated', p.oid, 'execute')$q$, '17');
select tm.val('PASS the trigger helpers are executable by nobody', $q$select count(*)::text from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname in ('tasks_number_assign','tasks_guard','tasks_append_only','tasks_no_delete','notif_from_comment','notif_from_task_event') and (has_function_privilege('anon', p.oid, 'execute') or has_function_privilege('authenticated', p.oid, 'execute'))$q$, '0');
\echo 'task_management_isolation: done'
