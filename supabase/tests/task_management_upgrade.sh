#!/bin/sh
# Upgrade check for migration 20261229000000_task_management.sql: builds a THROWAWAY local database from every other migration, loads tasks the way the hosted project has them
# (two workspaces, tasks with their original times), applies the migration on top, and checks the existing tasks were numbered per workspace in creation order, nothing else about
# them changed (updated_at included), the counters continue from there, and the old data still works through the new functions. Touches no remote project.
set -e
cd "$(dirname "$0")/.."
PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"
WORK="$(mktemp -d /tmp/kr-up.XXXXXX)"
trap '"$PGBIN/pg_ctl" -D "$WORK/data" -m immediate stop >/dev/null 2>&1; rm -rf "$WORK"' EXIT
"$PGBIN/initdb" -D "$WORK/data" -U postgres -A trust >/dev/null
"$PGBIN/pg_ctl" -D "$WORK/data" -o "-k $WORK -c listen_addresses=''" -l "$WORK/log" start >/dev/null
q() { psql -X -q -h "$WORK" -U postgres "$@"; }
q -d postgres -c "create database upg" >/dev/null
q -d upg -v ON_ERROR_STOP=1 -f tests/local_stub.sql >/dev/null
for m in migrations/*.sql; do
  case "$m" in *20261229000000_task_management*) continue ;; esac
  q -d upg -v ON_ERROR_STOP=1 -f "$m" >/dev/null 2>"$WORK/err" || { echo "migration failed: $m"; cat "$WORK/err"; exit 1; }
done
echo "== existing data (two workspaces, tasks created over several days, one updated later)"
q -d upg -v ON_ERROR_STOP=1 >/dev/null <<'SQL'
insert into tenants(id,name) values ('1e000000-0000-0000-0000-000000000001','T');
insert into workspaces(id,tenant_id,code,name) values ('2e000000-0000-0000-0000-00000000000a','1e000000-0000-0000-0000-000000000001','UA','Up A'),('2e000000-0000-0000-0000-00000000000b','1e000000-0000-0000-0000-000000000001','UB','Up B');
insert into employees(id,tenant_id,auth_user_id,email) values ('ee000000-0000-0000-0000-00000000000a','1e000000-0000-0000-0000-000000000001','ae000000-0000-0000-0000-00000000000a','o@example.test'),
  ('ee000000-0000-0000-0000-000000000001','1e000000-0000-0000-0000-000000000001','ae000000-0000-0000-0000-000000000001','e1@example.test');
insert into workspace_members(workspace_id,employee_id,role) values ('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-00000000000a','owner'),('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','employee'),
  ('2e000000-0000-0000-0000-00000000000b','ee000000-0000-0000-0000-00000000000a','owner'),('2e000000-0000-0000-0000-00000000000b','ee000000-0000-0000-0000-000000000001','employee');
-- inserted out of order on purpose: numbers follow created_at, not insertion order
insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,created_at,updated_at) values
 ('7e000000-0000-0000-0000-000000000003','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-00000000000a','third','x', now() - interval '1 day',  now() - interval '1 day'),
 ('7e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-00000000000a','first','x', now() - interval '9 days', now() - interval '2 days'),
 ('7e000000-0000-0000-0000-000000000002','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-00000000000a','second','x', now() - interval '5 days', now() - interval '5 days'),
 ('7e000000-0000-0000-0000-0000000000b1','2e000000-0000-0000-0000-00000000000b','ee000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-00000000000a','b first','x', now() - interval '3 days', now() - interval '3 days');
create table public._before as select id, updated_at, title, priority, status from public.tasks;
SQL
echo "== apply the new migration on top"
q -d upg -v ON_ERROR_STOP=1 -f migrations/20261229000000_task_management.sql >/dev/null 2>"$WORK/err" || { cat "$WORK/err"; exit 1; }
echo "== check"
q -d upg -v ON_ERROR_STOP=1 -At <<'SQL' | tee "$WORK/out"
select 'numbers ' || string_agg(title || '=' || task_number, ',' order by title) from public.tasks;
select 'untouched ' || (select count(*) from public._before b join public.tasks t on t.id = b.id where t.updated_at = b.updated_at and t.title = b.title and t.priority = b.priority and t.status = b.status);
select 'counters ' || string_agg(workspace_id::text || ':' || last_number, ',' order by workspace_id) from public.task_counters;
set role authenticated; select set_config('request.jwt.sub', 'ae000000-0000-0000-0000-00000000000a', false);
create temp table nt as select task_create('2e000000-0000-0000-0000-00000000000a', 'ee000000-0000-0000-0000-000000000001', 'fourth', 'x') as a, task_create('2e000000-0000-0000-0000-00000000000b', 'ee000000-0000-0000-0000-000000000001', 'b second', 'x') as b;
select 'next ' || (task_detail((select a from nt))->>'task_number');
select 'next in b ' || (task_detail((select b from nt))->>'task_number');
select 'list ' || count(*) || ' ' || min(created_by_email) from task_list('2e000000-0000-0000-0000-00000000000a', null, null, 50);
select 'edit ' || task_update('7e000000-0000-0000-0000-000000000001', p_priority => 'high')::text;
select task_delete('7e000000-0000-0000-0000-000000000002');
select 'delete ' || (count(*) = 0) from task_list('2e000000-0000-0000-0000-00000000000a', null, null, 50) where title = 'second';
SQL
fail=0
chk() { grep -qxF "$1" "$WORK/out" && echo "PASS $2" || { echo "FAIL $2 (wanted: $1)"; fail=1; }; }
chk "numbers b first=1,first=1,second=2,third=3" "existing tasks are numbered per workspace in creation order"
chk "untouched 4" "nothing else about them changed, updated_at included"
chk "counters 2e000000-0000-0000-0000-00000000000a:3,2e000000-0000-0000-0000-00000000000b:1" "the counters continue from the highest number"
chk "next 4" "the next new task in A is number 4"
chk "next in b 2" "the next in B is number 2"
chk "list 4 o@example.test" "the old tasks list with their creator"
chk 'edit {"changed": ["priority"]}' "an old task can be edited"
chk "delete true" "an old task nobody worked on can be deleted"
[ "$fail" = 0 ] && echo "task_management_upgrade: all passed" || { echo "task_management_upgrade: FAILED"; exit 1; }
