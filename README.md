# KeyRing

KeyRing is an employee work-monitoring and task-management system for teams:

- a **desktop agent** (Java; command line `keyring` and a small window) that records work sessions and, only with the person's consent, evidence such as CPU/RAM, screenshots, app and site usage, idle time and system-log findings, and uploads it;
- a **web portal** (`web/`, static files, no build step) for workspaces, people, tasks with private reviews, a dashboard, activity monitoring, notifications, messages and an opt-in portfolio;
- a **Supabase backend** (`supabase/`): PostgreSQL with row-level security and about 115 SQL functions. There is no server of our own: the browser and the agent talk directly to Supabase, and **every access rule lives in the database**.

Linux/X11 is the supported agent platform; Windows is experimental; macOS is unrun. The portal is not deployed yet; the hosted Supabase project (`peicgddznzeumuftieok`) holds the migrations through `20261222`.

## Where to start (documentation map)

| You want to... | Read |
|---|---|
| understand the whole system in 15 minutes | `docs/ARCHITECTURE.md` |
| set up, run, test, add a feature, release | `docs/DEVELOPMENT.md` |
| call or change the backend | `api_doc.md` (every function, parameter, rule and error) |
| know the tables, access rules, migrations and their hosted status | `docs/DATABASE.md`, then `supabase/README.md` (index of the per-feature contracts) |
| work on the portal | `web/README.md` (files, click-throughs, CSP, hosted-mode harness) |
| use or install the agent | the rest of this file (sections 1 to 9), `installation.md` |
| work on the browser extension | `extension/chromium/README.md` |
| Windows and macOS status | `installation.md` section 7, `docs/platforms/cross_platform_implementation_status.md`, `docs/platforms/windows_port_plan.md`, `docs/platforms/cross_platform_agent_plan.md` |
| see what is left to build | `pending.md` (sections A to G, in build order) |
| see history, evidence and open blockers | `docs/history/handover.md` (blockers, approvals), `docs/history/status.md` (dated verification log), `docs/history/plan.md` (phases), `docs/history/report.md` (CI history) |

Documentation rule for this repository: **when you change behaviour, update `api_doc.md` and the matching contract in the same commit**, and move finished items out of `pending.md`.

## Repository map

```
src/main/java/com/keyring/   desktop agent (packages explained in docs/ARCHITECTURE.md section 5)
src/test/java/               agent tests (JUnit); testkit/ holds fakes
web/                         portal (index.html, app.js, api.js, pages *.js, style.css), dev/ (servers, renderers, demo), test/ (e2e + HTTP + CSP tests)
supabase/migrations/         the schema, append-only
supabase/tests/              SQL isolation tests (throwaway local PostgreSQL)
supabase/*.md                feature contracts and verification records
extension/                   browser extension for domain reporting (Chromium MV3, Firefox) and its tests
installer/                   Go source of the unsigned Windows setup.exe; scripts/ and mk/ and Makefile: build, package, platform tasks
config/                      keyring.sample.properties (agent settings template; never commit real secrets)
ui/                          design mockups the portal screens were built from (dashboard-original.jpg is the first one)
docs/                        ARCHITECTURE.md, DEVELOPMENT.md, DATABASE.md; history/ (status, handover, plan, CI report and logs); platforms/ (Windows and macOS plans)
api_doc.md                   API reference
pending.md                   to-do list for the next developer
```

## Quick start

```sh
# portal against synthetic local data (no hosted contact); needs PostgreSQL tools, Node 22+, python3 psycopg, chromium for tests
npm ci && web/dev/up.sh 8795        # http://127.0.0.1:8795/ ; passwords in /tmp/hub-demo/passwords.json ; web/dev/down.sh to stop
# all portal checks
web/dev/run_checks.sh
# SQL tests
sh supabase/tests/run_local.sh
# agent
make setup && make start && make login EMAIL=you@example.com
mvn test
```
Details and troubleshooting: `docs/DEVELOPMENT.md`.

---

# Part 1: the desktop agent (user guide and behaviour)

A Java employee application: a background agent that records work sessions and
evidence inside the employee's own desktop session, with a CLI and a JavaFX
window as its clients, and automatic upload to Supabase.

**Status:** Linux/X11 is the only **supported** platform: Phase 2 and the log-monitoring milestone are closed (`docs/history/status.md`), verified on Linux/X11 including live uploads and tenant isolation
against the Supabase project. **Windows is experimental:** setup, the agent, the optional collectors (including Windows Event Log monitoring) and browser-host registration run green on
GitHub Actions Windows runners (Windows Server 2022 and 2025), but **not yet on a real Windows desktop**, so no Windows collector is verified and Windows is not supported
(`installation.md` section 7, `docs/platforms/cross_platform_implementation_status.md`). macOS is unverified. Sign-in with a real (non-test) account and Windows/macOS verification on real machines are pending (see `docs/history/status.md`).

## 1. Requirements

| | |
|---|---|
| Tested | Kali Linux x86_64, XFCE/X11, JDK 21 |
| Build | JDK 21+ with `jpackage`, Maven 3.9+ (network on first build) |
| Run (packaged) | nothing else; the Java runtime is bundled |
| Linux key store | `libsecret-tools` (`secret-tool`) and an unlocked Secret Service keyring |
| Linux desktop | Xorg session (Wayland screenshots are reported unsupported) |
| Windows 11 x64 (experimental) | JDK 21 with `jpackage`, Maven, GNU make **or** `setup.exe` (no make needed), PowerShell 5.1+ (`make install-win` or `setup.exe` installs the build tools); runs from a per-user folder, no administrator rights. CI-runner evidence only; Windows 10 x64 untested |
| macOS | code and packaging present, **not run** |

On Debian-like systems: `sudo apt install libsecret-tools`. Without a usable
key store the agent still records session times, but stores no evidence and
cannot keep a sign-in; it says so in `keyring status`.

## 2. Build and test

```sh
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64   # any JDK 21+
mvn test                       # 452 tests (Linux: 5 skipped, the real-Windows ones; the Windows CI jobs skip the Linux-only ones)
sh scripts/dist.sh             # Linux/macOS package with bundled runtime
java scripts\Package.java      # the same on Windows (experimental: see below)
```

**Windows (experimental, from PowerShell; details in `installation.md` section 7):**
```powershell
winget install --id Git.Git -e ; winget install --id ezwinports.make -e   # once; then open a new terminal
make install-win      # JDK 21, Maven, Firefox if missing; changes nothing in your user environment
make setup-win        # builds the package, adds keyring and keyring-ui to your user PATH, creates the settings
make login you@example.com ; make start ; keyring-ui        # make ui if the terminal is stale
make windows-collectors-on ; make stop ; make start ; make consents   # collectors are off until you allow them and consent
make browser          # registers the browser host (Chrome, Edge, Firefox); load the extension once
```
**Without make: `setup.exe`.** Double-click `setup.exe` in the KeyRing folder: a window installs the tools, builds and sets KeyRing up, registers the browsers, starts the agent, then
offers the optional features (each with its own **Allow** / **Cancel**; Cancel is the default and records nothing), signs you in (the password goes only to `keyring`, never saved or logged)
and opens the KeyRing window. It runs the same `scripts\windows\keyring.ps1` steps as the Makefile, in the same order. Terminal options (`--dry-run`, `--only status`, `--skip-install`, ...) are in
`installation.md` section 7. It is built from `installer/` (Go; `installer/build.sh`) and is **unsigned** (SmartScreen may warn). Evidence: Go and PowerShell self-tests, and CI builds and runs its steps
on two Windows Server runners; the window itself has **not** been seen or clicked on a real Windows desktop.

The Windows collectors (foreground application, idle time, screenshots, browser domains, Event Log monitoring) are implemented but **unverified on a real desktop** and sit behind
`make windows-collectors-on` plus the usual per-collector consent. There is no signed installer, MSI or uninstaller yet (`setup.exe` is an unsigned launcher for the same steps).

Output: `dist/keyring-agent-<version>-<os>-<arch>/` and an archive of it. Packages
are unsigned development builds, not installers. Build on the OS you target.

| OS | Command-line launcher inside the package | Window |
|---|---|---|
| Linux | `keyring/bin/keyring` | `keyring/bin/keyring-ui` |
| macOS | `keyring.app/Contents/MacOS/keyring` | `.../MacOS/keyring-ui` |
| Windows | `keyring\keyring.exe` | `keyring\keyring-ui.exe` |

From the source tree on Linux/macOS use `scripts/run-cli.sh` and
`scripts/run-ui.sh`.

## 3. Daily use

**First time on a machine, and after pulling changes: `make setup`.** One step that (1) installs what is missing with your package manager (JDK 21 with jpackage, Maven,
`secret-tool` and a desktop keyring, `xprop`, `xprintidle`; it asks for your sudo password and only installs what `make deps-check` reports missing; Chromium and the
browser extension are optional and are not installed), (2) builds the package with its bundled Java runtime (a running agent is stopped first and started again
afterwards; nothing is clocked out), (3) adds the `keyring` command for your user (`make link`), and (4) creates `~/.keyring-agent/keyring.properties` if it is missing,
taking the project's public URL and publishable key from `web/supabase.public.js` (an existing settings file is never changed). It is safe to run again: nothing is
rebuilt unless the sources changed. Then `make start`, `make login EMAIL=you@example.com`, `make clock-in WS=<workspace code>`. `make deps-check` only reports;
`make deps` only installs; `make test` runs the application tests. Collectors stay off until you consent to each (`keyring screenshots|monitor|activity|apps|domains on`).

Shortcut: `make help` lists tasks (`make keyring` installs the key-store tool,
`make start`, `make login EMAIL=...`, `make clock-in WS=...`, `make stop`).

Add the `keyring` command first: `make link` (your user, no sudo; points at the
build in `dist/`) or `make install` (all users, sudo). Then `keyring start`,
`keyring stop`, `keyring restart`, `keyring ui`, `keyring logs`,
`keyring clock-in CODE`, `keyring break Lunch`, and the commands below.

```sh
keyring start                       # background agent (the window also starts it)
keyring login you@example.com       # email and password, handed to the agent
keyring clock-in --workspace TEST-WS
keyring status                      # session, collectors, evidence, sync
keyring break -m "Lunch"            # collection pauses
keyring resume
keyring clock-out                   # local and immediate; upload follows automatically
keyring recover                     # acknowledge an interruption
keyring monitor [on|off|status]     # log monitoring (see Collection)
keyring activity [on|off|status]    # idle time and input recency (off until enabled; needs the xprintidle package, tested 0.3.0-1)
keyring rating                       # latest activity-based rating with its breakdown (needs a policy; see supabase/RATING_CONTRACT.md)
keyring live [on|off|status]         # send start/break/resume/finish while a session runs (off until you enable it; applies from your next clock-in)
keyring live-evidence [on|off|status]  # send the evidence you enabled in one-minute batches while a session runs (off until you enable it)
keyring live-screenshots [on|off|status]  # also send screenshots while a session runs (a further, separate choice)
keyring screenshots [on|off|status]  # screen images of one display (off until enabled; the text you acknowledge says who can read the uploaded images; see supabase/SCREENSHOTS.md)
keyring domains [on|off|status]     # browser domains via the Chromium extension (see extension/chromium/README.md)
keyring browser install|uninstall   # register the native-messaging host for one explicit extension id
keyring apps [on|off|status]        # foreground application usage (off until enabled; needs xprop and an EWMH window manager)
keyring findings                    # latest explainable results
keyring upload [session-id]         # retry now
keyring shots | keyring fetch-shot <id> [--out file]
keyring stop | restart | logs | ui
keyring agent install | uninstall   # start at login
keyring collect                     # foreground diagnostic collector, only without an agent
```

Exit codes: 0 ok · 2 usage · 3 state conflict or agent not running ·
4 configuration/sign-in · 1 storage or upload error.

Without a running agent, `clock-out`, `break`, `status` and `upload` still work
locally; `clock-in`, `resume` and `recover` need the agent.

## 4. Behaviour

**Agent.** One per profile (`KEYRING_HOME`, default `~/.keyring-agent`), owning the only
collector. Clients connect over a Unix domain socket restricted to the same OS
user; there is no network listener apart from the short-lived `127.0.0.1`
sign-in callback. Closing the window changes nothing.

**Recovery.** After any agent start with an open session — crash, reboot,
logout, stop — and after more than 2 minutes of silence while collecting
(suspend, stall, clock jump), collection stays paused until `keyring recover` or the
window button. Nothing is recorded for the gap; acknowledging adds a
`RECOVERY_ACK` event to the session.

**Collection.** Only for a bound session in `RUNNING`: not during breaks, after
clock-out, before sign-in, or after offline authorization expires. Readings that
finish after a boundary are discarded.

| Collector | Default | Content | Limits |
|---|---|---|---|
| CPU, RAM | 5 s | system CPU %, memory bytes | |
| Screenshots | 1800 s (30 min) | one selected display, JPEG | no Wayland; no video |
| Processes | 60 s | own processes: name, pid, CPU %, RSS (top 15) | no arguments or titles |
| Network | 30 s | interface byte counters; Linux: TCP connections per own process | no payloads or addresses; no per-process bytes |
| GPU | 30 s | utilization, VRAM | NVIDIA or Linux amdgpu only |
| Location | **off** | coordinates, accuracy, time, source, permission | Windows service or Linux `geoclue-2-demo`; not macOS |

Never collected: keystrokes, clipboard, passwords, packet contents, repository
contents. An unavailable measurement says nothing about activity.

**Log monitoring (off by default; Linux journal only).** `keyring monitor on`
shows exactly what will be read and asks you to confirm; `keyring monitor off`
stops it at once; `keyring monitor` and `keyring findings` show state, sources and
permissions, last event, coverage, dropped events, the latest findings, pending
and confirmed uploads, and what to do about a problem. While a session is
RUNNING the agent reads selected journal entries (crashes, service failures,
restarts, resource pressure, connectivity, suspend), analyses them on this
computer with fixed rules, and keeps only derived counts and findings. It reads
nothing before you turn it on, during breaks, after clock-out, or for the gap
after a restart. Raw log text is discarded; application names are kept only if
you list them in `logs.approved-apps`. Results upload after clock-out, with the
session. It makes no productivity assessment. Details: `supabase/ANALYSIS_CONTRACT.md`.

**Synchronization.** Closed sessions upload automatically (open sessions wait for
clock-out). Session times and events go first, then evidence. States:
`pending` → `partial` (times confirmed) → confirmed. Failures retry from 5 s up
to 5 min with jitter. `AUTH_REQUIRED` waits for `keyring login`; no sign-in prompt appears by
itself. Local evidence is deleted only after the server confirms the session.

**Offline authorization.** Cached workspace membership permits clock-in and
collection for `auth.offline-max-days` (default 7) after the server last
confirmed it. Removing someone's access takes effect only when their device next
reaches the server, or when that period ends. It is **not** instant revocation.

## 5. Local data and protection

| Under the profile | Protection |
|---|---|
| `telemetry/`, `screenshots/` | AES-256-GCM, key in the OS key store |
| `auth.enc` (only with `auth.persist-tokens=true`) | same; default sign-in is memory-only |
| `keys/key.id` | fingerprint of the key, never the key |
| `session.json`, `outbox/`, `recovery.json`, logs | owner-only, **not encrypted**, so clock-out never needs the key; includes break reasons |
| `telemetry/<session>/analysis*.json*` | AES-256-GCM, like other evidence |
| `monitoring.json` | owner-only, not encrypted; the log-monitoring choice and the disclosure version you accepted |
| `quarantine/` | damaged records kept for diagnosis (as stored) |
| `retrieved-*.jpg` | plaintext copies you asked `fetch-shot` for |

Encryption protects against other accounts and a copied disk or backup. It does
not protect against software running as the same user, which can ask the key
store too.

With memory-only sign-in, restarting the agent signs you out: sign in again
before collection can continue.

- **Backup:** stop the agent, copy the profile directory **and** keep the same OS
  keyring; the copy is unreadable without the key. Moving a profile to another
  machine or account does not move the key, and the key entry is tied to the
  profile's path.
- **Logout** removes the sign-in only. Pending evidence and the key remain.
- **Upgrade:** `agent stop`, replace the package at the same path, `agent start`.
  Records from earlier versions are encrypted at the next start.
- **Uninstall:** `agent stop`, `agent uninstall`, delete the package. The profile
  and keyring entry stay. Delete them only after `keyring status` shows nothing
  pending; doing so earlier destroys unsent records.
- **Locked keyring:** unlock it (normally by logging in), then `keyring recover`.
- **Lost key** (keyring reset or deleted): encrypted records cannot be
  recovered, and no new key is created while they exist. To start over, stop the
  agent and move `telemetry/`, `screenshots/`, `auth.enc` and `keys/` into a
  backup folder; then start and sign in again.

## 6. Startup integration

| OS | Installed by `keyring agent install` | Restart on crash |
|---|---|---|
| Linux | `~/.config/systemd/user/keyring-agent.service` plus an XDG autostart entry that passes the display to it | yes (systemd) |
| macOS | `~/Library/LaunchAgents/com.keyring.agent.plist` (GUI session only) | yes (launchd) |
| Windows | `keyring-agent.cmd` in the user's Startup folder | no |

Everything is per user and needs no administrator rights. Install from the
package's permanent location. If the Linux desktop ignores XDG autostart, use
the command `agent install` prints. Supervision restarts the process; it never
resumes an unacknowledged session.

## 7. Supabase setup

State: every migration through `20261222` is **applied** to the hosted project (list and dates: `docs/DATABASE.md`); private `evidence` bucket;
synthetic test data kept (`supabase/FIXTURES.md`). Sign-in is **email and
password only**; there is no browser or OAuth sign-in. Do not run
`supabase db push`: repository filenames do not yet match the recorded
migration versions (`docs/history/status.md`).

### Create an employee (human actions)
1. Dashboard → Authentication → Users → **Add user** → *Create new user*: enter
   an email and a password and tick **Auto Confirm User**.
2. Authentication → Sign In / Providers: switch off every provider except
   Email (GitHub in particular; also delete the GitHub OAuth app and clear its
   secret in Supabase). **Sign-up is deliberately left as it is**: people register in the
   web portal (`#/signup`). This tool only signs in and clocks in; it has no registration. Until that
   page exists, an account someone self-registers has no workspace and so sees
   no data, but it is clutter; turn "Allow new users to sign up" off if you do
   not want any, and create employees in the dashboard (step 1).
3. Give that user a workspace (SQL Editor; change the email, run once):
   ```sql
   with t as (insert into tenants(name) values ('Dev') returning id),
   w as (insert into workspaces(tenant_id, code, name)
         select id, 'DEV-WS', 'Dev' from t returning id, tenant_id),
   e as (insert into employees(tenant_id, auth_user_id, email)
         select w.tenant_id, u.id, u.email from w, auth.users u
         where u.email = 'you@example.com' returning id)
   insert into workspace_members(workspace_id, employee_id)
   select w.id, e.id from w, e;
   ```
   For another user in the existing workspace (not yet tested):
   ```sql
   with w as (select id, tenant_id from workspaces where code = 'DEV-WS'),
   e as (insert into employees(tenant_id, auth_user_id, email)
         select w.tenant_id, u.id, u.email from w, auth.users u
         where u.email = 'second@example.com' returning id)
   insert into workspace_members(workspace_id, employee_id)
   select w.id, e.id from w, e;
   ```
4. On the machine: `~/.keyring-agent/keyring.properties` from
   `config/keyring.sample.properties` with the project URL and the
   **publishable** key (`make config SUPABASE_URL=... SUPABASE_KEY=...`).

An account that was created earlier through GitHub or Google has no password,
and once that provider is off it cannot sign in again.
Either create a new user as above, or open that user in the dashboard and use
*Send password recovery*. A sign-in already stored on a machine keeps working.

### Verify with the real application
5. `keyring start`, then `keyring login you@example.com` and type the password
   (hidden). The window offers the same email and password form.
6. `keyring status` shows the workspace. Clock in, wait for a screenshot of a
   non-sensitive screen, clock out, confirm `upload: confirmed by server`, and
   `keyring fetch-shot <id>`.
7. Refresh: with `auth.persist-tokens=true`, leave the agent signed in for more
   than the token lifetime (default 1 hour), record another session and confirm
   it uploads without signing in again.

For a new project, apply the migrations in numeric order first. Never apply
`0001`–`0003` without the rest. Local database tests:
`sh supabase/tests/run_local.sh`.

## 8. Troubleshooting

| Symptom | Next action |
|---|---|
| `the KeyRing agent is not running` | `keyring start`; see `agent.log` in the profile |
| `a collector is already running` | stop `keyring collect` before starting the agent |
| `keyring ... locked` / `did not answer` | unlock it, then `keyring recover` |
| `... secret-tool ... not available` | install `libsecret-tools` |
| `sync: AUTH_REQUIRED` | `keyring login` |
| `sync: BLOCKED` | check membership and server policies |
| `partial` that never completes | are all migrations applied? (analysis needs `20261202145926`, applied to the project on 2026-12-02) |
| `log monitoring: ... PERMISSION_DENIED` | the account cannot read that journal; join `adm` (your decision) or use `logs.sources=user` |
| `log monitoring: ... UNAVAILABLE` | `journalctl` missing or this OS is not supported yet |
| `collection paused until acknowledged` | `keyring recover`, or clock out |
| `session.json unreadable` | `keyring recover` moves it to `quarantine/` |
| screenshots `unsupported` | use an Xorg session with a display |
| `capture is a single colour` | unlock the screen; check screen-recording permission |
| `disk almost full` / `limit reached` | free space, or let uploads finish |
| `profile path is too long` | choose a shorter `KEYRING_HOME` |

## Web portal (Phase 3)
`web/` is a static ES-module app (no build step). Needs Node 22+. **Plain `npm run dev` serves the frontend and the browser talks directly to our hosted Supabase project.** No local database, Docker, shell wrapper or environment variable is needed.

```sh
npm ci
npm run dev        # Frontend: http://127.0.0.1:8787/   Backend: https://peicgddznzeumuftieok.supabase.co   (Ctrl+C stops it)
```

**The public Supabase config (no setup needed).** The single checked-in source of truth is **`web/supabase.public.js`**:
- `SUPABASE_URL`: pinned to `https://peicgddznzeumuftieok.supabase.co` (any other value is refused).
- **`SUPABASE_PUBLISHABLE_KEY`**: the project's *publishable* key (`sb_publishable_...`; Supabase dashboard, Project Settings, API Keys). **It holds the project's real publishable key.** If it is ever missing or replaced by a placeholder, `npm run dev` stops with a setup error naming this file and field. The key is public by design, but the server refuses a secret key (`sb_secret_...`), a service-role or legacy JWT key, a database password or a connection string, a wrong URL, and a missing or placeholder value. Nothing reads the key from the environment, and nothing fetches it for you.

**This is the real project.** Sign-up creates real accounts. Whether it also sends a confirmation email depends on the project's Auth setting *Confirm email*, a hosted setting this repository does not change. If the project does not require confirmation, sign-up signs the person straight in with no email step. If it does, the app shows a "check your email" page; after the link is opened you sign in with your password (the link may land on the project's Site URL, which can show "site can't be reached": the address is still confirmed). Other points: the screenshot viewer is disabled; there is no local inbox. The page uses the key in the `apikey` header only; once someone signs in, requests also carry that user's access token as the bearer (the publishable key is never a user bearer token). A confirmation email returns to the page with the session in the address (`#access_token=...`): the app takes it, checks it with the provider and removes it from the address bar (the project's Auth *Site URL* / redirect list must include the origin you use for the redirect to land here; otherwise confirm, then sign in with the password). **Staying signed in:** the session (tokens, expiry, user; never the password) is kept in the tab's `sessionStorage`, so a reload keeps you signed in and closing the tab ends it; another tab starts signed out. It is renewed with the Auth refresh token shortly before the access token expires; sign-out clears it and revokes only that session at the provider (`/auth/v1/logout?scope=local`). A 401 that cannot be renewed ends the session with a message.

**What to look for in DevTools -> Network** (filter by `supabase`): every Auth call (`POST .../auth/v1/token?grant_type=password`, `.../auth/v1/signup`) and every screen's data call (`POST .../rest/v1/rpc/<function>`, e.g. `hub_my_workspaces`) goes **straight from the browser to `peicgddznzeumuftieok.supabase.co`**. The request headers show `apikey` (the public publishable key) and, after sign-in, `Authorization: Bearer <the user's access token>`. These requests **do not appear in the Node terminal**, which logs only the static files it serves (method, path, status, time; never keys or tokens). Do not commit HAR files or captures.

CSP: the HTML `<meta>` and the HTTP header carry the same policy; `connect-src` is `'self'` plus exactly `https://peicgddznzeumuftieok.supabase.co`; no other directive is loosened.

**Local database demo (explicit opt-in, synthetic data, no hosted contact): `npm run dev:local`.** One-time: `npm run db:start && npm run db:setup && npm run db:seed` (local PostgreSQL on 127.0.0.1:54329), then `npm run dev:local`; after a reboot only `npm run db:start`. `npm run db:stop` stops the database (data kept); `npm run db:reset` deletes `.local/`. Needs PostgreSQL server binaries (set `PGBIN` if not under `/usr/lib/postgresql/<version>/bin`); `PORT` / `LOCAL_DB_PORT` change ports. Its Auth endpoints are a **local stand-in for Supabase Auth, not GoTrue**, with a local mail outbox at `/dev/mail`; the data path is a transparent pass-through that holds no authorization logic. Synthetic accounts (`maya`, `eli`, `ana`, `sam`, `olive`, `nina`, `newt` @example.test) have random passwords in `.local/passwords.json` (mode 0600). `npm run build:hosted-test` renders the hosted configuration into `.local/hosted-test`. Details, click-through and tests: `web/README.md`; contracts: `supabase/`. The older shell demo (`web/dev/up.sh`, `down.sh`, `run_checks.sh`) is optional and legacy: it starts a throwaway database and the local-database server for the test suites.

**Workspace roles** (per workspace; enforced by the database, not the page): [details and the separately approved backfill: `supabase/WORKSPACE_ADMIN.md`]

| | Owner (one) | Admin | Collaborator |
|---|---|---|---|
| Workspace name, timezone, class code | yes | yes | read only |
| Invite Collaborators / remove Collaborators | yes | yes | no |
| Invite, appoint, demote or remove Admins | yes | no | no |
| Change roles, transfer ownership (typed confirmation) | yes | no | no |
| Remove or alter the Owner | no (transfer first) | no | no |
| Tasks, reviews, announcements | yes | yes | own tasks only; submit revisions |
| Read a member's task history | yes | yes | own only |
| Team overview tab (every member, role, task counts) | yes | yes | no (tab hidden, address refused) |
| Monitoring records of others (sessions, timesheets, telemetry, screenshots, ratings) | **only if the Owner granted it** (explicit, separate) | **only if the Owner granted it** | never |
| Leave the workspace | no (transfer first) | yes | yes |

**Sign-up:** `Create an account` on the sign-in page; confirm the address with the emailed link (locally nothing is sent: open `http://127.0.0.1:8787/dev/mail`). A new account has no workspace: create one (you become its Owner) or open an invitation link while signed in with the invited address. Invitations are single-use, expire after 7 days, can be revoked or resent, and work only for the confirmed address they were sent to. **Nothing is emailed:** after *Create invitation* the page shows "Invitation created. Copy and send this link." once; copy it and send it yourself (*Resend* makes a new link and ends the old one). A person who opens an invitation while signed out can sign in or create an account and is returned to the invitation.

## 9. Not included

- **Agent:** sign-up and account management live in the web portal (`#/signup`); the agent only signs in (`keyring login`) and clocks in/out. No signed installer, MSI, notarised macOS build or auto-update. Before production: Windows Authenticode signing, Apple Developer ID signing and notarization (also needed for stable macOS privacy permissions), Linux package signing.
- **Portal:** not deployed (hosting target is an owner decision); no Git/project integrations, analytics, organisations/seats/billing (planned only, `pending.md` section G), attachments, comments, task editing/deletion (`pending.md` section A).
- **Policy:** data retention, disclosure and consent text are undecided; they block real-employee rollout (`docs/history/handover.md`).

## Roadmap

`pending.md` is the current to-do list in build order. `docs/history/plan.md` is the original phase plan (Phases 1, 2, 2B and 3 are implemented locally and, for the database, applied to the hosted project); `docs/history/status.md` is the dated verification log.

## Times
Every time in the web portal is shown in **IST (Asia/Kolkata, UTC+05:30)** and labelled; stored and API times are UTC. The workspace timezone only decides which day or week a timesheet total belongs to (both zones are named on the page when they differ).
