-- Phase 3c: tasks, submissions, reviews. Ordinary roles only for checked statements; denied writes are shown to leave the records unchanged. Any mismatch aborts.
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
-- the state of the records, taken as the table owner, to prove that refused actions changed nothing
create or replace function t.snap() returns text language sql as $$ select md5(coalesce((select string_agg(to_jsonb(x)::text, '|' order by id) from public.tasks x),'') || coalesce((select string_agg(to_jsonb(x)::text, '|' order by id) from public.task_submissions x),'') || coalesce((select string_agg(to_jsonb(x)::text, '|' order by id) from public.task_reviews x),'')) $$;

-- T1: WA (manager M; employees E1, E2), WB (manager X; employees M, E1). T2: WC (O).
insert into tenants(id,name) values ('17000000-0000-0000-0000-000000000001','T1'),('17000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('27000000-0000-0000-0000-00000000000a','17000000-0000-0000-0000-000000000001','KA','A'),('27000000-0000-0000-0000-00000000000b','17000000-0000-0000-0000-000000000001','KB','B'),('27000000-0000-0000-0000-00000000000c','17000000-0000-0000-0000-000000000002','KC','C');
insert into workspace_settings(workspace_id,timezone) values ('27000000-0000-0000-0000-00000000000a','Europe/Berlin');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e7000000-0000-0000-0000-00000000000a','17000000-0000-0000-0000-000000000001','a7000000-0000-0000-0000-00000000000a','m@example.test'),('e7000000-0000-0000-0000-000000000001','17000000-0000-0000-0000-000000000001','a7000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e7000000-0000-0000-0000-000000000002','17000000-0000-0000-0000-000000000001','a7000000-0000-0000-0000-000000000002','e2@example.test'),('e7000000-0000-0000-0000-00000000000d','17000000-0000-0000-0000-000000000001','a7000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e7000000-0000-0000-0000-00000000000e','17000000-0000-0000-0000-000000000002','a7000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('27000000-0000-0000-0000-00000000000a','e7000000-0000-0000-0000-00000000000a','manager'),('27000000-0000-0000-0000-00000000000a','e7000000-0000-0000-0000-000000000001','employee'),('27000000-0000-0000-0000-00000000000a','e7000000-0000-0000-0000-000000000002','employee'),
 ('27000000-0000-0000-0000-00000000000b','e7000000-0000-0000-0000-00000000000a','employee'),('27000000-0000-0000-0000-00000000000b','e7000000-0000-0000-0000-000000000001','employee'),('27000000-0000-0000-0000-00000000000b','e7000000-0000-0000-0000-00000000000d','manager'),
 ('27000000-0000-0000-0000-00000000000c','e7000000-0000-0000-0000-00000000000e','manager');
insert into devices(id,tenant_id,employee_id,hostname) values ('d7000000-0000-0000-0000-000000000001','17000000-0000-0000-0000-000000000001','e7000000-0000-0000-0000-000000000001','d1'),('d7000000-0000-0000-0000-000000000002','17000000-0000-0000-0000-000000000001','e7000000-0000-0000-0000-000000000002','d2');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5a700000-0000-0000-0000-000000000001','17000000-0000-0000-0000-000000000001','27000000-0000-0000-0000-00000000000a','e7000000-0000-0000-0000-000000000001','d7000000-0000-0000-0000-000000000001','2026-04-10 08:00+00','2026-04-10 09:00+00'),
 ('5a700000-0000-0000-0000-000000000002','17000000-0000-0000-0000-000000000001','27000000-0000-0000-0000-00000000000b','e7000000-0000-0000-0000-000000000001','d7000000-0000-0000-0000-000000000001','2026-04-10 08:00+00','2026-04-10 09:00+00'),
 ('5a700000-0000-0000-0000-000000000003','17000000-0000-0000-0000-000000000001','27000000-0000-0000-0000-00000000000a','e7000000-0000-0000-0000-000000000002','d7000000-0000-0000-0000-000000000002','2026-04-10 08:00+00','2026-04-10 09:00+00');
\set WA '''27000000-0000-0000-0000-00000000000a'''
\set WB '''27000000-0000-0000-0000-00000000000b'''
\set E1 '''e7000000-0000-0000-0000-000000000001'''
\set E2 '''e7000000-0000-0000-0000-000000000002'''
\set EM '''e7000000-0000-0000-0000-00000000000a'''
\set EX '''e7000000-0000-0000-0000-00000000000d'''
\echo '== no client privilege on the tables; no function for anonymous callers'
select t.val('PASS the three tables carry no privilege for any client role', $q$select count(*)::text from information_schema.role_table_grants where table_name in ('tasks','task_submissions','task_reviews') and grantee in ('anon','authenticated')$q$, '0');
select t.val('PASS row-level security is on for all three', $q$select count(*)::text from pg_class where oid in ('public.tasks'::regclass,'public.task_submissions'::regclass,'public.task_reviews'::regclass) and relrowsecurity$q$, '3');
set role anon; select t.as_user('');
select t.denied('PASS anonymous: task_list', format('select * from task_list(%L)', :WA)); select t.denied('PASS anonymous: task_detail', $q$select task_detail('99999999-9999-9999-9999-999999999999')$q$);
select t.denied('PASS anonymous: task_create', format($q$select task_create(%L,%L,'t','i')$q$, :WA, :E1)); select t.denied('PASS anonymous: task_submit', $q$select task_submit('99999999-9999-9999-9999-999999999999',0,'n')$q$);
select t.denied('PASS anonymous: task_review', $q$select task_review('99999999-9999-9999-9999-999999999999','accepted')$q$);
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.denied('PASS even a manager cannot select the tables directly', 'select * from tasks'); select t.denied('PASS ... nor insert', format($q$insert into tasks(workspace_id,assignee_employee_id,created_by_employee_id,title,instructions) values (%L,%L,%L,'t','i')$q$, :WA, :E1, :EM));
select t.denied('PASS ... nor read submissions or reviews', 'select * from task_submissions'); select t.denied('PASS ... nor reviews', 'select * from task_reviews');
select t.denied('PASS internal helpers are not executable by clients', $q$select task_links_ok('[]')$q$);
\echo '== a manager publishes a task'
select t.denied('PASS an assignee who is not a member of the workspace is refused', format($q$select task_create(%L,%L,'t','i')$q$, :WA, :EX));
select t.denied('PASS a task cannot be assigned to its author', format($q$select task_create(%L,%L,'t','i')$q$, :WA, :EM));
select t.denied('PASS a manager cannot publish in a workspace where they are only an employee (B)', format($q$select task_create(%L,%L,'t','i')$q$, :WB, :E1));
select t.denied('PASS an empty title is refused', format($q$select task_create(%L,%L,'   ','i')$q$, :WA, :E1)); select t.denied('PASS a 121-character title is refused', format($q$select task_create(%L,%L,repeat('x',121),'i')$q$, :WA, :E1));
select t.denied('PASS an instruction over 5000 characters is refused', format($q$select task_create(%L,%L,'t',repeat('x',5001))$q$, :WA, :E1)); select t.denied('PASS a deadline in the past is refused', format($q$select task_create(%L,%L,'t','i','2020-01-01')$q$, :WA, :E1));
select t.rows('PASS M publishes a task for E1 with a deadline', format($q$select task_create(%L,%L,'Design checklist','Review the <b>checklist</b> & send notes', now() + interval '10 days')$q$, :WA, :E1), 1);
select t.rows('PASS M publishes a second task (E2) and a third (E1, no deadline)', format($q$select task_create(%L,%L,'Peer task','For E2 only')$q$, :WA, :E2), 1);
select t.rows('PASS ... third', format($q$select task_create(%L,%L,'Open task','No deadline')$q$, :WA, :E1), 1);
select t.val('PASS the manager sees all 3 tasks of A, with assignee emails', format($q$select count(*)::text from task_list(%L)$q$, :WA), '3');
select t.val('PASS filter by assignee returns that person''s task only', format($q$select string_agg(title, ',') from task_list(%L,%L)$q$, :WA, :E2), 'Peer task');
select t.denied('PASS list limit 0 refused', format('select * from task_list(%L,null,null,0)', :WA)); select t.denied('PASS list limit 101 refused', format('select * from task_list(%L,null,null,101)', :WA)); select t.denied('PASS an unknown state filter is refused', format($q$select * from task_list(%L,null,'weird')$q$, :WA));
select t.val('PASS M in B (only an employee there) sees none of A''s tasks and no tasks of others in B', format($q$select count(*)::text from task_list(%L)$q$, :WB), '0');
reset role;
\echo '== the assignee submits; stale, duplicate and malformed submissions are refused'
create temp table ids as select (select id from tasks where title='Design checklist') as t1, (select id from tasks where title='Peer task') as t2, (select id from tasks where title='Open task') as t3;
grant select on ids to authenticated;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000001');
select t.val('PASS E1 sees only their own 2 tasks', format($q$select count(*)::text from task_list(%L)$q$, :WA), '2');
select t.val('PASS the detail tells E1 they may submit and not review, and shows the workspace timezone', $q$select ((task_detail(t1))->>'can_submit')||'/'||((task_detail(t1))->>'can_review')||'/'||((task_detail(t1))->>'timezone') from ids$q$, 'true/false/Europe/Berlin');
select t.denied('PASS a stale expected revision (1 instead of 0) is refused', $q$select task_submit(t1, 1, 'n') from ids$q$);
select t.denied('PASS an empty note is refused', $q$select task_submit(t1, 0, '   ') from ids$q$);
select t.denied('PASS an http link is refused', $q$select task_submit(t1, 0, 'n', '["http://example.org"]') from ids$q$); select t.denied('PASS a javascript: link is refused', $q$select task_submit(t1, 0, 'n', '["javascript:alert(1)"]') from ids$q$);
select t.denied('PASS a data: link is refused', $q$select task_submit(t1, 0, 'n', '["data:text/html,<script>1</script>"]') from ids$q$); select t.denied('PASS a link with a space or markup is refused', $q$select task_submit(t1, 0, 'n', '["https://a b.c"]') from ids$q$);
select t.denied('PASS more than 5 links are refused', $q$select task_submit(t1, 0, 'n', '["https://a.example","https://b.example","https://c.example","https://d.example","https://e.example","https://f.example"]') from ids$q$);
select t.denied('PASS a non-string link is refused', $q$select task_submit(t1, 0, 'n', '[1]') from ids$q$);
select t.denied('PASS a session that belongs to someone else cannot be attached', $q$select task_submit(t1, 0, 'n', '[]', '5a700000-0000-0000-0000-000000000003') from ids$q$);
select t.denied('PASS a session of E1 in another workspace cannot be attached', $q$select task_submit(t1, 0, 'n', '[]', '5a700000-0000-0000-0000-000000000002') from ids$q$);
select t.denied('PASS E1 cannot submit a task assigned to E2', $q$select task_submit(t2, 0, 'n') from ids$q$);
select t.rows('PASS E1 submits revision 1 with an https link and an optional session', $q$select task_submit(t1, 0, 'First draft <script>alert(1)</script>', '["https://example.org/work?id=1"]', '5a700000-0000-0000-0000-000000000001') from ids$q$, 1);
select t.val('PASS the task is now submitted with revision count 1', $q$select ((task_detail(t1))->>'state')||'/'||((task_detail(t1))->>'revision_count') from ids$q$, 'submitted/1');
select t.denied('PASS a duplicate submit while waiting for review is refused', $q$select task_submit(t1, 1, 'again') from ids$q$);
select t.val('PASS markup in a note is stored as text', $q$select ((task_detail(t1))->'revisions'->0->>'note') from ids$q$, 'First draft <script>alert(1)</script>');
select t.rows('PASS E1 can submit the open task without any session, telemetry or rating', $q$select task_submit(t3, 0, 'Done: nothing monitored') from ids$q$, 1);
reset role;
\echo '== the peer, outsiders and the other tenant see nothing of these tasks'
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000002');
select t.val('PASS peer E2 lists only their own task', format($q$select string_agg(title, ',') from task_list(%L)$q$, :WA), 'Peer task');
select t.denied('PASS peer E2 cannot read E1''s task', $q$select task_detail(t1) from ids$q$); select t.denied('PASS ... cannot submit to it', $q$select task_submit(t1, 1, 'x') from ids$q$);
select t.denied('PASS ... cannot review E1''s submission (no access to the submission table either)', $q$select task_review('99999999-9999-9999-9999-999999999999','accepted')$q$);
reset role;
create temp table subs as select (select id from task_submissions where task_id=(select t1 from ids) and revision=1) as s1;
grant select on subs to authenticated;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000002');
select t.denied('PASS peer E2 cannot review E1''s submission', $q$select task_review(s1,'accepted') from subs$q$);
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000d');
select t.denied('PASS X (manager of B) cannot list A''s tasks', format('select * from task_list(%L)', :WA)); select t.denied('PASS ... cannot read one by id', $q$select task_detail(t1) from ids$q$);
select t.denied('PASS ... cannot review it', $q$select task_review(s1,'accepted') from subs$q$); select t.denied('PASS ... cannot publish in A', format($q$select task_create(%L,%L,'x','y')$q$, :WA, :E1));
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000e');
select t.denied('PASS the other tenant cannot read a task', $q$select task_detail(t1) from ids$q$); select t.denied('PASS ... or review', $q$select task_review(s1,'accepted') from subs$q$); select t.denied('PASS ... or list', format('select * from task_list(%L)', :WA));
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-0000000000ff');
select t.denied('PASS a signed-in user with no employee record: list', format('select * from task_list(%L)', :WA)); select t.denied('PASS ... detail', $q$select task_detail(t1) from ids$q$);
reset role;
\echo '== review: the assignee cannot review; a manager decides once on the latest revision'
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000001');
select t.denied('PASS the assignee cannot review their own submission', $q$select task_review(s1,'accepted') from subs$q$);
reset role;
create temp table snap0 as select t.snap() as h; 
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.denied('PASS asking for changes without a reason is refused', $q$select task_review(s1,'changes_requested') from subs$q$); select t.denied('PASS an unknown decision is refused', $q$select task_review(s1,'maybe','x') from subs$q$);
select t.val('PASS the manager sees the submission, its link and no review yet; can_review is true', $q$select ((task_detail(t1))->'revisions'->0->'links'->>0)||'/'||coalesce((task_detail(t1))->'revisions'->0->>'review','none')||'/'||((task_detail(t1))->>'can_review') from ids$q$, 'https://example.org/work?id=1/none/true');
reset role;
select t.val('PASS the refused reviews changed nothing', $q$select (t.snap() = (select h from snap0))::text$q$, 'true');
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.rows('PASS M requests changes with private feedback', $q$select task_review(s1,'changes_requested','Please add the accessibility notes <i>today</i>') from subs$q$, 1);
select t.val('PASS the task is changes_requested and cannot be reviewed again', $q$select ((task_detail(t1))->>'state')||'/'||((task_detail(t1))->>'can_review') from ids$q$, 'changes_requested/false');
select t.denied('PASS a duplicate review of the same submission is refused', $q$select task_review(s1,'accepted') from subs$q$);
select t.val('PASS the decision was not overwritten by the refused duplicate', $q$select ((task_detail(t1))->'revisions'->0->'review'->>'decision')||'/'||((task_detail(t1))->'revisions'->0->'review'->>'reviewer_email') from ids$q$, 'changes_requested/m@example.test');
select t.val('PASS the list shows the state but never the feedback text', format($q$select (to_jsonb(l)::text like '%%accessibility%%')::text from task_list(%L) l where title='Design checklist'$q$, :WA), 'false');
reset role;
\echo '== feedback is private; the assignee resubmits a new revision; the old one and its review are kept'
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000001');
select t.val('PASS E1 reads the feedback on their own task', $q$select ((task_detail(t1))->'revisions'->0->'review'->>'feedback') from ids$q$, 'Please add the accessibility notes <i>today</i>');
select t.denied('PASS a resubmit that does not name revision 1 is refused (stale)', $q$select task_submit(t1, 0, 'second') from ids$q$);
select t.rows('PASS E1 submits revision 2 naming revision 1', $q$select task_submit(t1, 1, 'Second draft with accessibility notes', '["https://example.org/work?id=2"]') from ids$q$, 1);
select t.val('PASS both revisions are kept, the first with its review', $q$select jsonb_array_length((task_detail(t1))->'revisions')||'/'||((task_detail(t1))->'revisions'->0->'review'->>'decision')||'/'||coalesce((task_detail(t1))->'revisions'->1->>'review','none') from ids$q$, '2/changes_requested/none');
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000002');
select t.denied('PASS peer E2 still cannot read the task or its feedback', $q$select task_detail(t1) from ids$q$);
reset role;
create temp table subs2 as select (select id from task_submissions where task_id=(select t1 from ids) and revision=2) as s2;
grant select on subs2 to authenticated;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.denied('PASS a review of the OLD revision is refused (it is no longer the one awaiting review)', $q$select task_review(s1,'accepted') from subs$q$);
select t.rows('PASS M accepts revision 2', $q$select task_review(s2,'accepted','Looks good') from subs2$q$, 1);
select t.val('PASS the task is accepted; both reviews are shown in order', $q$select ((task_detail(t1))->>'state')||'/'||((task_detail(t1))->'revisions'->0->'review'->>'decision')||'/'||((task_detail(t1))->'revisions'->1->'review'->>'decision') from ids$q$, 'accepted/changes_requested/accepted');
select t.denied('PASS an accepted task cannot be reviewed again', $q$select task_review(s2,'changes_requested','changed my mind') from subs2$q$);
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000001');
select t.denied('PASS an accepted task cannot take another submission', $q$select task_submit(t1, 2, 'late') from ids$q$);
reset role;
\echo '== records are append-only and a task is fixed after creation, even for the table owner'
select t.denied('PASS a submission cannot be edited', $q$update task_submissions set note = 'rewritten'$q$); select t.denied('PASS ... nor deleted', 'delete from task_submissions');
select t.denied('PASS a review cannot be edited', $q$update task_reviews set decision = 'accepted'$q$); select t.denied('PASS ... nor deleted', 'delete from task_reviews');
select t.denied('PASS a task''s assignee cannot be changed', format($q$update tasks set assignee_employee_id = %L$q$, :E2)); select t.denied('PASS ... nor its deadline', $q$update tasks set deadline = now()$q$); select t.denied('PASS ... nor its text', $q$update tasks set title = 'x'$q$);
\echo '== a manager who is the assignee cannot review their own work'
update workspace_members set role='manager' where workspace_id='27000000-0000-0000-0000-00000000000a' and employee_id='e7000000-0000-0000-0000-000000000002';
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.rows('PASS M assigns a task to E2, who is now also a manager', format($q$select task_create(%L,%L,'Manager task','Assigned to another manager')$q$, :WA, :E2), 1);
reset role;
create temp table mt as select id as tid from tasks where title='Manager task'; grant select on mt to authenticated;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000002');
select t.rows('PASS E2 submits it', $q$select task_submit(tid, 0, 'my own work') from mt$q$, 1);
reset role;
create temp table ms as select id as sid from task_submissions where task_id=(select tid from mt); grant select on ms to authenticated;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000002');
select t.denied('PASS E2 (a manager) cannot review their own submission', $q$select task_review(sid, 'accepted') from ms$q$);
select t.val('PASS ... so it is still waiting for review', $q$select ((task_detail(tid))->>'state')||'/'||((task_detail(tid))->>'can_review') from mt$q$, 'submitted/false');
reset role;
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.rows('PASS another manager can review it', $q$select task_review(sid, 'accepted') from ms$q$, 1);
reset role;
update workspace_members set role='employee' where workspace_id='27000000-0000-0000-0000-00000000000a' and employee_id='e7000000-0000-0000-0000-000000000002';
\echo '== manager scope across workspaces and revocation'
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.val('PASS M reads the detail of an A task', $q$select ((task_detail(t3))->>'state') from ids$q$, 'submitted');
reset role;
update workspace_members set role='employee' where workspace_id='27000000-0000-0000-0000-00000000000a' and employee_id='e7000000-0000-0000-0000-00000000000a';
set role authenticated; select t.as_user('a7000000-0000-0000-0000-00000000000a');
select t.val('PASS a demoted manager (now an employee) sees no tasks of others and cannot read a task by id', format($q$select count(*)::text from task_list(%L)$q$, :WA), '0');
select t.denied('PASS ... nor read the detail', $q$select task_detail(t3) from ids$q$);
reset role;
update workspace_members set role='manager' where workspace_id='27000000-0000-0000-0000-00000000000a' and employee_id='e7000000-0000-0000-0000-00000000000a';
delete from workspace_members where workspace_id='27000000-0000-0000-0000-00000000000a' and employee_id='e7000000-0000-0000-0000-000000000001';
set role authenticated; select t.as_user('a7000000-0000-0000-0000-000000000001');
select t.val('PASS ... but still reads their own history', $q$select ((task_detail(t1))->>'state') from ids$q$, 'accepted');
reset role;
\echo 'tasks isolation: done'
