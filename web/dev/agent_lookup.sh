#!/bin/sh
# One agent membership lookup with the PACKAGED agent: private session bus and keyring, short profile path, no consents, no clock-in.
# The agent only starts, signs in and reads memberships. Password on stdin (never on the command line); env: EMAIL URL KEY OUT.
set -e
K="${KEYRING_BIN:-$(cd "$(dirname "$0")/../.." && pwd)/dist/keyring-agent-0.2.0-phase2-linux-x86_64/keyring/bin/keyring}"
D=$(mktemp -d /tmp/hal.XXXXXX); chmod 700 "$D"; mkdir -m 700 "$D/p" "$D/x" "$D/r" "$D/r/keyring"
printf 'supabase.url=%s\nsupabase.anon.key=%s\n' "$URL" "$KEY" > "$D/p/keyring.properties"; chmod 600 "$D/p/keyring.properties"
cat > "$D/inner.sh" <<'IN'
#!/bin/sh
unset GNOME_KEYRING_CONTROL SSH_AUTH_SOCK GNOME_KEYRING_PID
export KEYRING_HOME="$D/p" XDG_DATA_HOME="$D/x" XDG_RUNTIME_DIR="$D/r"
IFS= read -r PW
printf '%s' "test-keyring-pw" | gnome-keyring-daemon --unlock --daemonize --components=secrets --control-directory="$D/r/keyring" >/dev/null 2>&1
"$K" start >/dev/null; sleep 3
printf '%s\n' "$PW" | "$K" login "$EMAIL" --password-stdin >/dev/null
cp "$D/p/membership.json" "$OUT"
"$K" stop >/dev/null 2>&1 || true
IN
chmod 700 "$D/inner.sh"
cleanup() { ps -eo pid,args | grep "$D/r/keyring" | grep -v grep | awk '{print $1}' | xargs -r kill 2>/dev/null; rm -rf "$D"; }
trap cleanup EXIT
export D K EMAIL URL KEY OUT
dbus-run-session -- sh "$D/inner.sh"
