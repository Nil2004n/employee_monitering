# Developing KeyRing

How to set up, run, test, change and ship each part. Read `docs/ARCHITECTURE.md` first for the picture.

## 1. What you need

| For | Needs |
|---|---|
| Agent (Java) | JDK 21+ with `jpackage`, Maven 3.9+, GNU make. Linux runtime extras: `libsecret-tools` (+ an unlocked keyring), `xprop`, `xprintidle`, an Xorg session. `make setup` installs what is missing (asks for sudo) |
| Web portal | Node 22+. **No `npm install` for the portal itself** (no dependencies) |
| Local demo and tests | PostgreSQL 17/18 server tools (`/usr/lib/postgresql/18/bin`, or set `PGBIN`), Python 3 with `psycopg`, Node 22+, `chromium` on the PATH |
| `pg` for the local gateway | `npm ci` at the repo root (the only npm dependency is `pg`) |
| Extension tests | Chromium and Firefox; `mvn -q compile` first |
| `setup.exe` | Go (see `installer/build.sh`) |

## 2. First day, in order

```sh
git clone https://github.com/Nil2004n/employee_monitering.git && cd employee_monitering
npm ci                                  # for the local-database tools
node web/dev/server.mjs                 # = npm run dev: the portal at http://127.0.0.1:8787/ against the HOSTED project (real accounts!)
# or, with synthetic data and no hosted contact:
web/dev/up.sh 8795                      # throwaway PostgreSQL + gateway; passwords in /tmp/hub-demo/passwords.json
web/dev/down.sh                         # stop and delete it
```
Demo users: `maya@example.test` (Owner/Admin of Design Team, Collaborator in Support), `eli`, `ana`, `sam`, `olive`, `nina` (all `@example.test`). See `docs/web/README.md` for a guided click-through.

Agent:
```sh
make setup                              # installs tools, builds the package, adds `keyring`, creates ~/.keyring-agent/keyring.properties
make start && make login EMAIL=you@example.com
make clock-in WS=<clock-in code>        # the workspace's clock-in code (shown on the workspace card)
keyring status                          # session, collectors, sync
```
`make help` lists every task. Configuration template: `config/keyring.sample.properties` (project URL + **publishable** key only; never a secret key).

## 3. The three ways to run the portal

| Command | Backend | Use for |
|---|---|---|
| `npm run dev` (root or `web/`) | **the real hosted project** (`web/supabase.public.js`). No database, no proxy. Sign-up creates real accounts | trying the portal against real data deliberately |
| `npm run dev:local` + `npm run db:start/setup/seed` | a local PostgreSQL (port 54329) with synthetic data, served by `web/dev/local-server.mjs` | day-to-day development without touching the hosted project |
| `web/dev/up.sh [port]` / `down.sh` | throwaway PostgreSQL in `/tmp/hub-demo` + the same server | **what all tests use** (they read `/tmp/hub-demo/port` and `passwords.json`) |

`web/dev/gateway.py` is an older Python stand-in for Supabase kept for some HTTP tests. Neither local server contains authorisation logic: every request runs in a transaction as the role the token names, so RLS, grants and function checks decide, exactly as PostgREST would. They do **not** prove PostgREST or GoTrue behaviour; only a hosted run does.

Static build for a host: `npm run build:hosted-test` writes the files, `build.json` and `csp-header.txt` to `.local/hosted-test`. The host must send the CSP **header** from that file. No deployment target has been chosen (owner decision); nothing is deployed.

## 4. Tests

| Layer | Command | Notes |
|---|---|---|
| Java unit/integration | `make test` (`mvn test`) | ~450 tests; 5 skipped on Linux (real-Windows ones) |
| SQL isolation | `sh supabase/tests/run_local.sh` (`make db-test`), `run_pg17.sh` | throwaway PostgreSQL; the authoritative check of every access rule |
| All web checks | `web/dev/run_checks.sh [screenshotDir]` (`npm test`) | brings the demo up on port 8795, runs everything, tears it down. Takes a while |
| One browser journey | `web/dev/up.sh 8795 && node web/test/e2e_dashboard.mjs && web/dev/down.sh` | each `e2e_*.mjs` starts its own headless Chromium through `web/test/cdp.mjs` and reads `/tmp/hub-demo`. Many need **fresh** demo data (restart the demo between them, as `run_checks.sh` does) |
| One HTTP suite | `python3 web/test/tasks_api_test.py` (demo running) | ordinary identities through the gateway |
| CSP | `python3 web/test/csp_unit_test.py`, `node web/test/csp_browser.mjs`, `node web/test/render_parity_test.mjs` | the policy is generated; see section 6 |
| Portal unit | `npm run test:unit` in `web/` | IST formatting and evidence rendering rules |
| Extension | `node extension/test/journey.mjs`, `node --test extension/chromium/test` | real Chromium/Firefox journeys |
| Consent prompts | `sh scripts/test-live-consent.sh`, `sh scripts/test-screenshot-renewal.sh` | |
| Hosted rehearsal | `web/dev/hosted_rehearsal.sh` | whole packet against a local database with a mock gateway; **no live call** |
| Installer | `cd installer && go test ./...` | |

Conventions in tests: each check prints `PASS`/`FAIL name <- detail`; failing exits non-zero; a test that touches shared demo data says so. Tests never call the hosted project unless run with the explicit `--hosted` harness (needs a mode-0600 credentials file and a publishable key in the environment).

**CI** (`.github/workflows/ci.yml`): Linux build + tests + `setup.exe` Go tests; Windows jobs (informational until they have had a green run). CI has no secrets and no hosted access. A green Windows job is runner evidence, not real-desktop verification. Past logs: `docs/history/ci-logs/`.

## 5. How to add a feature (the checklist that every change so far followed)

1. **Decide where the rule lives.** If it is about who may see/do something, it goes in SQL.
2. **Migration** (`supabase/migrations/<timestamp>_name.sql`), see `docs/supabase/DATABASE.md` section 3 for the rules. Never edit an applied one.
3. **SQL isolation test** in `supabase/tests/`, registered in `run_local.sh`. Include a refusal for peer, other tenant, no employee record and anonymous.
4. **Wrapper** in `web/api.js` (parameters named exactly as the SQL `p_...`).
5. **UI** in the proper page file. Use `h()` from `ui.js` (text only) and widgets from `kit.js`. No `innerHTML`, no `style=` attributes. Give interactive elements `data-testid` for the tests.
6. **Add new web files** to the `FILES` list of **both** `web/dev/render.py` and `render.mjs`, and to `serve_static.py`, `gateway.py`, `server.mjs`, `local-server.mjs`. Add new MIME types to the same servers.
7. **Tests:** an HTTP test (`web/test/*_api_test.py`) and a browser journey (`web/test/e2e_*.mjs`), registered in `web/dev/run_checks.sh`. Include markup-like input (`<b>x</b>`) if the feature shows user text (`e2e_markup.mjs`).
8. **Docs:** update `docs/api/api_doc.md`, the feature's contract in `docs/supabase/contracts/`, `docs/web/README.md` if a page was added, and move the item out of `docs/pending.md`.
9. **Ask before applying the migration to the hosted project.**

Agent changes: keep the single HTTP client (`SupabaseClient`); every upload stays an idempotent upsert on a client-generated id; never delete local evidence before the server confirms; add a consent prompt for any new collector and keep it **off** by default; add tests next to the class (`src/test/java/...`, with `testkit/` helpers and fake servers).

## 6. The Content-Security-Policy and the two renderers

`index.html` holds a CSP placeholder. `web/dev/render.py` (reviewed source of truth) and `render.mjs` (used by `npm run dev`) each write the same policy into the meta tag, `csp-header.txt`, and a generated `config.js`. Policy summary: `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self' <pinned project origin>`, header adds `frame-ancestors 'none'`. `render.py` refuses any origin other than the reviewed project and any key that is not `sb_publishable_...`.
If you change the policy: change **both** renderers, update `test/csp_unit_test.py`, run `render_parity_test.mjs` and `csp_browser.mjs`.
Because of the CSP: no inline styles (use `el.style.prop = ...`), no inline event handlers, no external fonts/images/scripts.

## 7. Releases and hosted changes

Current state: the portal is not deployed; the agent is built locally (unsigned development packages in `dist/`); the hosted Supabase project has all migrations through `20261222` applied (see `docs/supabase/DATABASE.md`). There is no signed installer, MSI, notarised macOS build, or auto-update.

Approval gates (the owner decides each separately): applying a migration; deleting synthetic hosted data (`docs/supabase/records/FIXTURES.md`); revoking leftover table privileges on the 10 older tables; renaming `0001`-`0004`; turning on portfolio publishing; deploying the portal; rolling the agent out to real employees (needs disclosure/consent/retention decisions; `docs/history/handover.md` "Blockers").

Packaging: `sh scripts/dist.sh` (Linux/macOS), `java scripts/Package.java` (Windows) -> `dist/keyring-agent-<version>-<os>-<arch>/`. Build on the OS you target.

## 8. Troubleshooting (developer side)

| Symptom | Cause / fix |
|---|---|
| `/tmp/hub-demo exists: run web/dev/down.sh first` | a previous demo is still there: `web/dev/down.sh` |
| e2e test fails on data that "should" exist | a previous test changed the shared demo database; restart the demo (`down.sh; up.sh 8795`) |
| `npm run dev` stops with a setup error naming `web/supabase.public.js` | the publishable key is missing or a placeholder; it must start with `sb_publishable_` |
| Portal calls fail with "Cannot reach the service" | CSP `connect-src` blocks the origin, or the project URL is not the pinned one |
| A new web file is 404 / blocked | not in the `FILES` list of both renderers or the dev servers |
| HTTP 409 on a task action | stale revision or already-done action (`55000`/`40001`/`23505` are all shown as 409) |
| `supabase db push` wants to re-apply `0001`-`0004` | do not run it (see `docs/supabase/DATABASE.md`, known inconsistency) |
| Agent: `the KeyRing agent is not running` / `sync: AUTH_REQUIRED` / `collection paused` | see the troubleshooting table in `docs/agent/README.md` section 7 |

## 9. Reading order for new developers

1. `README.md` (what it is, how the agent is used) -> 2. `docs/ARCHITECTURE.md` -> 3. this file -> 4. `docs/api/api_doc.md` and `docs/supabase/DATABASE.md` -> 5. `docs/supabase/README.md` (contract index) -> 6. `docs/web/README.md` (portal details and click-throughs) -> 7. `docs/pending.md` (what to build next) -> 8. `docs/history/handover.md`/`docs/history/status.md` only for history and verification evidence.
