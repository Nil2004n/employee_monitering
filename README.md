# KeyRing employee agent — Phase 2

A Java employee application: a background agent that records work sessions and
evidence inside the employee's own desktop session, with a CLI and a JavaFX
window as its clients, and automatic upload to Supabase.

**Status:** Phase 2 and the log-monitoring milestone are closed (`status.md`); Phase 2B and Phase 3 are planned, not started. Verified on Linux/X11, including live uploads and tenant isolation
against the Supabase project. Sign-in with a real (non-test) account, Windows and macOS verification
are pending (see `status.md`).

## 1. Requirements

| | |
|---|---|
| Tested | Kali Linux x86_64, XFCE/X11, JDK 21 |
| Build | JDK 21+ with `jpackage`, Maven 3.9+ (network on first build) |
| Run (packaged) | nothing else; the Java runtime is bundled |
| Linux key store | `libsecret-tools` (`secret-tool`) and an unlocked Secret Service keyring |
| Linux desktop | Xorg session (Wayland screenshots are reported unsupported) |
| Windows / macOS | code and packaging present, **not run** |

On Debian-like systems: `sudo apt install libsecret-tools`. Without a usable
key store the agent still records session times, but stores no evidence and
cannot keep a sign-in; it says so in `keyring status`.

## 2. Build and test

```sh
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64   # any JDK 21+
mvn test                       # 186 tests
sh scripts/dist.sh             # Linux/macOS package with bundled runtime
java scripts\Package.java      # the same on Windows
```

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
keyring screenshots [on|off|status]  # screen images of one display (off until enabled; see supabase/SCREENSHOTS.md)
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
| Screenshots | 300 s | one selected display, JPEG | no Wayland; no video |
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

State on 2026-12-02: all six migrations **applied** (the sixth, `20261202145926`, adds the log-analysis tables); private `evidence` bucket;
synthetic test data kept (`supabase/FIXTURES.md`). Sign-in is **email and
password only**; there is no browser or OAuth sign-in. Do not run
`supabase db push`: repository filenames do not yet match the recorded
migration versions (`status.md`).

### Create an employee (human actions)
1. Dashboard → Authentication → Users → **Add user** → *Create new user*: enter
   an email and a password and tick **Auto Confirm User**.
2. Authentication → Sign In / Providers: switch off every provider except
   Email (GitHub in particular; also delete the GitHub OAuth app and clear its
   secret in Supabase). **Sign-up is deliberately left as it is**: registering
   employees is the job of the employee web page planned for the next phase.
   This tool only signs in and clocks in; it has no registration. Until that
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

## Web portal (Phase 3, local development)
`web/` is a static ES-module app (no build step). From a fresh checkout (Node 22+, PostgreSQL server binaries, Chromium only for the browser tests):
```sh
npm ci
npm run db:start && npm run db:setup && npm run db:seed    # ONE-TIME, explicit: local PostgreSQL on 127.0.0.1:54329, schema + migrations, synthetic data
npm run dev                                                # http://127.0.0.1:8787/ ; Ctrl+C stops it
```
After a reboot only `npm run db:start` is needed. `npm run dev` never starts, resets, migrates or seeds anything: with no database it exits with these commands; with an empty one it says to run `db:setup` / `db:seed`. `npm run db:stop` stops the database (data kept); `npm run db:reset` deletes `.local/` (the local data, passwords and images) so you can start over. Set `PGBIN` if your PostgreSQL binaries are not under `/usr/lib/postgresql/<version>/bin`, `PORT` / `LOCAL_DB_PORT` to change ports. The server refuses any non-loopback `DATABASE_URL`.
Synthetic accounts (`maya`, `eli`, `ana`, `sam`, `olive`, `nina`, `newt` @example.test) have random passwords in `.local/passwords.json` (mode 0600, gitignored).
**Inspecting the traffic:** open DevTools, **Network**, and filter by `auth` or `rest`. Sign-in is a real `POST /auth/v1/token`; every screen is a real `POST /rest/v1/rpc/<function>` (or a `/rest/v1/<table>` request); screenshots are `GET /storage/v1/object/authenticated/evidence/...`. Requests carry the user's bearer token and the local key (visible in the headers: this is for local debugging only; do not commit HAR files or captures). The terminal logs only method, path, status and elapsed time (no bodies, query strings, tokens, passwords, keys or cookies). The Auth endpoints are a **local stand-in for Supabase Auth (GoTrue) over the local database, not GoTrue itself**; the data path is a transparent pass-through that holds no authorization logic.
`npm run build:hosted-test` (needs `HUB_PUBLISHABLE_KEY`) renders the separate hosted-test configuration (pinned origin, publishable key only); `npm run dev` never uses it. Details, click-through and tests: `web/README.md`; contracts: `supabase/`. Hosted verification is drafted only (`supabase/PHASE3_HOSTED_VERIFICATION_DRAFTS.md`). The agent is unchanged; the web views never start, stop or recover a session.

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
| Monitoring records of others (sessions, timesheets, telemetry, screenshots, ratings) | **only if the Owner granted it** (explicit, separate) | **only if the Owner granted it** | never |
| Leave the workspace | no (transfer first) | yes | yes |

**Sign-up:** `Create an account` on the sign-in page; confirm the address with the emailed link (locally nothing is sent: open `http://127.0.0.1:8787/dev/mail`). A new account has no workspace: create one (you become its Owner) or open an invitation link while signed in with the invited address. Invitations are single-use, expire after 7 days, can be revoked or resent, and work only for the confirmed address they were sent to.

**Connecting the web app directly to the hosted Supabase project** (`npm run dev:hosted`, http://127.0.0.1:8788/): serves the same app statically in the hosted-test configuration. The **browser talks straight to the project** (`https://peicgddznzeumuftieok.supabase.co`); nothing is proxied and no local database is used. The **publishable key** is read from `HUB_PUBLISHABLE_KEY` or from `.local/hosted.key` (mode 600, git-ignored) and only ever placed in the generated `config.js`; a secret or service-role key is refused, and the key is never printed. The Content-Security-Policy pins `connect-src` to `'self'` plus that one origin. In DevTools, Network, filter by `supabase` to see the direct requests (`/auth/v1/...`, `/rest/v1/rpc/...`); the key appears in the `apikey` header (this is the public publishable key by design). **This is the real project:** sign-up creates real accounts and sends real confirmation emails; there is no local inbox and the screenshot viewer is disabled. A confirmation link returns to the page with the session in the address (`#access_token=...`); the app takes it, checks it with the provider and removes it from the address bar (the project's *Site URL* / redirect allow-list is a hosted Auth setting and must include this origin for the redirect to land here; otherwise confirm, then sign in with the password). To use it: first-Owner backfill for the existing workspaces (`supabase/WORKSPACE_ADMIN.md`), or sign up and create your own workspace.

The older shell demo (`web/dev/up.sh`, `down.sh`, `run_checks.sh`) is optional and legacy: it starts a throwaway database and the same Node server for the test suites.

## 9. Not included

Sign-up and account management (the employee web page, next phase): this tool
only signs in (`keyring login`) and clocks in and out.

Hosted deployment of the web portal, workspace administration, Git/project
integrations, analytics, billing, signing, notarization, installers and
auto-update (later phases). Before production: Windows Authenticode signing,
Apple Developer ID signing and notarization (also needed for stable macOS
privacy permissions), and Linux package signing.

## Roadmap

See `plan.md`: Phase 2B (remaining endpoint features, list pending owner input), then Phase 3 (work-management
portal), implemented locally and awaiting hosted verification; see `plan.md` and `status.md`.
