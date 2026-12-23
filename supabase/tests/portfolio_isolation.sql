-- Phase 3d: private profile and opt-in portfolio. Ordinary roles (and anon) for checked statements. Publishing is OFF by default in the database. Any mismatch aborts.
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

-- T1: WA (manager M; employees E1, E2), WB (manager X; employee E1). T2: WC (O). E1 has an accepted task (with private feedback in its history), a submitted one and an assigned one; E2 has one.
insert into tenants(id,name) values ('18000000-0000-0000-0000-000000000001','T1'),('18000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('28000000-0000-0000-0000-00000000000a','18000000-0000-0000-0000-000000000001','PA','A'),('28000000-0000-0000-0000-00000000000b','18000000-0000-0000-0000-000000000001','PB','B'),('28000000-0000-0000-0000-00000000000c','18000000-0000-0000-0000-000000000002','PC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e8000000-0000-0000-0000-00000000000a','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-00000000000a','m-private@example.test'),('e8000000-0000-0000-0000-000000000001','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-000000000001','e1-private@example.test'),
 ('e8000000-0000-0000-0000-000000000002','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-000000000002','e2-private@example.test'),('e8000000-0000-0000-0000-00000000000d','18000000-0000-0000-0000-000000000001','a8000000-0000-0000-0000-00000000000d','x-private@example.test'),
 ('e8000000-0000-0000-0000-00000000000e','18000000-0000-0000-0000-000000000002','a8000000-0000-0000-0000-00000000000e','o-private@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-00000000000a','manager'),('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','employee'),('28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000002','employee'),
 ('28000000-0000-0000-0000-00000000000b','e8000000-0000-0000-0000-000000000001','employee'),('28000000-0000-0000-0000-00000000000b','e8000000-0000-0000-0000-00000000000d','manager'),('28000000-0000-0000-0000-00000000000c','e8000000-0000-0000-0000-00000000000e','manager');
insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,state,revision_count) values
 ('78000000-0000-0000-0000-000000000001','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-00000000000a','PRIVATE-TASK-TITLE','PRIVATE-INSTRUCTIONS','accepted',2),
 ('78000000-0000-0000-0000-000000000002','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-00000000000a','Submitted task','x','submitted',1),
 ('78000000-0000-0000-0000-000000000003','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-00000000000a','Assigned task','x','assigned',0),
 ('78000000-0000-0000-0000-000000000004','28000000-0000-0000-0000-00000000000a','e8000000-0000-0000-0000-000000000002','e8000000-0000-0000-0000-00000000000a','E2 task','x','accepted',1),
 ('78000000-0000-0000-0000-000000000005','28000000-0000-0000-0000-00000000000b','e8000000-0000-0000-0000-000000000001','e8000000-0000-0000-0000-00000000000d','B task','x','changes_requested',1);
insert into task_assignees(task_id,employee_id) select id, assignee_employee_id from tasks where not exists (select 1 from task_assignees a where a.task_id = tasks.id);   -- directly inserted tasks need their assignee rows (task_create makes them)
insert into task_submissions(id,task_id,revision,note) values ('88000000-0000-0000-0000-000000000001','78000000-0000-0000-0000-000000000001',1,'n1'),('88000000-0000-0000-0000-000000000002','78000000-0000-0000-0000-000000000001',2,'n2'),
 ('88000000-0000-0000-0000-000000000003','78000000-0000-0000-0000-000000000002',1,'n'),('88000000-0000-0000-0000-000000000004','78000000-0000-0000-0000-000000000004',1,'n'),('88000000-0000-0000-0000-000000000005','78000000-0000-0000-0000-000000000005',1,'n');
insert into task_reviews(submission_id,decision,feedback,reviewer_employee_id) values ('88000000-0000-0000-0000-000000000001','changes_requested','SECRET-FEEDBACK-TEXT','e8000000-0000-0000-0000-00000000000a'),
 ('88000000-0000-0000-0000-000000000002','accepted','ok','e8000000-0000-0000-0000-00000000000a'),('88000000-0000-0000-0000-000000000004','accepted','ok','e8000000-0000-0000-0000-00000000000a'),('88000000-0000-0000-0000-000000000005','changes_requested','fix it','e8000000-0000-0000-0000-00000000000d');
\set WA '''28000000-0000-0000-0000-00000000000a'''
\set WB '''28000000-0000-0000-0000-00000000000b'''
\set E1 '''e8000000-0000-0000-0000-000000000001'''
\set E2 '''e8000000-0000-0000-0000-000000000002'''
\set TACC '''78000000-0000-0000-0000-000000000001'''
\set TSUB '''78000000-0000-0000-0000-000000000002'''
\set TE2 '''78000000-0000-0000-0000-000000000004'''
\echo '== privileges: no table access for any client; anonymous may run exactly two functions'
select t.val('PASS the tables carry no client privilege', $q$select count(*)::text from information_schema.role_table_grants where table_name in ('portfolio_entries','portfolio_settings') and grantee in ('anon','authenticated')$q$, '0');
select t.val('PASS anonymous may execute only the two public functions', $q$select string_agg(p.proname, ',' order by p.proname) from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='public' and (p.proname like 'portfolio%' or p.proname like 'public_portfolio%' or p.proname = 'profile_history') and has_function_privilege('anon', p.oid, 'EXECUTE')$q$, 'public_portfolio_entry,public_portfolio_list');
select t.val('PASS publishing is switched off by default', $q$select (select publishing_enabled::text from portfolio_settings)$q$, 'false');
set role anon; select t.as_user('');
select t.denied('PASS anonymous cannot read the tables', 'select * from portfolio_entries'); select t.denied('PASS ... nor the settings', 'select * from portfolio_settings');
select t.denied('PASS anonymous cannot save', format($q$select portfolio_save(%L,null,null,'n','t','c','s',null)$q$, :WA)); select t.denied('PASS ... nor publish', $q$select portfolio_publish('99999999-9999-9999-9999-999999999999')$q$);
select t.denied('PASS ... nor read a private profile', format('select * from profile_history(%L,%L)', :WA, :E1)); select t.denied('PASS ... nor the internal projection', $q$select portfolio_projection(null::portfolio_entries)$q$);
select t.val('PASS the public list is empty at the start', 'select public_portfolio_list()::text', '[]');
reset role;
\echo '== the employee drafts entries: private, previewable, linked only to their own work'
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.denied('PASS E1 cannot link E2''s task', format($q$select portfolio_save(%L,null,%L,'n','t','c','s',null)$q$, :WA, :TE2));
select t.denied('PASS ... nor a task of another workspace', format($q$select portfolio_save(%L,null,'78000000-0000-0000-0000-000000000005','n','t','c','s',null)$q$, :WA));
select t.denied('PASS a non-member cannot save in a workspace', $q$select portfolio_save('28000000-0000-0000-0000-00000000000c',null,null,'n','t','c','s',null)$q$);
select t.denied('PASS an http link is refused', format($q$select portfolio_save(%L,null,null,'n','t','c','s','http://example.org')$q$, :WA)); select t.denied('PASS a javascript: link is refused', format($q$select portfolio_save(%L,null,null,'n','t','c','s','javascript:alert(1)')$q$, :WA));
select t.denied('PASS a link with a space is refused', format($q$select portfolio_save(%L,null,null,'n','t','c','s','https://a b.c')$q$, :WA)); select t.denied('PASS an empty title is refused', format($q$select portfolio_save(%L,null,null,'n','  ','c','s',null)$q$, :WA));
select t.denied('PASS an over-long summary is refused', format($q$select portfolio_save(%L,null,null,'n','t','c',repeat('x',1001),null)$q$, :WA));
select t.rows('PASS E1 drafts an entry linked to their accepted task', format($q$select portfolio_save(%L,null,%L,'Eli E.','Design review <b>checklist</b>','I led the review of the design checklist.','A short public summary & "quotes".','https://example.org/portfolio/checklist')$q$, :WA, :TACC), 1);
select t.rows('PASS ... a draft linked to a task that is only submitted', format($q$select portfolio_save(%L,null,%L,'Eli E.','Submitted work','c','s',null)$q$, :WA, :TSUB), 1);
select t.rows('PASS ... a draft with no task and no display name yet', format($q$select portfolio_save(%L,null,null,null,'Untitled idea','c','s',null)$q$, :WA), 1);
select t.val('PASS the owner lists 3 drafts (none published), each with its preview', format($q$select jsonb_array_length(portfolio_mine(%L)->'entries')||'/'||(select count(*) from jsonb_array_elements(portfolio_mine(%L)->'entries') e where e->>'status'='draft')$q$, :WA, :WA), '3/3');
select t.val('PASS the preview of the linked entry carries exactly the allowlisted fields', format($q$select string_agg(k, ',' order by k) from (select jsonb_object_keys(e->'preview') k from jsonb_array_elements(portfolio_mine(%L)->'entries') e where e->'preview'->>'title' like 'Design review%%') z$q$, :WA), 'accepted_by_manager,contribution,display_name,id,public_link,published_at,summary,title');
select t.val('PASS the marker comes from a real accepted review: true for the accepted task, false for the merely submitted one and for no task', format($q$select string_agg(e->'preview'->>'title'||'='||(e->'preview'->>'accepted_by_manager'), ',' order by e->'preview'->>'title') from jsonb_array_elements(portfolio_mine(%L)->'entries') e$q$, :WA), 'Design review <b>checklist</b>=true,Submitted work=false,Untitled idea=false');
select t.val('PASS an entry that has no public name lists a blocker', format($q$select (e->'blockers'->>0) from jsonb_array_elements(portfolio_mine(%L)->'entries') e where e->'preview'->>'title'='Untitled idea'$q$, :WA), 'Choose the name to show publicly');
select t.denied('PASS publishing is refused while the switch is off', format($q$select portfolio_publish((select (e->'preview'->>'id')::uuid from jsonb_array_elements(portfolio_mine(%L)->'entries') e where e->'preview'->>'title' like 'Design review%%'))$q$, :WA));
reset role;
set role anon; select t.as_user('');
select t.val('PASS drafts are invisible to the public: the list is empty', 'select public_portfolio_list()::text', '[]');
reset role;
\echo '== other people cannot see or touch the drafts'
create temp table pe as select id, title from portfolio_entries; grant select on pe to authenticated, anon;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000002');
select t.val('PASS the peer E2 lists none of E1''s entries', format($q$select jsonb_array_length(portfolio_mine(%L)->'entries')::text$q$, :WA), '0');
select t.denied('PASS ... cannot publish one', $q$select portfolio_publish(id) from pe where title like 'Design review%'$q$); select t.denied('PASS ... cannot unpublish one', $q$select portfolio_unpublish(id) from pe where title like 'Design review%'$q$);
select t.denied('PASS ... cannot edit one', format($q$select portfolio_save(%L,(select id from pe where title like 'Design review%%'),null,'x','x','x','x',null)$q$, :WA));
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-00000000000a');
select t.val('PASS the manager of A sees none of E1''s portfolio entries (they are the employee''s own)', format($q$select jsonb_array_length(portfolio_mine(%L)->'entries')::text$q$, :WA), '0');
select t.denied('PASS ... and cannot publish for them', $q$select portfolio_publish(id) from pe where title like 'Design review%'$q$);
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-00000000000e');
select t.denied('PASS the other tenant cannot list entries of a workspace it is not in', format('select portfolio_mine(%L)', :WA)); select t.denied('PASS ... nor publish', $q$select portfolio_publish(id) from pe where title like 'Design review%'$q$);
reset role;
\echo '== the owner enables nothing: the switch is the owner''s (table owner) decision; with it on, publishing needs a name and is explicit'
update portfolio_settings set publishing_enabled = true;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.denied('PASS an entry with no public name cannot be published', $q$select portfolio_publish(id) from pe where title='Untitled idea'$q$);
select t.rows('PASS E1 publishes the linked entry (an explicit action)', $q$select portfolio_publish(id) from pe where title like 'Design review%'$q$, 1);
select t.rows('PASS ... and the entry with no accepted review', $q$select portfolio_publish(id) from pe where title='Submitted work'$q$, 1);
reset role;
\echo '== the anonymous view: only the allowlisted fields of published entries'
set role anon; select t.as_user('');
select t.val('PASS the public list holds the 2 published entries and no draft', $q$select jsonb_array_length(public_portfolio_list())::text$q$, '2');
select t.val('PASS each public entry has exactly the allowlisted keys', $q$select string_agg(distinct k, ',' order by k) from (select jsonb_object_keys(e) k from jsonb_array_elements(public_portfolio_list()) e) z$q$, 'accepted_by_manager,contribution,display_name,id,public_link,published_at,summary,title');
select t.val('PASS no private string appears in anything public: email, task title, instructions, feedback, any employee or workspace id', $q$select (public_portfolio_list()::text ~* '(private|SECRET|e8000000|28000000|78000000|88000000|example\.test|@)')::text$q$, 'false');
select t.val('PASS the manager-acceptance marker is true only for the entry whose task was accepted by a manager', $q$select string_agg(e->>'title'||'='||(e->>'accepted_by_manager'), ',' order by e->>'title') from jsonb_array_elements(public_portfolio_list()) e$q$, 'Design review <b>checklist</b>=true,Submitted work=false');
select t.val('PASS markup is carried as plain text (the page must escape it)', $q$select e->>'title' from jsonb_array_elements(public_portfolio_list()) e where e->>'title' like 'Design%'$q$, 'Design review <b>checklist</b>');
select t.val('PASS one public entry can be fetched by id; the draft cannot (same answer as a missing id)', $q$select (public_portfolio_entry((select id from pe where title like 'Design review%'))->>'title')||'/'||coalesce(public_portfolio_entry((select id from pe where title='Untitled idea'))::text,'null')||'/'||coalesce(public_portfolio_entry('99999999-9999-9999-9999-999999999999')::text,'null')$q$, 'Design review <b>checklist</b>/null/null');
select t.denied('PASS public list limit 0 refused', 'select public_portfolio_list(0)'); select t.denied('PASS public list limit 49 refused', 'select public_portfolio_list(49)');
reset role;
\echo '== editing unpublishes; unpublishing takes an entry down at once'
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.rows('PASS editing a published entry returns it to draft', format($q$select portfolio_save(%L,(select id from pe where title='Submitted work'),%L,'Eli E.','Submitted work (edited)','c','s',null)$q$, :WA, :TSUB), 1);
reset role;
set role anon; select t.as_user('');
select t.val('PASS the edited entry is no longer public until it is published again', $q$select jsonb_array_length(public_portfolio_list())::text$q$, '1');
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.rows('PASS E1 unpublishes the remaining entry', $q$select portfolio_unpublish(id) from pe where title like 'Design review%'$q$, 1);
reset role;
set role anon; select t.as_user('');
select t.val('PASS anonymous access is denied again: empty list', 'select public_portfolio_list()::text', '[]'); select t.val('PASS ... and a direct request for it returns nothing', $q$select coalesce(public_portfolio_entry((select id from pe where title like 'Design review%'))::text,'null')$q$, 'null');
reset role;
\echo '== turning the switch off blocks new publications (takedown of existing entries is the owner''s unpublish, a separate process)'
update portfolio_settings set publishing_enabled = false;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.denied('PASS publishing is refused again', $q$select portfolio_publish(id) from pe where title like 'Design review%'$q$);
reset role;
\echo '== the private profile: work history under the workspace rule'
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.val('PASS E1 sees their own 3 tasks in A', format($q$select count(*)::text from profile_history(%L,%L)$q$, :WA, :E1), '3');
select t.val('PASS the accepted one carries its acceptance time; the others do not', format($q$select string_agg(title||'='||(accepted_at is not null)::text, ',' order by title) from profile_history(%L,%L)$q$, :WA, :E1), 'Assigned task=false,PRIVATE-TASK-TITLE=true,Submitted task=false');
select t.val('PASS the history never contains review text', format($q$select (string_agg(to_jsonb(h)::text, '') like '%%SECRET%%')::text from profile_history(%L,%L) h$q$, :WA, :E1), 'false');
select t.val('PASS their history in B is separate (1 task)', format($q$select count(*)::text from profile_history(%L,%L)$q$, :WB, :E1), '1');
select t.denied('PASS limit 0 refused', format('select * from profile_history(%L,%L,0)', :WA, :E1));
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-00000000000a');
select t.val('PASS the manager of A reads E1''s history in A (3 tasks, own=false)', format($q$select count(*)||'/'||bool_or(is_own)::text from profile_history(%L,%L)$q$, :WA, :E1), '3/false');
select t.denied('PASS ... but not E1''s history recorded in B (M is no manager there)', format('select * from profile_history(%L,%L)', :WB, :E1));
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000002');
select t.denied('PASS the peer E2 cannot read E1''s history', format('select * from profile_history(%L,%L)', :WA, :E1));
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-00000000000d');
select t.val('PASS X (manager of B) reads E1''s history in B only', format($q$select count(*)::text from profile_history(%L,%L)$q$, :WB, :E1), '1'); select t.denied('PASS ... not in A', format('select * from profile_history(%L,%L)', :WA, :E1));
reset role;
set role authenticated; select t.as_user('a8000000-0000-0000-0000-00000000000e');
select t.denied('PASS the other tenant cannot read a profile', format('select * from profile_history(%L,%L)', :WA, :E1));
reset role;
\echo '== a review that is not an acceptance does not produce the marker'
set role authenticated; select t.as_user('a8000000-0000-0000-0000-000000000001');
select t.rows('PASS E1 drafts an entry linked to a task whose only review asked for changes', $q$select portfolio_save('28000000-0000-0000-0000-00000000000b',null,'78000000-0000-0000-0000-000000000005','Eli E.','B work','c','s',null)$q$, 1);
select t.val('PASS the marker is false (only an accepted review counts)', $q$select (e->'preview'->>'accepted_by_manager') from jsonb_array_elements(portfolio_mine('28000000-0000-0000-0000-00000000000b')->'entries') e$q$, 'false');
reset role;
\echo 'portfolio isolation: done'
