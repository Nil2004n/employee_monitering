#!/bin/sh
# Starts the local demo (throwaway PostgreSQL + gateway), runs every web check, and tears everything down. Synthetic data only;
# touches no remote project and calls no live API. Optional argument: a directory for screenshots.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
"$HERE/down.sh" >/dev/null 2>&1 || true
trap '"$HERE/down.sh" >/dev/null 2>&1' EXIT
"$HERE/up.sh" "${TEST_PORT:-8795}" | tail -1
echo "== CSP generator unit checks"
python3 "$HERE/../test/csp_unit_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED)"
echo "== HTTP-level access tests (ordinary identities through the gateway)"
python3 "$HERE/../test/access_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/access_api_test.py"; exit 1; }
echo "== sessions and timesheets API: ordinary identities, scoped access, exact numbers"
python3 "$HERE/../test/monitoring_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/monitoring_api_test.py"; exit 1; }
echo "== CPU/RAM, probes, devices: ordinary identities, minimised detail, honest gaps"
python3 "$HERE/../test/monitoring_b_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/monitoring_b_api_test.py"; exit 1; }
echo "== screenshots (metadata and objects), findings, activity, rating: ordinary identities"
python3 "$HERE/../test/monitoring_c_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/monitoring_c_api_test.py"; exit 1; }
echo "== tasks, submissions, private reviews: ordinary identities, state machine"
python3 "$HERE/../test/tasks_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/tasks_api_test.py"; exit 1; }
echo "== private profile and portfolio: ordinary identities and anonymous, allowlisted projection"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
python3 "$HERE/../test/portfolio_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/portfolio_api_test.py"; exit 1; }
echo "== browser end-to-end (headless Chromium, demo configuration)"
node "$HERE/../test/e2e.mjs" ${1:+"$1"} | tail -2
echo "== sessions and timesheets: manager and employee journeys, tampering, keyboard, wide and narrow layouts"
node "$HERE/../test/e2e_time.mjs" ${1:+"$1"} | tail -2
echo "== charts, probes, weekly timesheets, device context in real Chromium"
node "$HERE/../test/e2e_b.mjs" ${1:+"$1"} | tail -2
echo "== screenshots, findings, activity, rating in real Chromium"
node "$HERE/../test/e2e_c.mjs" ${1:+"$1"} | tail -2
echo "== task workflow (publish, submit, changes, resubmit, accept) in real Chromium (fresh demo data: the earlier API tests changed the shared database)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_tasks.mjs" ${1:+"$1"} | tail -2
echo "== task priority and estimate, search and sorting, workspace face, task time in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_fields.mjs" ${1:+"$1"} | tail -2
echo "== task board, statuses, activity history, several assignees, workspace archive and delete in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_board.mjs" ${1:+"$1"} | tail -2
echo "== application frame, dashboard, cross-workspace pages and coming-soon pages in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_dashboard.mjs" ${1:+"$1"} | tail -2
echo "== task management: create with status and due date, numbers, Created by, priority, edit, assignees, comments, drafts, delete, job title in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_taskmgmt.mjs" ${1:+"$1"} | tail -2
echo "== account page and chosen display name in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_account.mjs" ${1:+"$1"} | tail -2
echo "== global search in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_search.mjs" ${1:+"$1"} | tail -2
echo "== notifications: badge, list, mark read in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_notifications.mjs" ${1:+"$1"} | tail -2
echo "== direct messages: conversations, unread badge, who can read in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_messages.mjs" ${1:+"$1"} | tail -2
echo "== dashboard summary and cross-workspace Tasks and Members lists in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_crosslists.mjs" ${1:+"$1"} | tail -2
echo "== portfolio draft, preview, publish, anonymous view, unpublish in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_portfolio.mjs" ${1:+"$1"} | tail -2
echo "== workspace administration: sign-up, workspace creation, invitations, Owner/Admin/Collaborator, transfer (HTTP and real Chromium; new accounts, fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
python3 "$HERE/../test/admin_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/admin_api_test.py"; exit 1; }
node "$HERE/../test/e2e_admin.mjs" ${1:+"$1"} | grep -E "FAIL|passed"
node "$HERE/../test/concurrency_test.mjs" | grep -E "FAIL|passed"
echo "== Classroom roles, class code and membership: HTTP and real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
python3 "$HERE/../test/classroom_api_test.py" 2>&1 | grep -E "^(Ran|OK|FAILED|FAIL|ERROR)" || { python3 "$HERE/../test/classroom_api_test.py"; exit 1; }
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_classroom.mjs" ${1:+"$1"} | tail -2
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
echo "== display zone (IST), evidence rendering rules and extension manifests (node, no browser)"
node --test "$HERE/../test/ist_test.mjs" "$HERE/../test/evidence_unit_test.mjs" "$HERE/../../extension/chromium/test/manifests.test.mjs" "$HERE/../../extension/chromium/test/domain.test.mjs" 2>&1 | grep -E "^ℹ (tests|pass|fail)"
echo "== live board in real Chromium (fresh demo data)"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_live.mjs" | grep -E "FAIL|passed"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
echo "== session persistence and renewal (access tokens shortened to 8 s so renewal really happens)"
"$HERE/down.sh" >/dev/null 2>&1; AUTH_ACCESS_TTL_SECONDS=8 "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
node "$HERE/../test/e2e_session.mjs" | grep -E "FAIL|passed"
"$HERE/down.sh" >/dev/null 2>&1; "$HERE/up.sh" "${TEST_PORT:-8795}" >/dev/null
echo "== markup-like input across the whole app in real Chromium"
node "$HERE/../test/e2e_markup.mjs" | tail -2
echo "== npm run dev (frontend only, direct to the hosted origin): setup errors, CSP, intercepted test doubles, NO live call"
node "$HERE/../test/dev_hosted_test.mjs" | tail -1
echo "== the Node renderer matches the reviewed Python renderer"
node "$HERE/../test/render_parity_test.mjs" | tail -1
echo "== CSP header and meta in real Chromium (hosted-test configuration, no live API call)"
node "$HERE/../test/csp_browser.mjs" | tail -2
echo "== hosted-mode harness: fail-closed unit and CLI tests (no network, placeholder credentials)"
node --test "$HERE/../test/hosted_config_test.mjs" "$HERE/../test/hosted_cli_test.mjs" 2>&1 | grep -E "^ℹ (tests|pass|fail)"
echo "== hosted-mode dress rehearsal (local database, mock gateway, packaged agent; no live call)"
REH="$("$HERE/hosted_rehearsal.sh" 2>&1)"; echo "$REH" | grep -E "IDENTICAL|summary:|STOPPED|harness exit|leaks in|REHEARSAL|FAIL"
echo "$REH" | grep -q "^REHEARSAL OK" || { echo "RUN FAILED: the Phase 3a rehearsal did not pass"; exit 1; }
