#!/bin/sh
# Starts the local demo (throwaway PostgreSQL + gateway), runs the HTTP-level access tests and the browser end-to-end
# test, and tears everything down. Synthetic data only; touches no remote project. Optional: screenshot directory.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
"$HERE/down.sh" >/dev/null 2>&1 || true
trap '"$HERE/down.sh" >/dev/null 2>&1' EXIT
"$HERE/up.sh" 8787 | tail -1
echo "== HTTP-level access tests (ordinary identities through the gateway)"
python3 "$HERE/../test/access_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/access_api_test.py"; exit 1; }
echo "== browser end-to-end (headless Chromium)"
node "$HERE/../test/e2e.mjs" ${1:+"$1"} | tail -3
