#!/bin/sh
# Agent compatibility across the hub migration. Usage: agent_compat.sh <psql command prefix, e.g. "psql -X -q -h /tmp/x -U postgres">
# Builds two throwaway databases, one WITHOUT and one WITH the Phase 3 migrations (workspace_hub and monitoring_sessions), runs the agent's exact lookups and upload path as the
# same employees, requires identical output, and requires 0 managers among the pre-existing memberships after the migration.
set -e
cd "$(dirname "$0")/.."
Q="$1"; q() { $Q "$@"; }
for db in compat_before compat_after; do
  q -d postgres -c "drop database if exists $db" -c "create database $db" 2>&1 | grep -v NOTICE || true
  sed '/^create role /d' tests/local_stub.sql | q -d $db -v ON_ERROR_STOP=1 >/dev/null
  for m in migrations/*.sql; do
    b=$(basename "$m"); v="${b%%_*}"; case "$v" in 2026*) [ "$v" -ge 20261204000000 ] && [ "$db" = compat_before ] && continue ;; esac
    q -d $db -v ON_ERROR_STOP=1 -f "$m" >/dev/null 2>&1 || { echo "migration failed on $db: $m"; exit 1; }
  done
  q -d $db -v ON_ERROR_STOP=1 -f tests/agent_compat_seed.sql >/dev/null
done
# (test hook, used to prove this check can fail: COMPAT_MUTATE='<sql>' is run on the 'after' database)
[ -n "$COMPAT_MUTATE" ] && q -d compat_after -c "$COMPAT_MUTATE" >/dev/null
# the migration is applied to the SAME rows the "before" database holds: compare the roles of the pre-existing memberships in a third step
managers=$(q -d compat_after -Atc "select count(*) filter (where role='manager') || '/' || count(*) from workspace_members")
T_A=a1000000-0000-0000-0000-000000000001; T_B=a1000000-0000-0000-0000-000000000002
WS2=b1000000-0000-0000-0000-000000000002; WS3=b1000000-0000-0000-0000-000000000003
# each employee with a workspace they do not belong to (employee 3 belongs to WS-3, so WS-2 is the forbidden one)
for pair in "d1000000-0000-0000-0000-000000000001 $WS3 $T_B" "d1000000-0000-0000-0000-000000000002 $WS3 $T_B" "d1000000-0000-0000-0000-000000000003 $WS2 $T_A"; do
  set -- $pair; uid=$1; V="-v uid=$1 -v forbidden_ws=$2 -v forbidden_tenant=$3"
  q -d compat_before $V -f tests/agent_compat.sql 2>&1 | sed 's/^psql:[^ ]* //' > /tmp/compat_before.$$
  q -d compat_after  $V -f tests/agent_compat.sql 2>&1 | sed 's/^psql:[^ ]* //' > /tmp/compat_after.$$
  diff -u /tmp/compat_before.$$ /tmp/compat_after.$$ >/dev/null || { echo "FAIL: agent output differs for $uid"; diff -u /tmp/compat_before.$$ /tmp/compat_after.$$; exit 1; }
  grep -q "NOTICE:  refused" /tmp/compat_after.$$ || { echo "FAIL: the denied write was not refused for $uid"; cat /tmp/compat_after.$$; exit 1; }
  grep -q "NOT REFUSED" /tmp/compat_after.$$ && { echo "FAIL: forged session not refused"; exit 1; }
done
rm -f /tmp/compat_before.$$ /tmp/compat_after.$$
[ "$managers" = "0/5" ] || { echo "FAIL: pre-existing memberships after the migration: managers/total = $managers"; exit 1; }
echo "agent compatibility: lookups and upload path identical before and after the hub migration for 3 employees; denied write refused; managers among 5 pre-existing memberships: ${managers%/*}"
q -d postgres -c "drop database compat_before" -c "drop database compat_after" >/dev/null 2>&1 || true
