\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists up;
grant usage on schema up to authenticated;
create or replace function up.chk(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice 'PASS %', label; end $$;
grant execute on function up.chk(text, text, text) to authenticated;
select up.chk('the status of each task by name', $q$select string_agg(title || '=' || status, ',' order by title) from tasks$q$, 'Accepted task=completed,Assigned task=todo,Changes task=in_progress,Submitted task=in_review');
select up.chk('every task has its first assignee as an assignee', $q$select count(*)::text from tasks t join task_assignees a on a.task_id = t.id and a.employee_id = t.assignee_employee_id$q$, '4');
select up.chk('and no more than that', $q$select count(*)::text from task_assignees$q$, '4');
select up.chk('the history was rebuilt: 4 created, 4 assigned, 4 submitted, 3 reviewed', $q$select (select count(*) from task_events where kind='created') || '/' || (select count(*) from task_events where kind='assigned') || '/' || (select count(*) from task_events where kind='submitted') || '/' || (select count(*) from task_events where kind='reviewed')$q$, '4/4/4/3');
select up.chk('rebuilt events keep the original times', $q$select (created_at = '2026-01-02 10:00+00')::text from task_events where kind = 'created' and task_id = '7b000000-0000-0000-0000-000000000002'$q$, 'true');
select up.chk('review feedback was not copied into any event', $q$select count(*)::text from task_events where detail::text like '%SECRET%'$q$, '0');
select up.chk('the rebuilt submissions credit the first assignee in the history', $q$select count(*)::text from task_events e join tasks t on t.id = e.task_id where e.kind = 'submitted' and e.actor_employee_id = t.assignee_employee_id$q$, '4');
select up.chk('old revisions have no recorded submitter (the page says "an assignee")', $q$select count(*)::text from task_submissions where submitted_by_employee_id is not null$q$, '0');
select up.chk('no workspace is archived or deleted', $q$select count(*)::text from workspaces where archived_at is not null or deleted_at is not null$q$, '0');
-- and the carried-over data behaves under the new rules, as ordinary users
set role authenticated; select set_config('request.jwt.sub', 'ab000000-0000-0000-0000-000000000001', false);
select up.chk('E1 still sees their two tasks', $q$select string_agg(title, ',' order by title) from task_list('2b000000-0000-0000-0000-00000000000a')$q$, 'Assigned task,Submitted task');
select set_config('request.jwt.sub', 'ab000000-0000-0000-0000-00000000000a', false);
select up.chk('the Owner still sees all four', $q$select count(*)::text from task_list('2b000000-0000-0000-0000-00000000000a')$q$, '4');
select up.chk('the history of a legacy task reads back (created, assigned, submitted, reviewed)', $q$select string_agg(kind, ',' order by seq) from task_activity('7b000000-0000-0000-0000-000000000003') $q$, 'created,assigned,submitted,reviewed');
select task_set_status('7b000000-0000-0000-0000-000000000001', 'on_hold', 'waiting for input');
select up.chk('the Owner can put a legacy task On Hold', $q$select status from task_list('2b000000-0000-0000-0000-00000000000a') where title = 'Assigned task'$q$, 'on_hold');
select set_config('request.jwt.sub', 'ab000000-0000-0000-0000-000000000002', false);
select up.chk('a legacy time summary still answers for its assignee', $q$select (task_time_summary('7b000000-0000-0000-0000-000000000004')->>'total_ms')$q$, '0');
reset role;
\echo 'task_board_upgrade: all checks passed'
