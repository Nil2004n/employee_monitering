# KeyRing web portal

> Orientation first: `docs/ARCHITECTURE.md` (section 4 is the file map and routes), `docs/DEVELOPMENT.md` (run, test, add a feature), `docs/api/api_doc.md` (every call this portal makes). This file holds the details and click-throughs.

A static web app: **sign in, workspace landing page, People, announcements, sessions and timesheets, charts and probes, screenshots, findings, activity and ratings, tasks with private reviews, a private profile and an opt-in portfolio**, with workspace-scoped roles.
Plain ES modules, no build step, no dependencies. **Nothing here is deployed.** The local demo uses synthetic data only; the hosted dev server (`npm run dev`) talks to the real project, so use real accounts deliberately. Besides the pages listed here the portal has the Dashboard, Tasks, Activity Monitoring, Notifications, Messages, Search and Account screens (sections below).

## Run it from this folder (hosted frontend)
This folder is self-contained for running the portal: nothing the commands below use reads a file outside `web/`, so it can be moved to its own repository. Needs Node 22+ and nothing else (no `npm install`, no dependencies).
```sh
cd web
npm run dev                   # http://127.0.0.1:8787/  (PORT=8795 npm run dev for another port)
npm run build:hosted-test     # renders the static files with the pinned CSP into .local/hosted-test
npm run test:unit             # the checks that need nothing outside this folder
```
`npm run dev` serves the static app only. The **browser** talks directly to the one pinned hosted project using the public settings in `supabase.public.js` (project URL and `sb_publishable_` key; never a secret or service-role key). The dev server has no database, proxy or gateway, so accounts are real and confirmation emails are really sent. The same command also works from the repository root (`npm run dev`).

**Deploying from a separate repository:** the files to publish are the ones listed in `FILES` in `dev/render.mjs` plus the generated `config.js`. `npm run build:hosted-test` writes them with `build.json` and `csp-header.txt`. The host must send the Content-Security-Policy **header** from that file (the meta tag cannot carry `frame-ancestors`). This README describes the checks, not a deployment: the hosting target is still an owner decision and nothing has been deployed.

**What still needs the main repository** (these stay there if `web/` is split out): the local-database demo (`npm run dev:local`, `db:*`, `dev/localdb.mjs`, `dev/local-server.mjs`, which apply `supabase/migrations`), `dev/run_checks.sh` (also runs the `extension/` tests and the SQL fixtures), `dev/hosted_rehearsal.sh`, and the tests under `test/` that read `supabase/` or `extension/`. The SQL migrations are applied only by a person, never by this portal.

| File | Purpose |
|---|---|
| `index.html`, `app.js`, `api.js`, `style.css` | the app. All user text is inserted as text (never markup). The sign-in (access token, refresh token, expiry and user) is kept in the tab's `sessionStorage` (`api.js`): a reload keeps you signed in, closing the tab ends the session, and another tab starts signed out. `sessionStorage` is readable by any script that runs on this page's origin, so it does not protect the tokens from such a script; what limits that risk is the Content-Security-Policy (`script-src 'self'`, text-only rendering), not the storage. Only the page to return to after signing in or signing up (an invitation link) is kept in memory only. `index.html` holds a CSP **placeholder**, never a hard-coded policy |
| `dev/render.py` | the single source of the Content-Security-Policy and of the two build configurations (`demo`, `hosted-test`); writes the same policy into the meta tag and the header file; generates `config.js` |
| `dev/serve_static.py` | serves a built directory on 127.0.0.1 with the CSP **HTTP header**; static only, no API, no network |
| `../supabase/migrations/20261204000000_workspace_hub.sql` | role on memberships, helper functions, `announcements`, the `hub_*` functions — **applied to hosted 2026-12-05** (role model superseded by `WORKSPACE_ADMIN.md`) |
| `docs/supabase/contracts/HUB_CONTRACT.md` | roles, access matrix, where each rule is enforced, deferred items, changes needing approval |
| `dev/` | local demo only: `up.sh`, `down.sh`, `gateway.py`, `seed.sql`, `run_checks.sh` |
| `test/` | `access_api_test.py` (HTTP, ordinary identities), `e2e.mjs` (real Chromium, demo), `csp_unit_test.py` and `csp_browser.mjs` (the served CSP, header and meta, in real Chromium with no live API call), `cdp.mjs` (shared DevTools helper) |

## The application frame and the dashboard (`shell.js`, `dashboard.js`)

Signed-in pages sit in one frame that follows the dashboard mockup (`ui/dashboard-original.jpg`): a sidebar (account menu, search, navigation, the person's workspaces with a menu each, "Create workspace") and the content area. The Dashboard screen itself follows `ui/Dashboard · Main (account-level).jpg` and `ui/Dashboard · Filter drawer (open).jpg`. The shared shell was polished on 2026-12-30 (dark 28px account tile, nav icon stroke/active states, `32px` search field, `18px` workspace tiles, consistent focus rings and thin scrollbars) in `web/style.css`; the remaining frontend-only visual backlog is `pending_ui.md`.
- `#/` Dashboard (`dashpage.js`): six figures, Working hours, Tasks, Workspace pulse; see "Mockup screens" below for the calls. `#/tasks` (`taskspage.js`), `#/activity` (`activitypage.js`), `#/members` (`dashboard.js`): the same data across all workspaces, from `dash_overview`, `task_list_all`, `people_all` and the `mon_*` functions. `#/workspaces`: the earlier landing page (cards, class code, deleted workspaces).
- `#/invitations`, `#/download`, `#/help`: "Coming soon" pages. The database has nothing behind them yet; nothing is faked. `docs/pending.md` lists the backend work for each.
- `#/notifications` (list, mark read, unread badge on the sidebar item, refreshed on every page change and every minute), `#/messages` and `#/messages/<id>` (two-person conversations inside one workspace; polled every 10 s while open), `#/search/<text>` (the sidebar box), `#/account` (the display name). Contracts: `docs/supabase/contracts/NOTIFICATIONS_CONTRACT.md`, `docs/supabase/contracts/MESSAGES_CONTRACT.md`, `docs/supabase/contracts/ACCOUNT_SEARCH_CONTRACT.md`. Browser checks: `e2e_notifications.mjs`, `e2e_messages.mjs`, `e2e_search.mjs`, `e2e_account.mjs`. The migrations behind them are applied to the hosted project (2026-12-23); a signed-in check against hosted data has not been made yet.
- A Collaborator sees task statuses as badges; only an Owner or Admin gets the status dropdown (the database enforces it). No inline styles are used anywhere (the CSP forbids them).
- Browser check: `node test/e2e_dashboard.mjs` (part of `dev/run_checks.sh`).

## Mockup screens (`ui/`): Dashboard, Tasks, Activity Monitoring

Built on the database functions that exist; what the database cannot do yet is shown disabled with the reason (`docs/pending.md`). Task management (edit, delete, numbers, comments, drafts, assignees, creator, job title) is wired since 2026-12-29.
- `kit.js` avatars, tooltips, drawers, dialogs, menus, the date-range pill, pager. `taskdata.js` loads `task_list_all` and the filter model. `filters.js` the Filter drawer. `tasktable.js` the table. `taskforms.js` Create task (with Create workspace and Invite member dialogs) and the Edit task drawer.
- `dashpage.js` `#/` six figures, Working hours (per-day bars from `mon_timesheet`; empty ranges show a dashed placeholder while the chart/table hooks stay in the DOM), Tasks, Workspace pulse. `taskspage.js` `#/tasks` (search runs in the database: titles and instructions). `activitypage.js` `#/activity` (team) and `#/activity/m/<email>` (Overview, Activity, Screenshots, Websites & Apps, System Usage).
- Owners and Admins can only be assigned tasks by others, never themselves (a database rule), so the member picker omits you. Monitoring pages show only what `mon_*` functions allow: a person you may not monitor does not appear.
- Typeface: the mockups use Inter, so the Latin variable font is served from the portal's own origin (`inter-latin.woff2`, licence in `INTER-LICENSE.txt`). This adds `font-src 'self'` to the Content-Security-Policy (both renderers and `test/csp_unit_test.py` were updated); no external font host is used.
- Fidelity pass against `ui/`: sizes, weights and spacing were measured from the 1440 px frames (sidebar 248 px, 14 px base, 20 px stat values, 60 px table rows, 600 px dialog, 560 px edit drawer, 400 px filter drawer). Shared-shell polish (account tile, nav icons, search, workspace rows, footer controls, focus/hover states, thin scrollbars), Dashboard polish (six stat cards, Working hours header/legend/empty state, Tasks card, Workspace pulse, greeting alignment), Filter-drawer polish (section rhythm, checkbox/radio rows, workspace/priority/people pickers, footer controls), Tasks-page polish (header, table density, ref/workspace hierarchy, pills, completed rows, tabs, pager, empty state), Create Task flow polish (dialog frame, fields, description toolbar, three-column row, member chips/panel, visible attachments disabled state, workspace dropdown, nested modals, toast) and the mockup colour schema (white/#fbfbf9 canvas, #e8e9e4 hairlines, #1a1a1a ink, #23c55e green, status/priority/workspace palettes, chart series, 36% dark scrim) landed 2026-12-30. Differences that remain are data the database does not hold (idle/flagged splits, task-linked pending invitations, attachments, categories, System Usage aggregates); see `docs/pending.md` for backend work and `pending_ui.md` for the frontend-only beautification backlog.
- Task management: `tasktable.js` shows `TSK-0001` and Created by, with inline Status and Priority; `taskforms.js` has Create task (starting status, due date, Save as draft, editing a draft), the Edit task drawer (name, description, status, priority, due date, assignees add/remove, invitations, comments, Delete), the delete confirmation and `commentsPanel` (also on the task page `tasks.js`); `taskspage.js` has the Draft tab; `filters.js` has Created by; `account.js` and `dashboard.js` show the job title. Calls: `task_update`, `task_delete`, `task_assignee_add/remove`, `task_comment_add/list`, `task_draft_*`, `profile_set_job_title`.
- Browser checks: `test/e2e_dashboard.mjs` (40), `test/e2e_crosslists.mjs` (28) and `test/e2e_taskmgmt.mjs` (29).

## Click-through: sessions and timesheets (Phase 3b slice 1; synthetic data)
```sh
npm run db:start && npm run db:setup && npm run db:seed   # once (see `docs/web/overview.md`)
npm run dev:local                                         # http://127.0.0.1:8787/ (local database; plain `npm run dev` is the hosted frontend)
cat .local/passwords.json                                 # random synthetic passwords (mode 0600)
# legacy test demo: web/dev/up.sh ... web/dev/down.sh (passwords in /tmp/hub-demo/passwords.json)
```
**As the manager** (`maya@example.test`, manager of Design Team, employee in Support Team): open **Design Team**, then **Sessions & timesheets**, then **eli@example.test**. Click the dated rows to read the seeded cases:
a normal 8 h day (24 Mar); a **break** (25 Mar: 7 h 20 min work, 45 min break; the note is hidden from you); a session **across midnight** (26/27 Mar: split 1 h 30 min and 1 h 15 min); the **DST change** (29 Mar: 4 h real time, clock times shown in CET then CEST);
an **unfinished** session (30 Mar: no clock-out, nothing invented, nothing counted); a **known interruption** with sparse monitoring coverage (31 Mar: 1 h excluded; 60 of 420 minutes sampled; still 7 h); an **interruption of unknown length** (1 Apr: flagged, not deducted). Try the date filter and the daily timesheet below the list (37 h 5 min).
Then edit the address bar to Ana's Support page (`#/w/<Support id>/e/<Ana id>`) or to a session id from another workspace: you are refused.
**As an employee** (`eli@example.test`): the same tab opens **your own** sessions directly; your break note (Lunch) is visible to you; a peer's page or session id is refused. `ana@example.test` belongs to both workspaces (Support days are America/New_York days).
Screenshots: `docs/screenshots/t1`-`t4`. Tests: `web/dev/run_checks.sh` (includes `test/monitoring_api_test.py` and `test/e2e_time.mjs`).

## Click-through: everything else (synthetic data; start the demo as above)
**Manager (`maya`)**: *Design Team* has tabs Home, Profile, Sessions & timesheets, Tasks. Open an employee in *Sessions & timesheets* for charts, probes (no process names or coordinates), weekly timesheet, screenshot timeline (private viewer), log findings, activity and ratings. *Tasks*: publish a task, review a submission (accept or request changes). *Work profile* shows reviewed work, never feedback text or portfolio entries.
**Employee (`eli`)**: *Tasks* (submit, resubmit with a new revision), *Profile* (your reviewed work and the **Portfolio** editor: draft, exact public preview, Publish, Unpublish; editing a published entry unpublishes it). Publishing is ON only in this local seed; it is OFF by default in the database.
**Anonymous**: open `http://127.0.0.1:8787/#/p` in a private window with no sign-in: the public portfolio shows only published entries and only the allowlisted fields.
**Refused on purpose**: a peer, another workspace's manager, another tenant, or anonymous opening profile/task/session links or calling the functions directly. Tests: `web/dev/run_checks.sh` runs all HTTP and browser suites (`test/*_api_test.py`, `test/e2e*.mjs` incl. `e2e_markup.mjs`). Hosted verification: drafts only in `docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md`.

## Click-through: sign-up and workspace administration
Start `npm run dev:local` (`docs/web/overview.md`). **New person:** sign-in page, *Create an account*, submit; the pending page links the local inbox (`/dev/mail`, nothing is sent); open the confirmation link; you are signed in with the empty state *Create a workspace or accept an invitation*. **Create a workspace** (name + identifier): you land in *Settings, Members* as its Owner. **Invite** an Admin and a Collaborator: the page shows each invitation link once; sign those people up the same way and open their own link while signed in (another account sees a refusal). **Admin**: can invite Collaborators only; no role buttons, no transfer. **Owner**: *Make Admin / Make Collaborator*, *Remove*, a *Monitoring access* toggle (separate from administration), and *Transfer ownership* (type the identifier). Then *Tasks*: publish, submit, request changes, resubmit, accept; *Profile* and the local portfolio as before. In DevTools, Network, filter `auth` and `rpc` to see every request. `node web/test/e2e_admin.mjs` runs this whole journey (set `HUB_URL` for a `npm run dev:local` server).

## Run the local demo
```sh
web/dev/up.sh            # throwaway local PostgreSQL + synthetic data + gateway on http://127.0.0.1:8787/
cat /tmp/hub-demo/passwords.json   # random synthetic passwords for maya (manager), eli, ana, sam, olive, nina
web/dev/down.sh          # stop and delete everything
web/dev/run_checks.sh [screenshot-dir]   # up, run all web checks, down
```
Needs PostgreSQL server tools (default `/usr/lib/postgresql/18/bin`), Python 3 with `psycopg`, Node 22+, and Chromium for the
browser test. The local SQL access suite is `supabase/tests/run_local.sh` (includes `hub_isolation.sql`).

## What the local gateway is, and is not
The hosted project would serve sign-in (GoTrue) and table/rpc access (PostgREST). Neither is installed here, so
`dev/gateway.py` offers the small subset the hub uses against a local PostgreSQL. It **contains no authorization logic**: each
request runs in a transaction as the role the token names, with `request.jwt.sub` set, as PostgREST does, so RLS, grants and
function checks decide. It does **not** prove PostgREST or GoTrue behaviour; that needs a run against the real stack after a
migration is separately approved. **Never deploy or point it at a real project.**

## Configurations and the Content-Security-Policy
`dev/render.py` is the only place a policy is written. Everything is identical between modes except `connect-src`:
| Mode | `connect-src` | `config.js` |
|---|---|---|
| `demo` (self-contained; what the gateway serves) | `'self'` | same-origin API, no key |
| `hosted-test` | `'self'` and the one reviewed project origin `https://peicgddznzeumuftieok.supabase.co` | that origin and a **publishable** key only |
```sh
python3 web/dev/render.py --mode hosted-test --out /tmp/hub-hosted --publishable-key "$KEY"   # refuses anything else (see below)
python3 web/dev/serve_static.py --dir /tmp/hub-hosted --port 8802                              # local file server with the CSP header
```
`render.py` refuses any origin other than the reviewed one, and any key that is not `sb_publishable_...` (or a legacy JWT whose role is exactly
`anon`); a secret or service-role key is rejected, and a refused build leaves nothing behind. The meta policy and the HTTP header are the same
string (the header adds `frame-ancestors 'none'`, which a meta tag cannot carry), so neither can intersect into something that blocks the intended request.
A static host must send the header from `build.json`/`csp-header.txt`; this tool is not a deployment.
Checked in real Chromium (`test/csp_browser.mjs`, 28 checks, no live call: name resolution is disabled except for loopback and every other
request is intercepted and answered locally): the configured origin is allowed; an unrelated origin, another project, a look-alike host, plain http,
another port and another loopback port are blocked; eval, inline script, foreign scripts and foreign images are still refused; the app's own sign-in
request goes to the configured origin with the publishable key only; the demo build blocks the project origin; and the previous self-only meta policy is shown to block the request.

## Hosted-mode harness (rehearsed locally; **no live run has been made**)
`test/hosted_e2e.mjs` is the step-D harness of `docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md`. It never runs by default: it needs `--hosted --project peicgddznzeumuftieok --creds FILE` (a local file of mode exactly 0600
holding the six synthetic identities; credentials are never accepted on the command line) and `HUB_PUBLISHABLE_KEY` in the environment (a publishable key only; `dev/render.py` refuses anything else). It signs in as the synthetic users, audits every request
(pinned origin, publishable key, ordinary user tokens, allow-listed paths, no provisioning, declared-denied probes must be denied or the run stops), and prints only redacted output; it takes no screenshots or traces.
`--mock-gateway http://127.0.0.1:PORT` answers the same requests from the local gateway (rehearsal); `HUB_HARNESS_NO_LIVE=1` makes live requests impossible. `dev/hosted_rehearsal.sh` runs the whole packet sequence locally
(fixtures, migration, role updates, the packaged agent's membership lookup at three checkpoints, the harness) against a throwaway database. `test/agent_lookup.mjs` does one agent lookup.

## Not done
Deployment, the hosting target (still an owner decision), and any live call. A service-role key must never appear in any configuration.
