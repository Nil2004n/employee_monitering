#!/bin/sh
# Starts the local demo (throwaway PostgreSQL + gateway), runs every web check, and tears everything down. Synthetic data only;
# touches no remote project and calls no live API. Optional argument: a directory for screenshots.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
"$HERE/down.sh" >/dev/null 2>&1 || true
trap '"$HERE/down.sh" >/dev/null 2>&1' EXIT
"$HERE/up.sh" 8787 | tail -1
echo "== CSP generator unit checks"
python3 "$HERE/../test/csp_unit_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED)"
echo "== HTTP-level access tests (ordinary identities through the gateway)"
python3 "$HERE/../test/access_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/access_api_test.py"; exit 1; }
echo "== browser end-to-end (headless Chromium, demo configuration)"
node "$HERE/../test/e2e.mjs" ${1:+"$1"} | tail -2
echo "== CSP header and meta in real Chromium (hosted-test configuration, no live API call)"
node "$HERE/../test/csp_browser.mjs" | tail -2
