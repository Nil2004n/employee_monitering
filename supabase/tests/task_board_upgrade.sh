#!/bin/sh
# Upgrade check for migration 20261217: builds a THROWAWAY local database from every migration BEFORE it, loads tasks in every workflow state (with submissions and reviews),
# applies the migration on top, and checks the existing data was carried over (statuses, assignees, history) and still behaves. Touches no remote project.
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
  case "$m" in *20261217000000_task_board*) continue ;; esac
  q -d upg -v ON_ERROR_STOP=1 -f "$m" >/dev/null 2>"$WORK/err" || { echo "migration failed: $m"; cat "$WORK/err"; exit 1; }
done
echo "== legacy data (the shape the hosted project has today)"
q -d upg -v ON_ERROR_STOP=1 -f tests/task_board_upgrade_seed.sql >/dev/null
echo "== apply the new migration on top"
q -d upg -v ON_ERROR_STOP=1 -f migrations/20261217000000_task_board_assignees_history_workspace_lifecycle.sql >/dev/null 2>"$WORK/err" || { cat "$WORK/err"; exit 1; }
q -d upg -v ON_ERROR_STOP=1 -f tests/task_board_upgrade_check.sql 2>&1 | grep -E "NOTICE|ERROR|FAIL|passed" | sed 's/^.*NOTICE:  //'
