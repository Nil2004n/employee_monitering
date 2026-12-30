# KeyRing architecture

Read this second, after the root `README.md` and `docs/README.md` (the documentation index). It explains **what the pieces are, how they fit, and which rules you must not break.**
For the exact calls see `docs/api/api_doc.md`; for running and testing see `docs/DEVELOPMENT.md`; for the schema see `docs/supabase/DATABASE.md`.

## 1. What KeyRing is

An employee work-monitoring and task-management product with three parts that share one Supabase backend:

| Part | Where | What it is | Who uses it |
|---|---|---|---|
| **Desktop agent** | `src/` (Java 21, Maven) | A background process plus a CLI (`keyring`) and a small JavaFX window (`keyring-ui`). Records work sessions (clock in / break / clock out), optional evidence (CPU/RAM, screenshots, app and site usage, idle time, system-log findings) and uploads it. Shows the person's assigned tasks and times them | Employees |
| **Browser extension** | `extension/` (Chromium + Firefox) | Reports the *registrable domain* of the active tab to the agent through native messaging. Optional, off by default | Employees |
| **Web portal** | `web/` (static ES modules, no build step) | Sign-up, workspaces, people, tasks and reviews, dashboard, activity monitoring, notifications, messages, portfolio | Everyone; Owners and Admins see the monitoring views |
| **Backend** | `supabase/` (PostgreSQL migrations and SQL tests) | Tables, row-level security (RLS) and ~130 SQL functions. **This is the only place access rules live** | - |

There is **no application server of our own.** The browser and the agent talk straight to Supabase (Auth, PostgREST, Storage). That is a deliberate design: the rules cannot be bypassed by a buggy or modified client, because the client has no privileges beyond what the database grants.

```
 Employee machine                                   Supabase project (peicgddznzeumuftieok)
 ┌─────────────────────────────┐                    ┌───────────────────────────────────────────┐
 │ keyring-ui  keyring (CLI)   │                    │ Auth (GoTrue)   email + password           │
 │      \        /  Unix socket│                    │ PostgREST       /rest/v1/rpc/<function>    │
 │   agent daemon (AgentDaemon)│ -- HTTPS upserts ->│                 /rest/v1/<ingest tables>   │
 │   session file, outbox,     │ <-- RPC reads ---- │ Storage         private bucket "evidence"  │
 │   collectors, analysis      │                    │ PostgreSQL      RLS + SECURITY DEFINER fns │
 │        ^ native messaging   │                    └───────────────▲───────────────────────────┘
 │  browser extension (domain) │                                    │ HTTPS (browser, CSP-pinned origin)
 └─────────────────────────────┘                    Browser: web portal (static files, any static host)
```

## 2. Vocabulary (the code uses some older words)

| Term | Meaning |
|---|---|
| **Tenant** (`tenants`) | An organisation. Every table carries `tenant_id`. An account belongs to one tenant today |
| **Workspace** | A team/class/project inside a tenant. Has a **clock-in code** (agent) and a **class code** (join) |
| **Employee** (`employees`) | A person's record inside one tenant, linked to a Supabase login (`auth_user_id`) |
| **Membership** (`workspace_members`) | An employee's role in one workspace |
| **Roles** | Stored `owner` / `manager` / `employee`; shown as **Owner / Admin / Collaborator** (a leftover from "manager/employee" and a "classroom" prototype with teacher/student) |
| **Session** (`work_sessions`) | One clock-in to clock-out period on one device |
| **Evidence** | Everything attached to a session: telemetry, screenshots, observations, analysis windows/findings, activity windows, ratings, one-minute batches |
| **Class code** vs **clock-in code** | Class code joins a workspace (`hub_join`). Clock-in code (`workspaces.code`) tells the agent which workspace to record in; it grants nothing |
| **Task number** | `TSK-0024`: the per-workspace number of a task (integer in `tasks.task_number`, never reused) |
| **Draft** | an Owner/Admin's unsent task, in its own table (`task_drafts`): not a task, so it has no number and sends nothing |
| **Contract** | A `docs/supabase/contracts/*_CONTRACT.md` file: the rules of one feature and how they are tested |
| **Hosted project** | The real Supabase project. Applying a migration there needs the owner's explicit approval |
| **Demo / local gateway** | A throwaway local PostgreSQL + a Python gateway (`web/dev/`) that imitates the parts of Supabase the portal uses, with synthetic data |

## 3. Security model (the rules everything else follows)

1. **The database is the authority.** Every table has RLS on. Sensitive tables have **no client privilege at all** (RLS on, no policy, no grant); they are reached only through `SECURITY DEFINER` functions with an empty `search_path` and an explicit caller check as the first lines. UI checks (hiding a button) are display, never security.
2. **Missing and forbidden look the same** (`42501`), so ids cannot be probed.
3. **Tenant isolation:** a membership counts only when employee tenant = workspace tenant. Cross-tenant rows grant nothing.
4. **Monitoring is not administration.** Reading someone else's sessions, screenshots, telemetry, activity or rating requires `mon_can_read`: the person themself, or an Owner/Admin **who was granted monitoring access** (`ws_set_monitoring`, Owner only). Collaborators never read others.
5. **Employee-reported data is not tamper-proof.** An employee can edit (not delete) their own evidence rows with their own token, because idempotent upload depends on UPDATE. Every screen labels such data as device-reported. If you add integrity guarantees (immutable accepted records, audit log) record the decision in `docs/history/handover.md`.
6. **Privacy by omission.** Never collected: keystrokes, clipboard, passwords, packet contents, repository contents, window titles, process arguments. Notifications never carry feedback text, instructions, tokens or emails. Missing evidence is shown as "no records", never as zero or "no problems". Collectors are off until the person consents to each (text shown, type `yes`).
7. **Web hardening:** strict Content-Security-Policy (`script-src 'self'`, no inline scripts or styles, `connect-src` = self + the one pinned project origin, `frame-ancestors 'none'` in the header). All user text is inserted as text nodes, **never `innerHTML`**. No secret or service-role key anywhere; the build refuses one.
8. **Invitation tokens** are random, only their SHA-256 is stored, they are returned once and expire after 7 days. **Class codes** are random 12-hex strings that can be switched off or rotated at any time.
9. **Nothing is destructive without typed confirmation** (delete workspace, transfer ownership), and workspace deletion is a 30-day soft delete.

## 4. The web portal (`web/`)

Static files, hash routed, no framework, no build step, no dependencies in the browser. Node 22+ is needed only for the dev server and tests.

**Request path:** page code -> `api.js` (`rpc()` helper, token refresh, error mapping) -> Supabase. `config.js` (generated per build mode) holds the API URL and publishable key; `supabase.public.js` is the single checked-in source of the hosted URL/key.

**Routing** (`app.js` `route()`): `#/` dashboard; `#/tasks`; `#/activity` and `#/activity/m/<email>`; `#/members`; `#/workspaces`; `#/w/<workspace>/{announcements|people|team|live|time|tasks|profile|settings[/members]}`, `#/w/<ws>/t/<task>`, `#/w/<ws>/e/<employee>`, `#/w/<ws>/s/<session>`, `#/w/<ws>/p/<employee>`; `#/notifications`; `#/messages[/<id>]`; `#/search/<text>`; `#/account`; `#/new`; `#/invite/<token>`; `#/signup`; `#/confirm/<token>`; `#/p` (public portfolio, no sign-in); `#/invitations`, `#/download`, `#/help` are "Coming soon" pages.

| File | Role |
|---|---|
| `index.html` | shell; holds a CSP **placeholder** (the renderers write the real policy) |
| `app.js` | router, sign-in/out views, workspace page shell, home |
| `api.js` | **all** backend calls, grouped by area (`hub`, `wsapi`, `tasks`, `mon`, `taskAll`, `dash`, `notifications`, `messages`, `search`, `account`, `portfolio`, `pub`); session and refresh handling; `fetchEvidenceImage` |
| `ui.js` | `h()` DOM builder (text only), error text (`explain`, `problem`), role labels, IST formatting, nav state |
| `shell.js` | signed-in frame: sidebar, icons, nav, "Coming soon" pages |
| `kit.js` | shared widgets: avatars, tooltips, drawers, modals, menus, date-range pill, pager, toggle, select/date fields, toast |
| `dashpage.js`, `taskspage.js`, `activitypage.js` | the three mockup screens (Dashboard, Tasks, Activity Monitoring team page + member page) |
| `taskdata.js`, `filters.js`, `tasktable.js`, `taskforms.js` | cross-workspace task loading and filter model (incl. task numbers and Created by), the Filter drawer, the task table (inline status and priority, row menu), Create task (starting status, due date, drafts) / Edit task (fields, assignees, comments, delete) / Create workspace / Invite dialogs, the delete confirmation and the shared `commentsPanel` |
| `dashboard.js` | the Members page (`#/members`) |
| `admin.js` | sign-up, confirmation, create workspace, invitations, Settings |
| `team.js`, `live.js`, `time.js`, `tasks.js`, `telemetry.js`, `evidence.js`, `minutes.js`, `charts.js`, `profile.js` | per-workspace pages: team overview, live board, sessions and timesheets, tasks (list + board + detail + review), charts and probes, screenshots/findings/activity/rating, one-minute batches, SVG chart, work profile + portfolio |
| `notifications.js`, `messages.js`, `search.js`, `account.js` | the same-named features |
| `style.css` | all styling (Inter font served from `inter-latin.woff2`, licence `INTER-LICENSE.txt`). **No inline styles are allowed**; dynamic sizes/colours are set with `el.style.x = ...` (CSSOM), which the CSP permits |
| `dev/` | local demo, renderers, dev servers, hosted-mode rehearsal (see `docs/DEVELOPMENT.md`) |
| `test/` | CDP/Chromium end-to-end scripts, HTTP tests, CSP tests |

**Two renderers must stay in step:** `dev/render.py` and `dev/render.mjs` both write the CSP and list the served files (`FILES`). `test/render_parity_test.mjs` fails if they diverge. When you add a web file, add it to **both** `FILES` lists and to the file lists in `dev/serve_static.py`, `dev/gateway.py`, `dev/server.mjs`, `dev/local-server.mjs`.

**Roles in the UI:** pages call `ws_my_permissions` / `can_*` flags only to decide what to draw; the database re-checks every action.

**Times:** all portal times are shown in IST (`VIEW_TZ` in `ui.js`) and labelled; stored times are UTC; the workspace time zone only decides which day a timesheet total belongs to.

## 5. The desktop agent (`src/main/java/com/keyring/`)

One **agent process per profile** (`KEYRING_HOME`, default `~/.keyring-agent`) owns the only collector and the session file. The CLI and the window are *clients* that talk to it over a Unix domain socket restricted to the same OS user. There is no network listener (apart from a short-lived `127.0.0.1` callback during sign-in). Closing the window changes nothing.

| Package | Responsibility |
|---|---|
| `cli` | `Main`: the `keyring` command and its exit codes (0 ok, 2 usage, 3 state conflict or agent not running, 4 configuration/sign-in, 1 storage/upload) |
| `daemon` | `AgentDaemon` (the process), `AgentSocket`/`AgentClient`/`Wire` (socket protocol), `AgentLauncher`, `StatusReport`, `TaskCommands` |
| `agent` | `AgentService` (clock-in/out/break/resume/recover rules), `Session`, `SessionStore` (the durable session file), `SessionEvent`, `TrackedTime`/`TrackedLedger` |
| `auth` | `SupabaseClient` (**the only HTTP client**: Auth, PostgREST, Storage), `AuthStore`, `SupabaseConfig`, `MembershipCache` (offline authorisation), `Json` |
| `sync` | `Uploader` (idempotent upserts, ordering, retries), `Outbox`, `SyncWorker`, `LiveSync`/`LiveEvidence` (optional uploads during a session), `Recovery`, `Retrieval` (fetch a screenshot), `UploadLock` |
| `collect` | CPU/RAM, processes, network, GPU, location, screenshots (`CollectorEngine`, `Sensor`s, `RobotScreenshots`, `probe/`), `EvidenceStore` |
| `analysis` | on-device log analysis (journal / Windows Event Log) producing windows and findings; raw log text is discarded |
| `activity` | idle time, foreground app, browser domain (`NativeHost` for the extension), activity windows, rating (`RatingEngine`, `RatingPolicy`) |
| `tasks` | `SupabaseTaskRemote`, `TaskBoard`, `TaskTime`: the window's "My tasks" and per-task start/stop |
| `platform` | OS capabilities, autostart, per-OS data folders, consent state |
| `secure` | key vault (`secret-tool` on Linux) and the encryption of local evidence at rest |
| `ui` | JavaFX `MainApp`, `TaskView`, agent lifecycle |
| `util` | durable file writes, process lock, tiny JSON reader/writer (no JSON library on purpose) |

Key behaviours (details in `docs/agent/README.md` section 4):
- **Collection** happens only for a bound session in `RUNNING` (not on break, not after clock-out, not before sign-in, not after offline authorisation expires).
- **Recovery:** after a crash, reboot, logout, or more than 2 minutes of silence, collection stays paused until `keyring recover`; the gap is never recorded, and acknowledging writes `RECOVERY_ACK`.
- **Sync:** closed sessions upload automatically; session row + events first, then evidence; local evidence is deleted only after the server confirms; retries 5 s -> 5 min with jitter; `AUTH_REQUIRED` waits for `keyring login`.
- **Offline authorisation:** cached membership permits clock-in for `auth.offline-max-days` (default 7). Revocation is only learned online.
- **Local protection:** profile folder is owner-only; evidence is encrypted with a key held by the OS key store; without a key store the agent records times but no evidence.
- **Tasks:** `TASK_START` / `TASK_STOP` are ordinary session events (reason = task id); one task at a time; break and clock-out stop a running task. There is no task-time table.
- **Platforms:** Linux/X11 is the only *supported* platform. Windows is experimental (CI-runner evidence only); macOS is unrun (`docs/agent/installation.md` section 7, `docs/platforms/cross_platform_implementation_status.md`).

## 6. The backend (`supabase/`)

See `docs/supabase/DATABASE.md` for tables, grants and the migration list. Principles: migrations are append-only SQL files; every feature has a SQL isolation test in `supabase/tests/` (positive cases, other-tenant, same-workspace peer, anonymous, plus "deliberate weakening" runs that prove the tests can fail); functions are `SECURITY DEFINER` with `set search_path = ''`; the contract file says what the feature promises and what it does not.

## 7. Other components

| Component | Where | Note |
|---|---|---|
| Browser extension | `extension/chromium`, `extension/firefox`, `extension/test/journey.mjs` | Manifest V3. Sends only the registrable domain (public-suffix list built by `build-psl.mjs`) to the agent via a native-messaging host registered by `keyring browser install`. Popup is text only and makes no network request |
| `setup.exe` | `installer/` (Go) | Windows launcher that runs the same `scripts/windows/keyring.ps1` steps as `make setup-win`. Unsigned. Built with `installer/build.sh` |
| Packaging | `scripts/dist.sh`, `scripts/Package.java`, `package-*.{sh,ps1}`, `mk/*.mk`, `Makefile` | `jpackage` with a bundled Java runtime; output in `dist/` (unsigned development builds) |
| CI | `.github/workflows/ci.yml`, `docs/history/ci-logs/` | Linux build+test, Windows jobs (informational), Go tests for `setup.exe`. No secrets, no hosted access |

## 8. Design rules worth knowing before you change anything

- **Do not add client-side authority.** If a page needs a new permission, add or change a function and its test, then call it.
- **Do not add table privileges for clients** to "make something easy". Add a definer function.
- **No `innerHTML`, no inline `style=`, no inline script, no `eval`.** The CSP tests will fail the build.
- **Never invent data.** Unavailable = `null`/"unavailable"; unfinished spans are flagged and not counted; days with no records are absent from timesheets.
- **Keep the three kinds of monitoring output apart** in any screen: technical observations, monitoring gaps/unavailable sources, and employee output (which logs do not establish; never derive a score from them).
- **Applying a migration to the hosted project is an owner decision.** Prepare, test locally, document, then ask.
- **Do not run `supabase db push`**: repository file names `0001`-`0004` differ from the hosted version stamps (see `docs/supabase/DATABASE.md`).
- Hosted version stamps are application times, not repository file prefixes.
