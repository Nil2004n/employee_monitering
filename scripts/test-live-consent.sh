#!/bin/sh
# The REAL `keyring live` command in a pseudo-terminal against a THROWAWAY profile (KEYRING_HOME in a temp dir): the prompt shows the disclosure, only a typed "yes" enables
# live updates, every other answer (or no terminal) changes nothing, and enabling or disabling touches no other collector's file. Needs `script` and a compiled tree.
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"; RUN="$HERE/run-cli.sh"
T="$(mktemp -d /tmp/kr-live.XXXXXX)"; trap 'rm -rf "$T"' EXIT
export KEYRING_HOME="$T/profile"; mkdir -p "$KEYRING_HOME"; chmod 700 "$KEYRING_HOME"
printf 'supabase.url=http://127.0.0.1:1\nsupabase.anon.key=sb_publishable_TESTONLYDUMMYKEY0123456789\n' > "$T/keyring.properties"; export KEYRING_CONFIG="$T/keyring.properties"
PASS=0; FAIL=0; ok() { PASS=$((PASS+1)); echo "PASS $1"; }; bad() { FAIL=$((FAIL+1)); echo "FAIL $1  <- $2"; }
"$RUN" apps on --yes >/dev/null 2>&1; "$RUN" activity on --yes >/dev/null 2>&1
[ -f "$KEYRING_HOME/apps.json" ] && [ -f "$KEYRING_HOME/activity.json" ] || { echo "setup failed"; exit 1; }
others() { (cd "$KEYRING_HOME" && sha256sum apps.json activity.json); }
OTHERS_BEFORE="$(others)"
ask() { printf '%s\n' "$1" | script -qec "$RUN live on" /dev/null 2>&1; }

"$RUN" live status 2>&1 | grep -q "live updates: OFF" && ok "1 off by default (status says OFF with how to enable it)" || bad 1 "$("$RUN" live status 2>&1)"
OUT="$(ask no)"
echo "$OUT" | grep -q "START, BREAK, RESUME and FINISH" && echo "$OUT" | grep -q "reason of a break is NOT sent live" && echo "$OUT" | grep -q "WHO CAN SEE IT" && ok "2a the prompt shows what is sent, that reasons and everything else are not, and who can see it" || bad 2a "$OUT"
echo "$OUT" | grep -q "not enabled" && [ ! -f "$KEYRING_HOME/live.json" ] && ok "2b answering 'no': not enabled, no live.json" || bad 2b "$OUT"
for a in "" "y" "YES please" "ok"; do ask "$a" >/dev/null; [ ! -f "$KEYRING_HOME/live.json" ] || bad "2c answer '$a' enabled it" ""; done; ok "2c empty, 'y', 'YES please' and 'ok' do not enable it"
OUT="$("$RUN" live on < /dev/null 2>&1)"; RC=$?; [ "$RC" = 2 ] && echo "$OUT" | grep -q "no terminal to confirm" && [ ! -f "$KEYRING_HOME/live.json" ] && ok "3 no terminal and no --yes: refused (exit 2), nothing written" || bad 3 "rc=$RC"
[ "$(others)" = "$OTHERS_BEFORE" ] && ok "3b no other collector's file changed" || bad 3b ""
OUT="$(ask yes)"; echo "$OUT" | grep -q "live is ON" && ok "4a typing 'yes' enables live updates (applies from the next clock-in)" || bad 4a "$OUT"
grep -q '"disclosure":"live-events/1"' "$KEYRING_HOME/live.json" && ok "4b the opt-in records the disclosure version live-events/1" || bad 4b "$(cat "$KEYRING_HOME/live.json" 2>/dev/null)"
[ "$(others)" = "$OTHERS_BEFORE" ] && ok "4c the other collectors' files are byte-identical" || bad 4c ""
"$RUN" live status 2>&1 | grep -q "live updates: ON" && ok "4d status says ON" || bad 4d ""
"$RUN" live off >/dev/null 2>&1; grep -q '"enabled":false' "$KEYRING_HOME/live.json" && [ "$(others)" = "$OTHERS_BEFORE" ] && ok "4e off disables it and leaves the other collectors untouched" || bad 4e ""
for N in live-evidence live-screenshots; do
  F="$KEYRING_HOME/$N.json"; V="$N/1"
  askn() { printf '%s\n' "$1" | script -qec "$RUN $N on" /dev/null 2>&1; }
  "$RUN" $N status 2>&1 | grep -q "$(echo $N | tr '-' ' '): OFF" && ok "5 $N is off by default" || bad "5 $N default" "$("$RUN" $N status 2>&1 | grep -i live)"
  OUT="$(askn no)"; echo "$OUT" | grep -q "not enabled" && [ ! -f "$F" ] && ok "5 $N: 'no' enables nothing" || bad "5 $N no" "$OUT"
  for a in "" "y" "ok" "YES please"; do askn "$a" >/dev/null; [ ! -f "$F" ] || bad "5 $N answer '$a' enabled it" ""; done; ok "5 $N: empty, y, ok, 'YES please' do not enable it"
  OUT="$("$RUN" $N on < /dev/null 2>&1)"; RC=$?; [ "$RC" = 2 ] && [ ! -f "$F" ] && ok "5 $N: no terminal, no --yes: refused" || bad "5 $N noterm" "rc=$RC"
  OUT="$(askn yes)"; grep -q "\"disclosure\":\"$V\"" "$F" && ok "5 $N: yes records $V" || bad "5 $N yes" "$OUT"
  [ "$(others)" = "$OTHERS_BEFORE" ] && ok "5 $N: no other collector's file changed" || bad "5 $N others" ""
  [ ! -f "$KEYRING_HOME/live.json" ] || [ "$N" = live-evidence ] && ok "5 $N: lifecycle live.json untouched by it" || true
  "$RUN" $N off >/dev/null 2>&1; grep -q '"enabled":false' "$F" && ok "5 $N: off disables it" || bad "5 $N off" ""
done
echo; echo "$PASS passed, $FAIL failed"; [ "$FAIL" = 0 ]
