#!/bin/sh
# LEGACY, OPTIONAL: a throwaway database + the SAME Node dev server (web/dev/local-server.mjs) for the test suites. Normal development uses `npm run dev` (see README).
# Usage: web/dev/up.sh [port]    State goes to /tmp/hub-demo/ (short path: socket length); stop with web/dev/down.sh
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"; PORT="${1:-8787}"; D=/tmp/hub-demo
[ -e "$D" ] && { echo "$D exists: run web/dev/down.sh first" >&2; exit 1; }
mkdir -m 700 "$D"
"$PGBIN/initdb" -D "$D/data" -U postgres -A trust >/dev/null
"$PGBIN/pg_ctl" -D "$D/data" -o "-k $D -c listen_addresses=''" -l "$D/pg.log" start >/dev/null
export AUTH_SIGNUP_LIMIT=1000   # the test suites create many accounts in a minute
export DATABASE_URL="postgres://postgres@localhost/postgres?host=$D" PASSWORDS_FILE="$D/passwords.json" OBJECTS_DIR="$D/objects" PORT
node "$HERE/localdb.mjs" setup >/dev/null; node "$HERE/localdb.mjs" seed >/dev/null
node "$HERE/local-server.mjs" >"$D/gateway.log" 2>&1 &
echo $! > "$D/gateway.pid"; echo "$PORT" > "$D/port"
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do grep -q "Stop:" "$D/gateway.log" && break; sleep 0.5; done
grep -q "Stop:" "$D/gateway.log" || { cat "$D/gateway.log" >&2; exit 1; }
echo "local hub demo: http://127.0.0.1:$PORT/   (synthetic accounts; passwords in $D/passwords.json, mode 0600)"
