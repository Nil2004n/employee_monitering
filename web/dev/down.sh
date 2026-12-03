#!/bin/sh
D=/tmp/hub-demo; PGBIN="${PGBIN:-/usr/lib/postgresql/18/bin}"
[ -f "$D/gateway.pid" ] && kill "$(cat "$D/gateway.pid")" 2>/dev/null
[ -d "$D/data" ] && "$PGBIN/pg_ctl" -D "$D/data" -m immediate stop >/dev/null 2>&1
rm -rf "$D"; echo "demo stopped and removed"
