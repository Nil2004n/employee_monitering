# Tests

KeyRing has four families of tests. **None of them touches the hosted project** unless you deliberately run the hosted harness (section 6). All use synthetic data.

| Family | Where | What it proves | Run |
|---|---|---|---|
| Agent (Java) | `src/test/java/` | agent rules, upload behaviour against a fake server, collectors, analysis, window text | `make test` (`mvn test`) |
| Database (SQL) | `supabase/tests/` | **every access rule**, on a throwaway local PostgreSQL | `sh supabase/tests/run_local.sh` |
| Portal HTTP | `web/test/*_api_test.py` | the same rules through the HTTP gateway as ordinary signed-in identities | part of `web/dev/run_checks.sh` |
| Portal browser | `web/test/e2e*.mjs` and `csp_*` | real headless Chromium journeys, markup safety, CSP | part of `web/dev/run_checks.sh` |
| Extension | `extension/chromium/test`, `extension/test/journey.mjs` | domain extraction, manifests, real browser journeys with the native host | `node --test extension/chromium/test`; `node extension/test/journey.mjs` (needs `mvn -q compile`) |
| Installer | `installer/setup_test.go`, PowerShell self-tests | `setup.exe` steps | `cd installer && go test ./...` |

## 1. Running everything for the portal

```sh
web/dev/run_checks.sh [screenshotDir]
```
It stops any old demo, starts a throwaway PostgreSQL and the gateway on port 8795 (`TEST_PORT` changes it), runs each suite in order and tears everything down. Many browser suites need **fresh** data, so the script restarts the demo between them. Needs PostgreSQL 17/18 tools (`PGBIN`), Python 3 with `psycopg`, Node 22+, `chromium` on the PATH.

Running one suite by hand:
```sh
web/dev/up.sh 8795                      # state in /tmp/hub-demo (port, passwords.json)
node web/test/e2e_dashboard.mjs         # or: python3 web/test/tasks_api_test.py
web/dev/down.sh
```
Output is `PASS name` / `FAIL name <- detail` plus a total; the exit code is non-zero on any failure. Pass a directory as the first argument to save screenshots.

## 2. Database tests (`supabase/tests/`)

`run_local.sh` builds two throwaway databases (`current` = migrations without the TRUNCATE revoke, `latest` = all), loads `local_stub.sql` (stand-ins for Supabase roles, `auth` and `storage`), applies every migration, then runs the isolation files. `run_pg17.sh` does the same on PostgreSQL 17. A full run is about 1,670 PASS lines per database build (`current` and `latest`) plus the upgrade test. **Every test runs in its own clone of the migrated database** (`qt` in the scripts), so fixtures may reuse ids and codes without colliding. Each `*_isolation.sql` uses ordinary roles (`authenticated`, `anon`) with a JWT subject for every checked statement and **aborts on any mismatch**. Cases always include: the right person, a same-workspace peer, another workspace's manager, another tenant, a signed-in account with no employee record, and anonymous.

| File | Area |
|---|---|
| `hub_isolation.sql`, `same_workspace_isolation.sql` | workspace hub, People, announcements, peers in one workspace |
| `classroom_isolation.sql`, `workspace_admin_isolation.sql` | roles, class code, sign-up, workspaces, invitations, ownership transfer, monitoring access |
| `monitoring_isolation.sql`, `monitoring_telemetry_isolation.sql`, `monitoring_evidence_isolation.sql` | sessions/timesheets, CPU/RAM/probes/devices, screenshots/findings/activity/rating |
| `live_board_isolation.sql`, `live_evidence_isolation.sql` | live board, one-minute batches |
| `analysis_isolation.sql`, `activity_isolation.sql` | log-analysis and activity tables |
| `tasks_isolation.sql`, `task_time_isolation.sql`, `task_fields_isolation.sql`, `task_board_isolation.sql` | tasks, reviews, time, priority/search, statuses/board/assignees/history/archive |
| `task_board_upgrade.sh` (+ `_seed.sql`, `_check.sql`) | upgrade path: data created before the board migration behaves under the new rules |
| `task_management_isolation.sql` (193 checks), `task_management_upgrade.sh` | edit, delete, numbers, assignees, comments, drafts, job title; and the upgrade of existing tasks |
| `portfolio_isolation.sql`, `profile_isolation.sql`, `search_isolation.sql`, `notifications_isolation.sql`, `messages_isolation.sql`, `dashboard_isolation.sql` | the matching features |
| `truncate_privilege.sql` | TRUNCATE is denied to clients after its revoke migration |
| `schema_fingerprint.sql` | read-only hashes of the schema, for comparing a local build with the hosted project |
| `agent_compat.sh` (+ `.sql`, `_seed.sql`) | the agent's exact server interactions as the signed-in employee |

When you write a new one, prove it can fail: weaken the rule temporarily and see the test catch it ("deliberate weakening"; recorded in each contract).

## 3. Portal HTTP suites (`web/test/*_api_test.py`)

`access_api_test` (hub), `classroom_api_test`, `admin_api_test`, `monitoring_api_test`, `monitoring_b_api_test`, `monitoring_c_api_test`, `tasks_api_test`, `portfolio_api_test`. They call the gateway with real tokens and check status codes and exact numbers. `csp_unit_test.py` checks the generated Content-Security-Policy.

## 4. Portal browser suites (`web/test/`)

Shared driver: `cdp.mjs` (a minimal DevTools-protocol helper; no dependencies). Each suite launches its own headless Chromium.

| Suite | Journey |
|---|---|
| `e2e.mjs` | sign-in, workspace landing, announcements, role-based views |
| `e2e_admin.mjs`, `e2e_classroom.mjs` | sign-up and confirmation, create workspace, invitations, roles, class code, transfer |
| `e2e_time.mjs`, `e2e_b.mjs`, `e2e_c.mjs`, `e2e_live.mjs` | sessions and timesheets; charts and probes; screenshots, findings, activity, rating; live board |
| `e2e_tasks.mjs`, `e2e_fields.mjs`, `e2e_board.mjs` | publish/submit/review loop; priority, search, sort, task time; statuses, board, assignees, archive/delete |
| `e2e_dashboard.mjs`, `e2e_crosslists.mjs` | application frame, Dashboard, Tasks, Activity Monitoring, cross-workspace lists |
| `e2e_taskmgmt.mjs` | create with status and due date, task numbers, Created by column and filter, inline priority, Edit drawer (fields, assignees, comments), drafts, delete, job title, the Collaborator's view |
| `e2e_notifications.mjs`, `e2e_messages.mjs`, `e2e_search.mjs`, `e2e_account.mjs` | the same-named features |
| `e2e_portfolio.mjs` | draft, preview, publish, anonymous view, unpublish |
| `e2e_session.mjs` | sign-in persistence and token renewal (access tokens shortened to 8 s) |
| `e2e_markup.mjs` | markup-like text everywhere is shown as text |
| `concurrency_test.mjs` | races in real parallel database sessions (two ownership transfers, one invitation accepted twice) |
| `csp_browser.mjs`, `render_parity_test.mjs` | the served CSP in real Chromium; the Node renderer equals the Python renderer |
| `ist_test.mjs`, `evidence_unit_test.mjs` | time display rules (IST) and evidence rendering rules, no browser |
| `dev_hosted_test.mjs`, `dev_workflow.mjs` | `npm run dev` (frontend-only, no live call) and `npm run dev:local` from a clean checkout |

## 5. Agent tests (`src/test/java/com/keyring/`)

JUnit tests mirror the main packages (`agent`, `auth`, `sync`, `collect`, `analysis`, `activity`, `daemon`, `platform`, `secure`, `tasks`, `ui`, `util`, `cli`). `testkit/` has `FakeSupabase` (an in-process fake server), `FakeVault` (key store) and `JsonBody`. About 450 tests; 5 are skipped on Linux (they need real Windows) and the Windows CI jobs skip the Linux-only ones. Uploads are tested against the fake, so they prove **client behaviour, not server RLS** (that is the SQL tests' job).
Shell checks: `scripts/test-live-consent.sh` (consent prompts through a real terminal), `scripts/test-screenshot-renewal.sh`.

## 6. Hosted harness (never runs by default)

`web/test/hosted_e2e.mjs` is the synthetic hosted-verification harness (see `docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md`). It needs `--hosted --project <ref> --creds FILE` (a file with mode exactly 0600; credentials are never accepted on the command line) and `HUB_PUBLISHABLE_KEY` in the environment; `hosted_audit.mjs` checks every request it makes (pinned origin, publishable key only, allow-listed paths). `hosted_config.mjs` and `hosted_api.mjs` are its parts; `hosted_config_test.mjs` and `hosted_cli_test.mjs` test its fail-closed behaviour without network. `web/dev/hosted_rehearsal.sh` rehearses the whole sequence locally against a mock gateway (`HUB_HARNESS_NO_LIVE=1` makes a live request impossible). **Do not point it at a project without the owner's approval.**

## 7. CI

`.github/workflows/ci.yml`: Linux build + Java tests + `setup.exe` Go tests and cross-build; Windows jobs (experimental, informational). No secrets, no hosted access. A green Windows job is runner evidence, not real-desktop verification. History: `docs/history/report.md` and `docs/history/ci-logs/`.
