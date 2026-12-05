#!/bin/sh
# End-to-end check of the screenshot re-acknowledgment through the REAL `keyring` command in a pseudo-terminal, against a THROWAWAY profile
# (KEYRING_HOME in a temp dir). Needs `script` (util-linux) and a compiled source tree (mvn compile). Touches no real profile, no network, no hosted service.
#   1. an opt-in recorded for the OLD wording is not honoured: status says renewed acknowledgment is required
#   2. answering "no" (or anything but "yes") leaves screenshots off and EVERY settings file byte-identical (the other collectors included)
#   3. no terminal and no --yes: refused (exit 2), nothing changes
#   4. answering "yes" records the NEW disclosure version, turns screenshots on, and changes no other collector's file
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"; RUN="$HERE/run-cli.sh"
T="$(mktemp -d /tmp/kr-shot.XXXXXX)"; trap 'rm -rf "$T"' EXIT
export KEYRING_HOME="$T/profile"; mkdir -p "$KEYRING_HOME"; chmod 700 "$KEYRING_HOME"
printf 'supabase.url=http://127.0.0.1:1\nsupabase.anon.key=sb_publishable_TESTONLYDUMMYKEY0123456789\n' > "$T/keyring.properties"; export KEYRING_CONFIG="$T/keyring.properties"
PASS=0; FAIL=0; ok() { PASS=$((PASS+1)); echo "PASS $1"; }; bad() { FAIL=$((FAIL+1)); echo "FAIL $1  <- $2"; }
sum() { (cd "$KEYRING_HOME" && for f in screenshots.json activity.json apps.json domains.json monitoring.json; do [ -f "$f" ] && sha256sum "$f" || echo "absent $f"; done); }
OTHERS="activity.json apps.json domains.json monitoring.json"
othersum() { (cd "$KEYRING_HOME" && for f in $OTHERS; do sha256sum "$f"; done); }
# a profile as an older agent left it
printf '{"enabled":true,"enabledAt":1700000000000,"features":["screenshots"],"disclosure":"screenshots/2:interval=300:blur=0"}' > "$KEYRING_HOME/screenshots.json"
printf '{"enabled":true,"enabledAt":1700000000001,"features":["idle"],"disclosure":"work-activity/2"}' > "$KEYRING_HOME/activity.json"
printf '{"enabled":true,"enabledAt":1700000000003,"sources":["journal-user"],"disclosure":"log-monitoring/1"}' > "$KEYRING_HOME/monitoring.json"
"$RUN" apps on --yes >/dev/null 2>&1; "$RUN" domains on --yes >/dev/null 2>&1
[ -f "$KEYRING_HOME/apps.json" ] && [ -f "$KEYRING_HOME/domains.json" ] || { echo "setup failed: apps/domains consent not written"; exit 1; }
BEFORE="$(sum)"; OTHERS_BEFORE="$(othersum)"

S="$("$RUN" screenshots status 2>&1)"
echo "$S" | grep -q "renewed acknowledgment required" && echo "$S" | grep -q "NOT honoured" && ok "1 status: the old opt-in is not honoured and says a renewed acknowledgment is required" || bad "1 status" "$S"
echo "$S" | grep -qi "screenshots: ON" && bad "1b capture must be off" "$S" || ok "1b capture is off (status does not say ON)"
[ "$(sum)" = "$BEFORE" ] && ok "1c looking at the status changed no file" || bad "1c status changed a file" "$(sum)"

ask() { # $1 = text to type at the prompt; prints the CLI output; runs in a pseudo-terminal so the CLI really prompts
  printf '%s\n' "$1" | script -qec "$RUN screenshots on" /dev/null 2>&1; }
OUT="$(ask no)"
echo "$OUT" | grep -q "WHO CAN READ THE UPLOADED IMAGES" && echo "$OUT" | grep -q "viewer adds no access beyond the policy above" && ok "2a the prompt shows the new text: who can read the images, and that the viewer is on and adds no access of its own" || bad "2a text" "$OUT"
echo "$OUT" | grep -q "not enabled" && ok "2b answering 'no' says 'not enabled'" || bad "2b" "$OUT"
[ "$(sum)" = "$BEFORE" ] && ok "2c after 'no': screenshots.json and every other collector file are byte-identical" || bad "2c a file changed after 'no'" "$(sum)"
for a in "" "y" "YES please" "yes!" "ok"; do OUT="$(ask "$a")"; [ "$(sum)" = "$BEFORE" ] || bad "2d answer '$a' changed a file" "$(sum)"; done; ok "2d empty, 'y', 'YES please', 'yes!' and 'ok' are not acknowledgment: nothing changed"
OUT="$("$RUN" screenshots on < /dev/null 2>&1)"; RC=$?
[ "$RC" = 2 ] && echo "$OUT" | grep -q "no terminal to confirm" && [ "$(sum)" = "$BEFORE" ] && ok "3 no terminal and no --yes: refused (exit 2), nothing changed" || bad "3" "rc=$RC $OUT"
"$RUN" screenshots status 2>&1 | grep -q "renewed acknowledgment required" && ok "3b still off, still asking for renewed acknowledgment" || bad "3b" ""

OUT="$(ask yes)"
echo "$OUT" | grep -q "screenshots monitoring is ON" && ok "4a typing 'yes' to the NEW text turns screenshots on" || bad "4a" "$OUT"
grep -q '"disclosure":"screenshots/4:' "$KEYRING_HOME/screenshots.json" && ok "4b the stored opt-in now records the NEW disclosure version (screenshots/3)" || bad "4b" "$(cat "$KEYRING_HOME/screenshots.json")"
[ "$(othersum)" = "$OTHERS_BEFORE" ] && ok "4c the other collectors' settings files are byte-identical to before" || bad "4c" "$(othersum)"
"$RUN" screenshots status 2>&1 | grep -q "screenshots: ON" && ok "4d status now says ON" || bad "4d" "$("$RUN" screenshots status 2>&1 | tail -3)"
"$RUN" screenshots off >/dev/null 2>&1; [ "$(othersum)" = "$OTHERS_BEFORE" ] && ok "4e turning screenshots off leaves the other collectors untouched" || bad "4e" ""
echo; echo "$PASS passed, $FAIL failed"; [ "$FAIL" = 0 ]
