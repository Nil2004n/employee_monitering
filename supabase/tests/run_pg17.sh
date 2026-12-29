#!/bin/sh
# Runs the same local SQL suites as run_local.sh on a PostgreSQL 17 server from a THROWAWAY Docker container (the Supabase
# Postgres image, which has the Supabase roles and a non-superuser BYPASSRLS `postgres`, like the hosted project).
# Starts its own container on 127.0.0.1:55417 and removes it afterwards. It never touches any other container or any remote project.
# Needs: docker, the image below (already pulled), and a psql client. The image's minor version may differ from the project's (17.12).
set -e
cd "$(dirname "$0")/.."
IMAGE="${PG17_IMAGE:-public.ecr.aws/supabase/postgres:17.11.0.011}"; NAME=keyring-pg17-check; PORT=55417
export PGPASSWORD=localcheck
docker rm -f $NAME >/dev/null 2>&1 || true
trap 'docker rm -f $NAME >/dev/null 2>&1' EXIT
docker run -d --rm --name $NAME -e POSTGRES_PASSWORD=$PGPASSWORD -p 127.0.0.1:$PORT:5432 "$IMAGE" >/dev/null
q() { psql -X -q -h 127.0.0.1 -p $PORT -U postgres "$@"; }
# Every test runs in its own clone of the migrated database: tests never see each other's rows (fixtures may reuse ids and codes).
qt() { c="c_$(date +%s%N)"; q -d postgres -c "create database $c template $db" >/dev/null && { q -d $c "$@"; rc=$?; }; q -d postgres -c "drop database if exists $c" >/dev/null; return ${rc:-1}; }
for i in $(seq 1 60); do q -d postgres -Atc "select 1" >/dev/null 2>&1 && break; sleep 1; done
echo "server: $(q -d postgres -Atc "select current_setting('server_version')") (container, 127.0.0.1:$PORT)"
for db in current latest; do
  q -d postgres -c "create database $db" 2>&1 | grep -v NOTICE || true
  sed '/^create role /d' tests/local_stub.sql | q -d $db -v ON_ERROR_STOP=1 >/dev/null
  for m in migrations/*.sql; do
    case "$m" in *revoke_client_truncate.sql) [ "$db" = current ] && continue ;; esac
    q -d $db -v ON_ERROR_STOP=1 -f "$m" >/dev/null 2>"$(mktemp)" || { echo "migration failed on $db: $m"; exit 1; }
  done
done
echo "== TRUNCATE without the revoke migration"; q -d current -v expect=allowed -f tests/truncate_privilege.sql 2>&1 | grep -E "NOTICE|ERROR" | sed 's/^.*NOTICE:  //'
echo "== TRUNCATE with all migrations";  q -d latest -v expect=denied -f tests/truncate_privilege.sql 2>&1 | grep -E "NOTICE|ERROR" | sed 's/^.*NOTICE:  //'
BASE=../target/payload-baseline
[ -f "$BASE/activity_ratings.json" ] || { echo "run ActivitySyncTest first (payload baseline missing)"; exit 1; }
BASE_W="$(cat $BASE/activity_windows.json)"; BASE_R="$(cat $BASE/activity_ratings.json)"
for db in current latest; do
  OUT="$(mktemp)"
  for t in same_workspace_isolation analysis_isolation; do q -d $db -f tests/$t.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }; done
  qt -v baseline_windows="$BASE_W" -v baseline_ratings="$BASE_R" -f tests/activity_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/hub_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/monitoring_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/monitoring_telemetry_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/monitoring_evidence_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/tasks_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/task_time_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/task_fields_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/task_board_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/portfolio_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/classroom_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/workspace_admin_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/live_board_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/live_evidence_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/profile_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/search_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/notifications_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/messages_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/dashboard_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  qt -f tests/task_management_isolation.sql -o /dev/null >>"$OUT" 2>&1 || { cat "$OUT"; exit 1; }
  echo "$db: $(grep -c 'NOTICE:  PASS' "$OUT") PASS, $(grep -c 'NOTICE:  EDIT' "$OUT") EDIT, $(grep -c 'NOTICE:  LIMIT' "$OUT") LIMIT  (hub checks: $(grep -c 'hub_isolation.sql.*PASS' "$OUT"); monitoring checks: $(grep -c 'monitoring_isolation.sql.*PASS' "$OUT"))"
  rm -f "$OUT"
done
echo "== agent compatibility across the hub migration"; sh tests/agent_compat.sh "psql -X -q -h 127.0.0.1 -p $PORT -U postgres"
echo "ALL PG17 SQL TESTS PASSED"
