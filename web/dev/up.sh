#!/bin/sh
# Starts a throwaway LOCAL PostgreSQL (migrations + synthetic seed) and the local demo gateway.
# Usage: web/dev/up.sh [port]    State goes to /tmp/hub-demo/ (short path: socket length); stop with web/dev/down.sh
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"; PORT="${1:-8787}"; D=/tmp/hub-demo
[ -e "$D" ] && { echo "$D exists: run web/dev/down.sh first" >&2; exit 1; }
mkdir -m 700 "$D"
"$PGBIN/initdb" -D "$D/data" -U postgres -A trust >/dev/null
"$PGBIN/pg_ctl" -D "$D/data" -o "-k $D -c listen_addresses=''" -l "$D/pg.log" start >/dev/null
q() { psql -X -q -h "$D" -U postgres -d postgres -v ON_ERROR_STOP=1 "$@"; }
q -f "$ROOT/supabase/tests/local_stub.sql" >/dev/null
for m in "$ROOT"/supabase/migrations/*.sql; do q -f "$m" >/dev/null 2>&1 || { echo "migration failed: $m" >&2; exit 1; }; done
q -f "$HERE/seed.sql" >/dev/null
python3 "$HERE/mkusers.py" "$D"; mkdir -m 700 "$D/objects"; python3 "$HERE/mkobjects.py" "$D" "$D/objects" 2>/dev/null
python3 "$HERE/gateway.py" --dsn "host=$D user=postgres dbname=postgres" --users "$D/users.json" --objects "$D/objects" --port "$PORT" >"$D/gateway.log" 2>&1 &
echo $! > "$D/gateway.pid"; echo "$PORT" > "$D/port"
for i in 1 2 3 4 5 6 7 8 9 10; do grep -q "demo gateway on" "$D/gateway.log" && break; sleep 0.5; done
echo "local hub demo: http://127.0.0.1:$PORT/   (synthetic accounts; passwords in $D/passwords.json, mode 0600)"
