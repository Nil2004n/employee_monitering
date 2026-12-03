#!/bin/sh
# LOCAL DRESS REHEARSAL of the hosted verification sequence (Phase 3a packet, steps A to E; the Phase 3b monitoring migration is NOT part of it) against a throwaway local PostgreSQL,
# the local mock gateway and the PACKAGED agent. It exercises the hosted-mode harness against MOCK responses only; it calls no live API,
# touches no Supabase project, and uses random local passwords that belong to no hosted account.
#   A  fixtures in the packet's shape (before the migration)         then the agent's membership lookup  -> checkpoint 1
#   B  the hub migration + post-apply checks                          then the agent's membership lookup  -> checkpoint 2
#   C  the three role updates                                         then the agent's membership lookup  -> checkpoint 3
#   D/E the harness (direct API + browser + the denied work_sessions insert), with privileged counts before and after
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"; D=/tmp/hub-rehearsal; PORT=8788
export HUB_HARNESS_NO_LIVE=1 HUB_PUBLISHABLE_KEY=sb_publishable_REHEARSALPLACEHOLDER0000
[ -e "$D" ] && { echo "$D exists: remove it first" >&2; exit 1; }
mkdir -m 700 "$D"
teardown() { [ -f "$D/gateway.pid" ] && kill "$(cat "$D/gateway.pid")" 2>/dev/null; [ -d "$D/data" ] && "$PGBIN/pg_ctl" -D "$D/data" -m immediate stop >/dev/null 2>&1; rm -rf "$D"; }
trap teardown EXIT
"$PGBIN/initdb" -D "$D/data" -U postgres -A trust >/dev/null
"$PGBIN/pg_ctl" -D "$D/data" -o "-k $D -c listen_addresses=''" -l "$D/pg.log" start >/dev/null
q() { psql -X -q -h "$D" -U postgres -d postgres -v ON_ERROR_STOP=1 "$@"; }
count() { q -Atc "select $1"; }
say() { printf '\n== %s\n' "$*"; }
q -f "$ROOT/supabase/tests/local_stub.sql" >/dev/null
for m in "$ROOT"/supabase/migrations/*.sql; do b=$(basename "$m"); v="${b%%_*}"; case "$v" in 2026*) [ "$v" -ge 20261204000000 ] && continue ;; esac; q -f "$m" >/dev/null 2>&1 || { echo "migration failed: $m"; exit 1; }; done

say "A. fixtures in the packet's shape (before the hub migration: no role column)"
q -f "$HERE/hosted_shape.sql"; python3 "$HERE/rehearsal_users.py" "$D"
echo "tenants $(count 'count(*) from tenants'), workspaces $(count 'count(*) from workspaces'), employees $(count 'count(*) from employees'), memberships $(count 'count(*) from workspace_members'); role column: $(count "count(*) from information_schema.columns where table_name='workspace_members' and column_name='role'")"
python3 "$HERE/gateway.py" --dsn "host=$D user=postgres dbname=postgres" --users "$D/users.json" --port $PORT >"$D/gateway.log" 2>&1 &
echo $! > "$D/gateway.pid"; for i in 1 2 3 4 5 6 7 8 9 10; do grep -q "demo gateway on" "$D/gateway.log" && break; sleep 0.5; done
LOOK="node $ROOT/web/test/agent_lookup.mjs --creds $D/creds.json --role M --url http://127.0.0.1:$PORT"
say "checkpoint 1: agent membership lookup for M, before the migration"; $LOOK --out "$D/cp1.json"

say "B. apply the hub migration and run the post-apply checks"
q -f "$ROOT/supabase/migrations/20261204000000_workspace_hub.sql" >/dev/null
q <<'SQL'
do $$ declare n int; m int; d int; begin
  select count(*) into n from information_schema.columns where table_name='workspace_members' and column_name='role' and column_default = '''employee''::text';
  if n <> 1 then raise exception 'FAIL role column or default'; end if;
  select count(*), count(*) filter (where role <> 'employee') into n, m from workspace_members;
  if n <> 6 or m <> 0 then raise exception 'FAIL memberships % total, % not employee', n, m; end if;
  select count(*) into d from pg_proc p join pg_namespace s on s.oid=p.pronamespace where s.nspname='public' and p.prosecdef and exists (select 1 from pg_options_to_table(p.proconfig) where option_name='search_path' and option_value in ('""',''));
  if d <> 6 then raise exception 'FAIL expected 6 definer functions with an empty search_path, got %', d; end if;
  if (select count(*) from pg_policies where tablename='announcements') <> 4 then raise exception 'FAIL announcements policies'; end if;
  if has_table_privilege('anon','public.announcements','SELECT') or has_function_privilege('anon','public.hub_people(uuid)','EXECUTE') then raise exception 'FAIL anon has access'; end if;
  if not has_function_privilege('authenticated','public.hub_people(uuid)','EXECUTE') then raise exception 'FAIL authenticated cannot execute'; end if;
  raise notice 'post-apply checks passed: role column default employee, 6 of 6 memberships employee, 0 managers, 6 definer functions with empty search_path, 4 policies, anon no access';
end $$;
SQL
say "checkpoint 2: agent membership lookup for M, after the migration"; $LOOK --out "$D/cp2.json"

say "C. the three role updates (exact SQL of the packet)"
q -f "$HERE/hosted_roles.sql"
echo "managers now: $(count "count(*) from workspace_members where role='manager'") of $(count 'count(*) from workspace_members'); (WB, M) is $(count "role from workspace_members where workspace_id='3a000000-0000-4000-8000-0000000000b2' and employee_id='3a000000-0000-4000-8000-0000000000c1'")"
say "checkpoint 3: agent membership lookup for M, after the role updates"; $LOOK --out "$D/cp3.json"
cmp -s "$D/cp1.json" "$D/cp2.json" && cmp -s "$D/cp2.json" "$D/cp3.json" && echo "RESULT: the agent's membership lookup is IDENTICAL at all three checkpoints ($(python3 -c "import json;print(', '.join(m['workspaceCode'] for m in json.load(open('$D/cp1.json'))))"))" || { echo "FAIL: the lookups differ"; diff "$D/cp1.json" "$D/cp3.json"; exit 1; }

# (test hook, used to prove the harness stops on an unauthorized success: REHEARSAL_MUTATE_SQL is run here, after the role updates)
[ -n "$REHEARSAL_MUTATE_SQL" ] && q -c "$REHEARSAL_MUTATE_SQL" >/dev/null
SNAP="(select count(*) from tenants), (select count(*) from workspaces), (select count(*) from employees), (select count(*) from workspace_members), (select count(*) from devices), (select count(*) from work_sessions), (select count(*) from session_events), (select count(*) from telemetry_samples), (select count(*) from observations), (select count(*) from announcements)"
BEFORE="$(count "$SNAP" | tr '|' ' ')"; HASH_MEMBERS_BEFORE="$(count "md5(string_agg(workspace_id::text||employee_id::text||role, ',' order by 1) ) from workspace_members")"
say "D/E. the hosted-mode harness against the mock gateway (privileged counts around it; tenants workspaces employees members devices sessions events telemetry observations announcements)"
echo "before: $BEFORE"
set +e; node "$ROOT/web/test/hosted_e2e.mjs" --hosted --project peicgddznzeumuftieok --creds "$D/creds.json" --mock-gateway "http://127.0.0.1:$PORT" > "$D/harness.log" 2>&1; H=$?; set -e
tail -4 "$D/harness.log"; echo "harness exit code: $H"
AFTER="$(count "$SNAP" | tr '|' ' ')"; echo "after:  $AFTER"
echo "memberships unchanged by the harness: $( [ "$HASH_MEMBERS_BEFORE" = "$(count "md5(string_agg(workspace_id::text||employee_id::text||role, ',' order by 1) ) from workspace_members")" ] && echo yes || echo NO)"
echo "work_sessions rows named by the denied insert: $(count "count(*) from work_sessions where id='3a000000-0000-4000-8000-0000000000f9'")"
echo "announcements by workspace: $(count "string_agg(w.code||'='||c, ', ' order by w.code) from (select w.code, count(*) c from announcements a join workspaces w on w.id=a.workspace_id group by w.code) w")"
say "secrets check: no password, token or key in the harness output"
LEAK=0; for pw in $(python3 -c "import json;print(' '.join(v['password'] for v in json.load(open('$D/creds.json')).values()))"); do grep -q -- "$pw" "$D/harness.log" && LEAK=1; done
grep -q -E "eyJ[A-Za-z0-9_-]{8,}\.|sb_publishable_|sb_secret_" "$D/harness.log" && LEAK=1
echo "leaks in harness output: $LEAK"; [ "$LEAK" = 0 ] || exit 1
[ "$H" = 0 ] || { cat "$D/harness.log"; exit 1; }
echo "REHEARSAL OK"
