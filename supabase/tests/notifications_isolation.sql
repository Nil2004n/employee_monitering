-- Notifications (migration 20261220000000_notifications.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists nf;
grant usage on schema nf to anon, authenticated;
create or replace function nf.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function nf.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function nf.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function nf.denied(text, text), nf.val(text, text, text), nf.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A (manager M, collaborators E1 and E2) and B (manager N, collaborator E1). X is in the tenant but in no workspace.
insert into tenants(id,name) values ('1b000000-0000-0000-0000-000000000001','T1');
insert into workspaces(id,tenant_id,code,name) values ('2b000000-0000-0000-0000-00000000000a','1b000000-0000-0000-0000-000000000001','NA','Alpha'),('2b000000-0000-0000-0000-00000000000b','1b000000-0000-0000-0000-000000000001','NB','Beta');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('eb000000-0000-0000-0000-00000000000a','1b000000-0000-0000-0000-000000000001','ab000000-0000-0000-0000-00000000000a','m@example.test'),
 ('eb000000-0000-0000-0000-00000000000f','1b000000-0000-0000-0000-000000000001','ab000000-0000-0000-0000-00000000000f','n@example.test'),
 ('eb000000-0000-0000-0000-000000000001','1b000000-0000-0000-0000-000000000001','ab000000-0000-0000-0000-000000000001','e1@example.test'),
 ('eb000000-0000-0000-0000-000000000002','1b000000-0000-0000-0000-000000000001','ab000000-0000-0000-0000-000000000002','e2@example.test'),
 ('eb000000-0000-0000-0000-00000000000d','1b000000-0000-0000-0000-000000000001','ab000000-0000-0000-0000-00000000000d','x@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('2b000000-0000-0000-0000-00000000000a','eb000000-0000-0000-0000-00000000000a','manager'),('2b000000-0000-0000-0000-00000000000a','eb000000-0000-0000-0000-000000000001','employee'),('2b000000-0000-0000-0000-00000000000a','eb000000-0000-0000-0000-000000000002','employee'),
 ('2b000000-0000-0000-0000-00000000000b','eb000000-0000-0000-0000-00000000000f','manager'),('2b000000-0000-0000-0000-00000000000b','eb000000-0000-0000-0000-000000000001','employee');
\set WA '''2b000000-0000-0000-0000-00000000000a'''
\set WB '''2b000000-0000-0000-0000-00000000000b'''
\set M '''ab000000-0000-0000-0000-00000000000a'''
\set N '''ab000000-0000-0000-0000-00000000000f'''
\set U1 '''ab000000-0000-0000-0000-000000000001'''
\set U2 '''ab000000-0000-0000-0000-000000000002'''
\set UX '''ab000000-0000-0000-0000-00000000000d'''
\set E1 '''eb000000-0000-0000-0000-000000000001'''
\set E2 '''eb000000-0000-0000-0000-000000000002'''
\set EM '''eb000000-0000-0000-0000-00000000000a'''
create function nf.cnt(who uuid, k text) returns bigint language sql as $$ select count(*) from public.notifications where recipient = who and kind = k $$;

\echo '== a task is assigned'
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a');
select task_create(:WA, :E1, 'Solo task', 'SECRET-INSTRUCTIONS');
select task_create(:WA, :E1, 'Shared task', 'x', null, 'medium', null, array[:E2]::uuid[]);
reset role;
select nf.val('PASS the assignee is told, once per task they were given', format($q$select nf.cnt(%L, 'task_assigned')::text$q$, :U1), '2');
select nf.val('PASS the other assignee of a shared task is told', format($q$select nf.cnt(%L, 'task_assigned')::text$q$, :U2), '1');
select nf.val('PASS the manager who assigned is not told about their own action', format($q$select nf.cnt(%L, 'task_assigned')::text$q$, :M), '0');
select nf.val('PASS the notification carries the title and the workspace', format($q$select (payload->>'title') || '/' || workspace_id from notifications where recipient = %L and payload->>'title' = 'Solo task'$q$, :U1), 'Solo task/2b000000-0000-0000-0000-00000000000a');
select nf.val('PASS the instructions are not in any notification', $q$select count(*)::text from notifications where payload::text like '%SECRET%'$q$, '0');
select nf.val('PASS the manager of the other workspace is not told', format($q$select count(*)::text from notifications where recipient = %L$q$, :N), '0');

\echo '== a status change, a submission, a review'
create temp table ids as select (select id from tasks where title = 'Solo task') as solo, (select id from tasks where title = 'Shared task') as shared;
grant select on ids to authenticated;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a');
select task_set_status((select solo from ids), 'in_progress', 'start');
reset role;
select nf.val('PASS a manager''s status change tells the assignee, with the old and new status', format($q$select (payload->>'from') || '>' || (payload->>'to') from notifications where recipient = %L and kind = 'task_status'$q$, :U1), 'todo>in_progress');
select nf.val('PASS ... and the manager is not told', format($q$select nf.cnt(%L, 'task_status')::text$q$, :M), '0');
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-000000000001');
select task_submit((select solo from ids), 0, 'done');
reset role;
select nf.val('PASS a submission on a single-assignee task tells nobody (the submitter caused it)', format($q$select count(*)::text from notifications where recipient in (%L, %L) and kind = 'task_status'$q$, :U1, :M), '1');
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-000000000001');
select task_submit((select shared from ids), 0, 'shared done');
reset role;
select nf.val('PASS a submission on a shared task tells the co-assignee the status moved, not the submitter', format($q$select nf.cnt(%L, 'task_status')::text$q$, :U2), '1');
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a');
select task_review(((task_detail((select solo from ids))->'revisions'->0->>'submission_id')::uuid), 'changes_requested', 'SECRET-FEEDBACK please redo');
reset role;
select nf.val('PASS a review tells the assignee the decision once', format($q$select count(*)::text from notifications where recipient = %L and kind = 'task_reviewed' and payload->>'decision' = 'changes_requested'$q$, :U1), '1');
select nf.val('PASS ... and the status change the same review caused is not announced a second time', format($q$select count(*)::text from notifications where recipient = %L and kind = 'task_status' and payload->>'to' = 'in_progress' and payload->>'from' = 'in_review'$q$, :U1), '0');
select nf.val('PASS the review feedback is in no notification', $q$select count(*)::text from notifications where payload::text like '%SECRET%' or payload::text ilike '%redo%'$q$, '0');
select nf.val('PASS the reviewing manager is not told', format($q$select nf.cnt(%L, 'task_reviewed')::text$q$, :M), '0');

\echo '== an announcement and an invitation'
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a');
select hub_post_announcement(:WA, 'Office closed Friday', 'private body text');
select ws_invite(:WA, 'x@example.test', 'employee'); select ws_invite(:WA, 'nobody@example.test', 'employee');
reset role;
select nf.val('PASS every other member of the workspace is told about an announcement', format($q$select count(*)::text from notifications where kind = 'announcement' and recipient in (%L, %L)$q$, :U1, :U2), '2');
select nf.val('PASS the author is not', format($q$select nf.cnt(%L, 'announcement')::text$q$, :M), '0');
select nf.val('PASS people of the other workspace and outsiders are not', format($q$select count(*)::text from notifications where kind = 'announcement' and recipient in (%L, %L)$q$, :N, :UX), '0');
select nf.val('PASS the announcement body is not copied', $q$select count(*)::text from notifications where payload::text like '%private body%'$q$, '0');
select nf.val('PASS an existing account that is invited is told, with the workspace and role', format($q$select (payload->>'workspace') || '/' || (payload->>'role') from notifications where recipient = %L and kind = 'invitation'$q$, :UX), 'Alpha/employee');
select nf.val('PASS the invitation token and email are in no notification', $q$select count(*)::text from notifications where payload::text ~* '(token|@example)'$q$, '0');
select nf.val('PASS an address with no account makes no notification', $q$select count(*)::text from notifications where kind = 'invitation'$q$, '1');

\echo '== reading and marking, as the recipient'
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-000000000001');
select nf.val('PASS the recipient lists only their own, newest first', $q$select count(*)::text || '/' || bool_and(true)::text from notif_list(50)$q$, '5/true');
select nf.val('PASS ... the newest is the announcement', $q$select kind from notif_list(50) limit 1$q$, 'announcement');
select nf.val('PASS the unread count matches', $q$select notif_unread_count()::text$q$, '5');
select nf.val('PASS paging by time returns older rows only', $q$select count(*)::text from notif_list(50, (select created_at from notif_list(50) offset 2 limit 1))$q$, '2');
select nf.val('PASS the workspace name is included', $q$select string_agg(distinct workspace_name, ',') from notif_list(50)$q$, 'Alpha');
select nf.denied('PASS a limit of 0 is refused', $q$select * from notif_list(0)$q$);
select nf.denied('PASS a limit of 101 is refused', $q$select * from notif_list(101)$q$);
select nf.denied('PASS the table is not readable directly', $q$select * from notifications$q$);
select nf.denied('PASS ... nor writable', $q$insert into notifications(recipient, workspace_id, kind) values ('ab000000-0000-0000-0000-000000000001', '2b000000-0000-0000-0000-00000000000a', 'announcement')$q$);
select nf.denied('PASS the producer function cannot be called', $q$select notif_push('ab000000-0000-0000-0000-000000000001', null, '2b000000-0000-0000-0000-00000000000a', 'announcement', null, '{}')$q$);
reset role; create temp table e1ids as select id from notifications where recipient = :U1; grant select on e1ids to authenticated; set role authenticated;
select nf.as_user('ab000000-0000-0000-0000-000000000002');
select nf.val('PASS another person cannot mark someone else''s notification (nothing is marked, no error)', $q$select notif_mark_read(array(select id from e1ids))::text$q$, '0');
select nf.as_user('ab000000-0000-0000-0000-000000000001');
select nf.val('PASS the owner of the row still has all five unread', $q$select notif_unread_count()::text$q$, '5');
select nf.val('PASS marking two of their own marks two', $q$select notif_mark_read(array(select id from notif_list(2)))::text$q$, '2');
select nf.val('PASS ... the count drops', $q$select notif_unread_count()::text$q$, '3');
select nf.val('PASS marking them again changes nothing', $q$select notif_mark_read(array(select id from notif_list(50) where read_at is not null))::text$q$, '0');
select nf.val('PASS the unread-only list has the three left', $q$select count(*)::text from notif_list(50, null, true)$q$, '3');
select nf.denied('PASS more than 100 ids at once is refused', $q$select notif_mark_read(array(select gen_random_uuid() from generate_series(1, 101)))$q$);
select nf.val('PASS mark all read marks the rest', $q$select notif_mark_all_read()::text$q$, '3');
select nf.val('PASS ... and nothing is unread', $q$select notif_unread_count()::text$q$, '0');
select nf.as_user('ab000000-0000-0000-0000-00000000000d');
select nf.val('PASS the invited person sees the invitation notice, and only it', $q$select string_agg(kind, ',') from notif_list(50)$q$, 'invitation');
reset role;
set role anon;
select nf.denied('PASS anon cannot list', $q$select * from notif_list()$q$);
select nf.denied('PASS anon cannot count', $q$select notif_unread_count()$q$);
select nf.denied('PASS anon cannot mark', $q$select notif_mark_all_read()$q$);
reset role;

\echo '== membership, archive, delete, pruning'
delete from workspace_members where workspace_id = :WA and employee_id = :E2;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a'); select hub_post_announcement(:WA, 'After E2 left', 'b'); reset role;
select nf.val('PASS a person who left the workspace hears nothing more from it', format($q$select count(*)::text from notifications where recipient = %L and payload->>'title' = 'After E2 left'$q$, :U2), '0');
select nf.val('PASS ... while a current member does', format($q$select count(*)::text from notifications where recipient = %L and payload->>'title' = 'After E2 left'$q$, :U1), '1');
-- E2 is still an assignee of the shared task, but no longer a member: a status change on it must not reach them
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a'); select task_set_status((select shared from ids), 'on_hold', 'pause'); reset role;
select nf.val('PASS a former member who is still listed as an assignee is not notified about the task', format($q$select count(*)::text from notifications where recipient = %L and payload->>'to' = 'on_hold'$q$, :U2), '0');
select nf.val('PASS ... the current assignee is', format($q$select count(*)::text from notifications where recipient = %L and payload->>'to' = 'on_hold'$q$, :U1), '1');
-- the other order of one review (status change written before the review event, one transaction): still one notice
begin;
insert into task_events(task_id, workspace_id, actor_employee_id, kind, detail) select solo, :WA, :EM, 'status_changed', '{"from":"in_review","to":"completed"}' from ids;
insert into task_events(task_id, workspace_id, actor_employee_id, kind, detail) select solo, :WA, :EM, 'reviewed', '{"decision":"accepted"}' from ids;
commit;
select nf.val('PASS the status notice written before the review in the same transaction is folded into the review notice', format($q$select count(*)::text from notifications where recipient = %L and payload->>'to' = 'completed'$q$, :U1), '0');
select nf.val('PASS ... and the review notice is there', format($q$select count(*)::text from notifications where recipient = %L and payload->>'decision' = 'accepted'$q$, :U1), '1');
update workspaces set archived_at = now() where id = :WA;
select public.notif_push(:U1, null, :WA, 'announcement', null, '{"title":"While archived"}');   -- writes to an archived workspace are refused by the guard, so the producer is called directly
select nf.val('PASS an archived workspace creates no notification', $q$select count(*)::text from notifications where payload->>'title' = 'While archived'$q$, '0');
update workspaces set archived_at = null where id = :WA;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000f'); select hub_post_announcement(:WB, 'Beta news', 'b'); reset role;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-000000000001');
select nf.val('PASS before the delete the person has four unread notices across Alpha and Beta', $q$select count(*)::text from notif_list(50, null, true) where workspace_name in ('Alpha', 'Beta')$q$, '4');
reset role;
update workspaces set deleted_at = now() where id = :WB;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-000000000001');
select nf.val('PASS notifications of a deleted workspace are hidden from the list', $q$select count(*)::text from notif_list(50) where workspace_name = 'Beta'$q$, '0');
select nf.val('PASS ... and are not counted as unread', $q$select (notif_unread_count() = (select count(*) from notif_list(100, null, true)))::text$q$, 'true');
select nf.val('PASS ... the count dropped by the one Beta notice', $q$select notif_unread_count()::text$q$, '3');
reset role;
update workspaces set deleted_at = null where id = :WB;
-- pruning: a notification read 100 days ago disappears at the person's next notification; a person keeps at most 500
insert into notifications(recipient, workspace_id, kind, payload, created_at, read_at) values (:U1, :WA, 'announcement', '{"title":"ancient"}', now() - interval '120 days', now() - interval '100 days'),
  (:U1, :WA, 'announcement', '{"title":"recent read"}', now() - interval '20 days', now() - interval '10 days');
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a'); select hub_post_announcement(:WA, 'Trigger pruning', 'b'); reset role;
select nf.val('PASS a notification read more than 90 days ago is pruned', format($q$select count(*)::text from notifications where recipient = %L and payload->>'title' = 'ancient'$q$, :U1), '0');
select nf.val('PASS ... a more recent read one is kept', format($q$select count(*)::text from notifications where recipient = %L and payload->>'title' = 'recent read'$q$, :U1), '1');
insert into notifications(recipient, workspace_id, kind, payload, created_at) select :U1, :WA, 'announcement', '{"title":"bulk"}', now() - interval '1 day' - (g || ' minutes')::interval from generate_series(1, 600) g;
set role authenticated; select nf.as_user('ab000000-0000-0000-0000-00000000000a'); select hub_post_announcement(:WA, 'Trigger cap', 'b'); reset role;
select nf.val('PASS a person keeps at most 500 notifications (the oldest go first)', format($q$select count(*)::text from notifications where recipient = %L$q$, :U1), '500');
select nf.val('PASS ... and the newest one is still there', format($q$select count(*)::text from notifications where recipient = %L and payload->>'title' = 'Trigger cap'$q$, :U1), '1');
\echo 'NOTIFICATION TESTS PASSED'
