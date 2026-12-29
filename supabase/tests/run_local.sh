#!/bin/sh
# Builds throwaway LOCAL PostgreSQL databases from supabase/migrations and runs
# the SQL tests. Touches no remote project. Needs PostgreSQL 17+ server tools
# (PGBIN overrides their location).
set -e
cd "$(dirname "$0")/.."
PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"
WORK="$(mktemp -d /tmp/keyring-pg.XXXXXX)"   # short path: socket length limit
trap '"$PGBIN/pg_ctl" -D "$WORK/data" -m immediate stop >/dev/null 2>&1; rm -rf "$WORK"' EXIT
"$PGBIN/initdb" -D "$WORK/data" -U postgres -A trust >/dev/null
"$PGBIN/pg_ctl" -D "$WORK/data" -o "-k $WORK -c listen_addresses=''" -l "$WORK/log" start >/dev/null
q() { psql -X -q -h "$WORK" -U postgres "$@"; }
# Every test runs in its own clone of the migrated database: tests never see each other's rows (fixtures may reuse ids and codes).
qt() { c="c_$(date +%s%N)"; q -d postgres -c "create database $c template $db" >/dev/null && { q -d $c "$@"; rc=$?; }; q -d postgres -c "drop database if exists $c" >/dev/null; return ${rc:-1}; }
for db in current latest; do
  # roles are cluster-wide: create them once
  q -d postgres -c "create database $db"
  if [ "$db" = current ]; then q -d $db -v ON_ERROR_STOP=1 -f tests/local_stub.sql
  else sed '/^create role /d' tests/local_stub.sql | q -d $db -v ON_ERROR_STOP=1; fi
  for m in migrations/*.sql; do
    case "$m" in *revoke_client_truncate.sql) [ "$db" = current ] && continue ;; esac
    q -d $db -v ON_ERROR_STOP=1 -f "$m"
  done
done
echo "== schema fingerprint of a local build (compare with the project)"
q -d latest -f tests/schema_fingerprint.sql
echo "== TRUNCATE without the revoke migration"; q -d current -v expect=allowed -f tests/truncate_privilege.sql 2>&1
echo "== TRUNCATE with all migrations";  q -d latest -v expect=denied -f tests/truncate_privilege.sql 2>&1
# The agent payload baseline: rows exactly as the agent uploads them (written by ActivitySyncTest).
MVN="${MVN:-$(command -v mvn || echo "$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn")}"
BASE=../target/payload-baseline
[ -f "$BASE/activity_ratings.json" ] || (cd .. && JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}" "$MVN" -o -q test -Dtest=ActivitySyncTest >/dev/null)
BASE_W="$(cat $BASE/activity_windows.json)"
BASE_R="$(cat $BASE/activity_ratings.json)"
for db in current latest; do
  echo "== same-workspace isolation and upload retries: $db"
  qt -f tests/same_workspace_isolation.sql -o /dev/null >"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/analysis_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -v baseline_windows="$BASE_W" -v baseline_ratings="$BASE_R" -f tests/activity_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/hub_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/monitoring_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/monitoring_telemetry_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/monitoring_evidence_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/tasks_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/task_time_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/task_fields_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/task_board_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/portfolio_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/classroom_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/workspace_admin_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/live_board_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/live_evidence_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/profile_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/search_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/notifications_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/messages_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/dashboard_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  qt -f tests/task_management_isolation.sql -o /dev/null >>"$WORK/$db.out" 2>&1 || { cat "$WORK/$db.out"; exit 1; }
  sed 's/^.*NOTICE:  //' "$WORK/$db.out"
  echo "$db: $(grep -c 'NOTICE:  PASS' "$WORK/$db.out") PASS, $(grep -c 'NOTICE:  EDIT' "$WORK/$db.out") EDIT, $(grep -c 'NOTICE:  LIMIT' "$WORK/$db.out") LIMIT"
done
echo "ALL LOCAL SQL TESTS PASSED"
echo "== upgrade: existing tasks are numbered, the migration changes nothing else about them"; sh tests/task_management_upgrade.sh
echo "== agent compatibility across the hub migration"; sh tests/agent_compat.sh "psql -X -q -h $WORK -U postgres"
