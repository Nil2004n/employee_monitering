# docs/history/status.md — Phase 2 closed out 2026-11-30

> **Orientation (2026-12-29):** `docs/history/status.md` is an append-style **verification log** (newest first, with historical sections kept as written; later sections supersede earlier ones where they conflict). It is evidence, not a how-to. Start at `README.md` (documentation map), `docs/ARCHITECTURE.md`, `docs/DEVELOPMENT.md`, `docs/supabase/DATABASE.md` (current migration and hosted status) and `docs/api/api_doc.md`.

**PHASE 2: IMPLEMENTATION COMPLETE; LINUX AND LIVE UPLOAD PATH VERIFIED;
REAL-ACCOUNT SIGN-IN, SAME-WORKSPACE LIVE ISOLATION AND WINDOWS/macOS PENDING.**

Everything above the "Historical records" line is current. It supersedes every
older statement below that the project is empty, that migrations are unapplied,
or that no remote writes were made.

## Frontend beautification: shared shell, Dashboard, Filter drawers, Tasks page and Create Task flow (2026-12-30; CSS/visual-only, no backend changes)
Completed the frontend-only items in `pending_ui.md` §1 Shared shell, §2 Dashboard, §3 Filter drawers, §4 Tasks page and §5 Create Task flow. Shared shell (`web/style.css`): dark 28px rounded-square account tile, refined sidebar nav icon strokes/active states, 32px search field, 18px workspace tiles and row hover/active states, Create workspace/Help spacing, consistent focus-visible rings/hover states, thin styled scrollbars. Dashboard (`web/dashpage.js`, `web/style.css`): verified six stat cards at 92px height / 20px 21px padding / 20px values, refined Working hours header/legend/chart label typography, replaced the empty-chart floating note with a dashed placeholder inside the chart area (hidden chart/table hooks retained), refined Tasks card toolbar/table/avatar density, Workspace pulse cards, and bottom-aligned the greeting with the date-range pill. Filter drawers (`web/style.css`): 24px drawer body padding, 26px section rhythm and heading gaps, 16px checkbox/radio rows with hover tint and right-aligned counts, workspace tile/role-chip spacing, priority chip sizing/active state/counts, people picker heights/panel/search/person rows/footer, and 16px sticky footer with floating control sizing. Tasks page (`web/taskspage.js`, `web/style.css`): 36px Tasks/Create task header alignment, 84px four stat cards, 18px tab underline/count typography, toolbar controls, 60px table rows/header/sort icons/completion circles, title + TSK chip + workspace subline hierarchy, 26/22px priority/status pills, completed-row fading, pager sizing and dashed empty state. Create Task flow (`web/style.css`): 600px dialog frame/header/footer, 36px form fields, editor toolbar styling, aligned three-column row, chip field/member panel, visible attachments disabled note, workspace dropdown/rows, nested Create Workspace/Invite Member presentation and invitation toast. Colour schema extracted from the `ui/` mockups and applied across `web/style.css` + inline palette constants (`dashpage.js`, `activitypage.js`, `taskforms.js`, `shell.js`, `charts.js`, `telemetry.js`): white/#fbfbf9 canvas, #e8e9e4 hairlines, #1a1a1a ink, #23c55e primary green, status pill/priority flag/workspace swatch palettes, chart series, dark tooltips/buttons and 36% modal scrim. No API, SQL, data-logic, markup-hook (`data-testid`) or behaviour changes.
Evidence: local demo captured at 1440px; `node web/test/e2e_dashboard.mjs` 40/40 passed; `node web/test/e2e_crosslists.mjs` 28/28 passed; `node web/test/e2e_taskmgmt.mjs` 29/29 passed. Backlog and checkboxes: `pending_ui.md`; portal docs: `docs/web/README.md`.

## Task management: edit, delete, numbers, comments, drafts, assignees, creator, job title (2026-12-29; migration APPLIED to the hosted project; portal wired)
Migration `20261229000000_task_management.sql`, applied to the hosted project as `20261229163006_task_management` (the first attempt expired waiting for the interactive confirmation and changed nothing; the retry succeeded). Verified after applying: the definitions of all 23 touched functions and both check constraints hash identically on the hosted project and on the local build; anonymous has no execute right on any of them. The hosted project had 0 tasks, so the numbering backfill renumbered nothing.
Local evidence: `supabase/tests/task_management_isolation.sql` 193 checks and `task_management_upgrade.sh` 8 checks; twelve deliberate weakenings caught (a thirteenth, anonymous execute, is a second layer and has its own privilege check); the full SQL suite 1,672 PASS per database build; the full portal suite (`web/dev/run_checks.sh`) exit 0 including the new `e2e_taskmgmt.mjs` (29 checks). Fixed on the way: `run_local.sh` / `run_pg17.sh` now run every test in its own clone of the migrated database (the tests shared ids and workspace codes and had stopped passing together), `truncate_privilege.sql` no longer depends on a stale table list, `admin_api_test.py` expects the new `job_title` column. Contract: `docs/supabase/contracts/TASK_MANAGEMENT_CONTRACT.md`. Build order change: invitations (section B) are built last (`docs/pending.md`).
Not verified: the portal against hosted data (only the function definitions and grants were compared; no task was created on the hosted project).

## Dashboard summary, cross-workspace lists with search and paging, completion date (2026-12-27; migration APPLIED to the hosted project)
Built locally: `dash_overview` (exact counts, monthly figures and tracked days in one call), `task_list_all` (assigned or managed tasks across workspaces, search, status and workspace filters, sorting, paging) and `people_all` (members across workspaces, search, paging), and `tasks.completed_at`. The Dashboard, Tasks and Members pages use them (three calls instead of one set per workspace; counts no longer capped at 100). Migration `20261222000000_dashboard_overview.sql` was APPLIED to the hosted project on 2026-12-27 at the owner's request; the hosted API was then checked (`docs/supabase/records/HOSTED_API_CHECK_20261227.md`). Evidence: 87 SQL checks (twelve weakenings caught), 28 new and 21 existing real-Chromium checks. Contract: `docs/supabase/contracts/DASHBOARD_CONTRACT.md`.

## Notifications, direct messages, global search, display name (2026-12-24; migrations APPLIED to the hosted project 2026-12-23)
Built locally: in-app notifications with a sidebar unread badge and a list page; direct messages inside one workspace (two participants, no override for anyone, per-workspace only: the cross-workspace question is NOT decided); global search (sidebar box and `#/search`); a display name chosen on a new Account page. Four migrations (`20261218`..`20261221`) plus the two before them (`20261216`, `20261217`) were APPLIED to the hosted project on 2026-12-23 at the owner's request, in order, each reported success. Read-only checks afterwards: all six are listed; the hosted database held 0 tasks (the backfills were empty); every new function is executable by signed-in users only (none by anon; the internal helpers `msg_participant`, `notif_push` and `task_spans` by nobody); the new tables have RLS on and no client privilege. The security advisors show only the known intended findings (RLS with no policy = default deny; signed-in-executable SECURITY DEFINER functions that check the caller; the two public portfolio functions; leaked-password protection off). NOT done: a signed-in portal session against the hosted project, so the pages are not verified against real hosted data.
Evidence: 21 + 36 + 59 + 70 SQL checks on a throwaway PostgreSQL 18 with deliberate weakenings (all caught; one survivor is covered by a second layer); 14 + 15 + 16 + 15 real-Chromium checks. Contracts: `docs/supabase/contracts/ACCOUNT_SEARCH_CONTRACT.md`, `docs/supabase/contracts/NOTIFICATIONS_CONTRACT.md`, `docs/supabase/contracts/MESSAGES_CONTRACT.md`. No avatar picture (the pinned CSP blocks foreign images; an initials tile is used).
Also found and fixed: two SQL test fixtures (`workspace_admin_isolation.sql`, `portfolio_isolation.sql`) inserted tasks directly without the assignee row that `20261217` requires, so they failed since that migration; they now insert it. Not mine and NOT fixed: `live_evidence_isolation.sql` fails when run at this time of day (its fixtures are placed at 09:12 UTC of the current day and one check depends on the clock). Real-account use of the hosted project and email delivery remain undone.

## Task statuses and board, several assignees, activity history, workspace archive and delete (2026-12-19; migration APPLIED to the hosted project 2026-12-23)
Built locally: five task statuses with a portal board (drag or menu; Owner/Admin only) tied to the existing delivery workflow; up to ten assignees per task (any may submit; co-assignees see only their own time); a task activity history; Owner-only workspace archive (read-only) and soft delete (hidden, restorable 30 days). One new migration (`20261217...`, needs `20261216...` first), **both applied to the hosted project on 2026-12-23**. Not done: editing assignees after creation, erasing deleted data for good, blocking a new desktop clock-in in an archived workspace.
Evidence: 96 SQL checks + 14 upgrade checks (thirteen weakenings caught), the 189 earlier SQL checks unchanged; 452 Java tests; 31 new real-Chromium checks plus the whole portal suite. Details: `docs/supabase/contracts/TASKS_CONTRACT.md`.

## Task fields, search and sorting, workspace face, task time in the portal, tracked time in the window (2026-12-19; migration APPLIED to the hosted project 2026-12-23)
Built locally: task priority and estimated hours; task search and six sort orders; workspace description, icon, colour and target date; per-task time on the task page and "time by task" in the team and per-person timesheets; "Tracked: Today / This week" in the desktop window and priority/estimate in its task list. One new migration (`20261216000000_task_fields_workspace_profile.sql`): additive columns, three functions gain optional trailing parameters, `hub_my_workspaces` gains columns, two new functions. **Not applied to the hosted project**; the portal pages that use it will show errors against hosted data until it is.
Evidence: 78 new SQL checks (throwaway PostgreSQL 18) plus the 111 existing task checks still passing; 445 Java tests (11 new); 29 new real-Chromium checks plus the existing portal suite. Details: `docs/supabase/contracts/TASKS_CONTRACT.md`, `docs/supabase/contracts/WORKSPACE_ADMIN.md`. Not verified: hosted data, Windows.

## Assigned tasks in the Java window, with per-task time (2026-12-19)
The window's "My tasks" list shows the tasks assigned to the signed-in person; clicking one opens it in full (instructions, deadline, state, hand-ins, reviewer feedback, time) with Start / Stop. Start clocks the person in first when they are not (in the task's workspace); only one task can be on at a time; a break or the clock-out stops it. Time is two session events (`TASK_START`, `TASK_STOP`, reason = task id) that ride the existing upload; `task_time_summary(p_task)` reads them (open spans are not counted).
Evidence: 15 SQL checks on a throwaway PostgreSQL 18 (four weakenings caught; the 96 task checks still pass), 29 new Java tests (434 in all, 0 failures), and a real click-through of the agent and window under a virtual display against a local stand-in server (list, detail, Start clocking in, second task disabled while one is on, Stop, break and clock-out each stopping it, upload carrying the events). Hosted: the tasks, sessions and hub migrations were already on project `peicgddznzeumuftieok`; the `task_time` migration (one function, grants only) was applied on 2026-12-19 at the owner's request and checked read-only (exists, security definer, empty search_path, anonymous cannot run it, signed-in users can). Not verified: real tasks on the hosted project, Windows, per-task time in the portal. Details: `docs/supabase/contracts/TASKS_CONTRACT.md`.

## Cross-platform agent: CI evidence (refreshed 2026-12-12; Windows/macOS still UNSUPPORTED)
**Linux/X11 remains the only supported platform.** The agent has per-OS task files (`mk/linux.mk`, `mk/windows.mk`), a shared Windows setup (`scripts/windows/`), an experimental Windows core and collector set (all off by default, behind `make windows-collectors-on` and per-collector consent) including **Windows Event Log monitoring** (Application/System logs via `wevtutil.exe`, no message text, Security log never read), and a **browser extension 0.2.0 with a toolbar status popup**. Latest run `48048070059` (commit `507a6e9`): Linux job green (392 unit tests, package smoke, consent script 26/26) and both Windows jobs green on `windows-latest` (Server 2025) and `windows-2022` (Server 2022, the closest hosted stand-in for Windows 10, **not** Windows 10): 392 unit tests including real DPAPI/ACL/registry/PowerShell-probe/real-`wevtutil` tests, setup-script self-test 61/61 under PowerShell 7.6 and native Windows PowerShell 5.1, `make setup-win` through GNU make with bash and cmd.exe, safe replacement (including a held old-package folder), PATH idempotence, agent start/stop, collectors refused by default, browser-host registration. **This is runner evidence only**: not a Windows desktop, no MSI, no signing, no real collector capture, no extension loaded in a real Windows browser, macOS not run. First contact with a real Windows machine (stale-terminal PATH and collector-switch problems, a held-folder setup failure) is recorded with its status in `docs/platforms/cross_platform_implementation_status.md` section 11; one report (Chrome/Edge cannot read the extension manifest) is still open. The window's **Clock in starts the agent and Clock out stops it** (after a bounded upload wait; nothing is deleted); Linux click-through verified, not yet run on Windows. Detail, run IDs, what CI found and what is still needed: `docs/platforms/cross_platform_implementation_status.md` sections 10-15.

## Release candidate: IST, private screenshot viewing, one-minute batches (2026-12-05; local only, hosted verification pending)
**Release candidate tested locally; hosted verification pending. Not production-ready.** UPDATE: `20261214000000_live_evidence.sql` has since been APPLIED to the hosted project (owner-approved; schema verified read-only, 0 rows, no behavioural hosted test yet; see the release packet). Before that, nothing had been applied to the hosted project, no agent was restarted, no real collector setting was changed, no one was opted in.
* Commits: `b9b8988` (SQL + agent), `0cf57e3` (web), journeys/tests follow. Contract: `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`. Release packet: `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md` (checksums, order, pilot, stop conditions).
* Blockers/known gaps: hosted migration unapplied and unverified; Google Chrome journey unverified (not installed); Firefox verified only in a throwaway ESR profile with signature checks off (never a production requirement: users load a temporary add-on or a signed build); the journeys use a recording stub host, not the agent; server retention unbounded and no deletion UI; Windows/macOS unsupported; the Live board still shows only what was reported.
* Fixed: receipt time of telemetry (was the session row's creation time, so "received 09:12 ... after clock-out" while samples arrived 09:15); weak polling test; blank process CPU values (now "unavailable"); noisy repeated network counters (one aggregate line, per-interface behind a toggle); IST used consistently; finished sessions cannot be reopened by late updates.
## Rating, browser extension, footer, screenshots, logs on the Live board (2026-12-05, local only)
- `make setup` now also runs `make browser` (registers the native-messaging host for the dev extension id, no admin rights, and prints the one step Chromium requires you to do yourself: Load unpacked at `extension/chromium`) and `make rating-policy` (creates a STARTER `policy.json` in the profile and `activity.approved-apps` / `activity.approved-domains` if missing; existing files are never changed). A rating needs: the policy, app/domain names on the approved lists, `keyring apps on`, and a clock-out. `make screenshots-on` shows the disclosure and asks for the typed yes (it is never answered for you).
- The page footer is removed. The Live tab has a Logs column (finding and window counts of the latest uploaded session, link to the details); `mon_live_board` gained `analysed_windows` and `finding_count` (still local, not applied hosted). Logs are NOT sent live: they upload after clock-out like before.
- Not done: loading the extension into the browser (cannot be automated), hosted migration, agent rebuild/restart.

## Live work monitoring, slice 1 (2026-12-05, local only; nothing hosted, nothing deployed)
Manager panel "Live" tab (Owner and Admins with monitoring access) shows who is working, on a break or finished, with device time, receipt time and whether it arrived live. Each collaborator must opt in themselves (`keyring live on`; separate consent, applies from the next clock-in); only the four lifecycle events are sent while a session runs, never break reasons, screenshots, app/domain data or logs. Not live-verified: the migration `20261213000000_live_board.sql` is NOT applied to the hosted project, and the user's running agent is the old build (rebuild with `make setup`, then `keyring live on`). Local tests: Java 297 pass; SQL (PG18 and PG17) pass incl. 25 live-board checks; 11 browser checks; full `run_checks.sh` passes. Known limits: the browser check that polling stops on leaving the page is weak (20 s interval); removing the `mon_can_read` filter in the function is not caught by tests because the membership join already restricts the same rows (kept as defence in depth).

## Milestone closed: local system-log monitoring and on-device analysis (2026-12-02)
**IMPLEMENTATION COMPLETE — LINUX LOCAL/MOCK TESTS AND EXECUTED LIVE UPLOAD, ISOLATION,
AND REPLAY CHECKS PASSED; REMAINING VERIFICATION GAPS DOCUMENTED.**
This does not claim that the whole product, every platform, or every check is verified.

**What the milestone provides**
- Linux journal monitoring that is off until the employee enables it (`keyring monitor on`, or the
  window's dialog) after a disclosure.
- Processing only while a session is RUNNING. In the demonstrated scenarios nothing from before
  clock-in, from a break, or from a disabled period was ingested.
- Local, incremental filtering, aggregation and deterministic rule-based analysis; no model and no
  cloud inference.
- Pending results encrypted at rest, uploaded through the existing outbox **after clock-out**.
  Server availability is therefore delayed; this is not real-time server reporting. During a session
  the latest findings are visible on the device only.
- Explainable findings with evidence, input coverage and limitations. No raw log upload, no
  productivity score, no ranking of employees.

**Evidence, kept by scope (counts are not summed into one total)**
- *Local / mock:* 186/186 Maven tests; 99 local SQL isolation checks; a demonstration with synthetic
  journal entries, a packaged agent and a mock server (encrypted pending results, retry after
  reconnect, duplicate-safe replay); the monitoring dialog clicked through on a synthetic Xvfb desktop;
  permission-denied and unavailable-source reporting tested with an unreadable journal and a missing
  `journalctl`, **not** through a genuine non-`adm` account.
- *Live (project `peicgddznzeumuftieok`, migration `20261202145926`):* the real packaged agent uploaded
  2 windows and 3 findings; persisted counts matched (3 crashes, 6 errors) and reported coverage matched
  the agent's 25.5 s observation window; no tested canary, hostname, path, URL or raw text in any
  analysis row. Authorization checks with ordinary client tokens: 46 read checks; 98 UPDATE/DELETE
  attempts; 24 forged inserts and 14 prohibited rebind checks; replay (4 checks) recorded separately from
  authorization. After restoring the one intentional change, all 14 compared table hashes matched the
  pre-attack snapshot, with no unexpected objects and no forged rows. Privileges on the new tables, by
  `has_table_privilege`: `authenticated` holds INSERT, SELECT and UPDATE only; `anon` holds none of the
  checked privileges; neither role holds DELETE, TRUNCATE, REFERENCES, TRIGGER or MAINTAIN on them. Full
  scopes and classifications are in "Live verification of log analysis" below.

**Permitted owner edit.** Under the current contract an owner may re-attach a finding to another
compatible window of the same session. This happened live (a finding moved to the session-summary window).
It was an owner update, not cross-employee access; it was restored with a conditional update (finding id and
expected current `window_id`) and checked against the original table snapshot. The contract was not
weakened and no immutability rule or migration was added. Findings are device-reported, owner-editable and
not tamper-proof.

**Pending (not failed)**
- A genuine non-`adm` account.
- Live system-journal coverage.
- Real-application sign-in with the owner's real account (clock-in, upload, refresh).
- Windows and macOS runtime verification.
- Live forged inserts into the older tables.
- Storage cross-access: not exercised in this milestone. Earlier Storage results (Phase 2) are preserved
  below and were not rerun here.

**Least-privilege follow-up (separate; no change authorized by this closure).** On the 10 older application
tables, `anon` and `authenticated` hold MAINTAIN, and `anon` also holds REFERENCES and TRIGGER.

**Cleanup record.** Test processes were stopped; only the private test keyring session and the Xvfb display
created for the verification were terminated; the temporary plaintext credential files were deleted;
database fixtures remain (inventory in `docs/supabase/records/FIXTURES.md`); this analysis verification created no
Storage objects.

**Next:** resolve Phase 2B input and the open decisions, then Phase 3 (work-management portal, stages 3a-3d in
`docs/history/plan.md`). See `docs/history/handover.md` and `docs/supabase/contracts/ANALYSIS_CONTRACT.md`. Phase 3 has not been started.

## Planning update 2026-12-03 (documentation only; no code, tests, remote or fixture changes)
Phase 2 stays closed. The Phase 3 plan was rewritten (`docs/history/plan.md`) as a work-management portal: workspace hub
(3a), monitoring views (3b), tasks and review (3c), portfolio (3d). Nothing in it is implemented.

### Phase 2B: remaining endpoint features
Recorded 2026-12-03 in `docs/history/plan.md` ("Phase 2B-1: work-activity evidence"): F1 active application usage, F2 browser
domain usage, F3 idle time, F4 input activity levels, F5 transparent productivity rating, F6 screenshot
completion. The "no productivity score" decision is **reversed for this set only** (F5). Progress is recorded
below as increments land; nothing is verified on Windows, macOS or Wayland. Verification debt stays in
"Pending (not verified)" and is not a feature. The MAINTAIN/REFERENCES/TRIGGER grants on the 10 older tables
remain a separate least-privilege follow-up, **not authorized**.

### Phase 2B-1 first slice: application usage, idle time and input recency (2026-12-03; Linux/X11, local only)
Implemented in `activity/` and wired into the agent, CLI (`keyring activity on|off|status` and `keyring apps
on|off|status`, two separate consents), evidence store, uploader and a prepared (**NOT applied**) migration.
Contract: `docs/supabase/contracts/ACTIVITY_CONTRACT.md` (`activity/2`). The JavaFX window has no control for it yet (CLI only).
**Phase 2B-1 progress:** F2 browser domains, F6 screenshot reliability (X11) and F5 rating follow below. No rating, category
or score exists anywhere in the code. Decisions: 5-minute default idle threshold; input recency = share of observed
time below the threshold (no input counts, no native hook); gaps and failed sources are unknown, never idle;
application names default to `allowlist` (unlisted ids become `OTHER` before storage, upload and diagnostics); `named` is an explicit opt-in whose disclosure and consent are version-matched.
- **Local tests (this machine, Linux):** 235 Maven tests, 0 failures (186 existing + 49 new). Local PostgreSQL 18
  policy tests: 125 PASS, 11 EDIT, 3 LIMIT on both local builds. These are mocked or local, **not live**.
- **Naming and schema reconciliation (follow-up checkpoint):** the default is `allowlist`; the apps consent version
  encodes the mode and a checksum of the approved list, so switching to `named` or editing the list asks again
  (unit tests). Columns were renamed so below-threshold time is not mistaken for input: `below_threshold_ms`,
  `idle_ms`, `fully_observed_ms` (was `rateable_ms`), input recency = `below_threshold_share`; `activity/2` contract,
  migration, payload tests and SQL tests were changed together.
- **Idle provider verified (exact binary):** real `xprintidle` 0.3.0-1 (fetched with `apt-get download`, extracted
  without installing), a new process per sample, on the real Xorg session of this machine (display `:0.0`, XFCE):
  idle rose by ~2004 ms per 2 s sample, crossed a threshold set 9 s above the starting value, and fell to 6 ms after a
  synthetic 1-pixel pointer move that was restored. On **Xvfb** the real binary reads ~1970 ms every time (each new
  connection resets the timer), so Xvfb cannot test per-sample providers; earlier Xvfb idle demos used a persistent
  stand-in and are not evidence for `xprintidle`.
- **JavaFX controls verified on a synthetic desktop (Xvfb + `xfwm4`, real window; scripted idle command; xdotool
  clicks):** two separate buttons and dialogs (no combined toggle). Activity: Cancel left no consent file, OK
  created it; Applications: the allowlist disclosure named `editorapp`, OK enabled it mid-session, the toggle then
  disabled it. Stored windows showed no application data before the application consent (a new interval started at
  consent), the unapproved window class stored only as `OTHER`, the break gap unrecorded, and no title or unlisted
  name in storage. The idle values on that desktop were scripted, not a real device.
- **Synthetic X11 demonstration earlier (Xvfb + `xfwm4`, real windows):** real `xprop` foreground ids attributed per
  window; sources losing the display produced unknown, not idle; titles never appeared.
- **Overhead (short synthetic observation, not a benchmark):** about 4 ms of agent-thread CPU per 2 s sample
  (three short child processes), roughly 0.2 % of one core.
- **Not demonstrated:** GNOME IdleMonitor, any Wayland desktop, Windows, macOS, a live upload (migration not
  applied), the real `xprintidle` binary, a non-EWMH window manager.
- **Uploaded fields:** listed in the contract; no input content or window title exists in any of them.
- **Pending approvals:** applying the migration, any live check, any privilege change.
- **What blocks Phase 3:** nothing here blocks 3a (workspace hub). Viewing these metrics (3b) needs the applied
  migration, manager read policies and verified access checks first.

### Phase 2B-1 F2: browser domains (2026-12-03; Chromium 149 on Linux/X11, local only)
Implemented: a Manifest V3 Chromium extension (`extension/chromium/`, bundled Public Suffix List, ICANN section,
version 2026-12-02), a native-messaging host (`keyring native-host`), explicit registration for one extension id
(`keyring browser install|uninstall --extension-id ID`), a third consent (`keyring domains on|off|status` and a
third JavaFX button), a memory-only `DomainTracker` that re-validates (bare domains only, 15 s freshness), engine and
window fields (`activity/3`: `domains`, `browser_domain_unavailable_ms`), upload payload and an unapplied migration
update with local isolation tests. Domain naming defaults to `allowlist`.
- **Tests:** 250 Maven tests, 0 failures (previous 235 + 15: tracker, native host framing and four-field forwarding,
  registration manifest, five worker scenarios for focus, stale, break, consent and allowlist); 5 Node tests for the
  domain reduction; local PostgreSQL policy tests 128 PASS, 11 EDIT, 3 LIMIT. Mocked/local, **not live**.
- **End-to-end on a synthetic desktop (real Chromium 149 with the real unpacked extension, real native host started
  by Chromium, real agent; Xvfb + `xfwm4`; local test web server with canary paths, queries and titles):**
  `app.example.test/secret/path?token=...` was recorded as `example.test`; an unlisted site as `OTHER`; a non-browser
  foreground gave "not a browser"; a private window gave "unavailable"; killing the host made the domain
  "unavailable" after ~15 s (no guess); a break and `keyring domains off` stopped recording; the stored windows
  contained no canary, title, path, query, port or unlisted domain, and domain time plus unavailable time
  equalled the browser's app time.
- **Not done / not verified:** Firefox, Edge, Brave and other Chromium builds; Google Chrome (branded) loading an
  unpacked extension; Windows, macOS, Wayland; a store-published extension id; a live upload.

### Phase 2B-1 F6: screenshot reliability (2026-12-03; X11 only, local)
Implemented (details and limits in `docs/supabase/contracts/SCREENSHOTS.md`): a separate screenshots consent (`keyring screenshots
on|off|status`, a fourth JavaFX button; **screenshots are now off until enabled**); display pinning with a pause when
the selected display is gone or changed (never another display); explicit states (off, idle, ok, paused,
unsupported, denied, failed) shown in status and the window; frame validation (empty, non-JPEG, no dimensions,
checksum mismatch) and the existing blank-frame rejection; optional in-memory pixelation (`screenshot.blur-px`)
before encoding with no unredacted fallback. Retention actually enforced: local deletion after confirmed upload and a
local cap; **no server-side retention**.
- **Tests:** 257 Maven tests, 0 failures (250 + 7 new reliability tests; the existing fixtures that used non-JPEG
  bytes were updated because invalid frames are now rejected on purpose).
- **Real X11 checks (Xvfb + `xfwm4`, AWT Robot, real engine across restarts):** an empty desktop was rejected as a
  single-colour frame; a desktop with a window captured OK and the reported SHA-256 equalled `sha256sum` of the saved
  file; pixelation at 12 px made the text unreadable (viewed); selecting display 1 on a one-screen server paused with
  "no other display is captured instead" and stored nothing; the pinned display at 800x600 paused when the same
  index came back as 1024x768 and resumed when 800x600 returned.
- **Not verified:** a real multi-monitor layout (Java AWT could not start against an X server with two X screens here);
  real screen lock and unlock on a desktop session (blank frames were simulated by an empty desktop); Wayland, macOS,
  Windows; permission-denied on a real OS (simulated); a live upload.

### Phase 2B-1 F5: activity-based rating (2026-12-03; local, synthetic policies only)
Implemented (`docs/supabase/contracts/RATING_CONTRACT.md`): a versioned local policy (`policy.json`: workspace defaults, role
overrides, everything else uncategorized, domain rule beats browser-app rule), the formula `100 x productive /
(productive + neutral + unproductive)` over observed, categorized, below-threshold time, separate 80 % observation
and policy coverage minimums with "insufficient data" otherwise, a derived record stored encrypted at clock-out and
uploaded (`activity_ratings`, in the unapplied migration), `keyring rating`, a status line and a window label. No
manager editor, no way to publish workspace rules, no ranking, and it is kept apart from the log findings.
- **Tests:** 277 Maven tests, 0 failures (250 before F6, 257 after, +20 for F5); rating engine (formula, denominators, breaks, thresholds, precedence,
  roles, versions), policy validation, service (no policy means no rating), mock upload with a field-set check and a
  canary that no app or policy content is uploaded; local PostgreSQL policy tests now 145 PASS, 12 EDIT, 3 LIMIT.
- **Synthetic end-to-end run (Xvfb + `xfwm4`, real agent, two real windows, scripted idle command, synthetic policy):**
  45 s in a productive app and 20 s in a neutral one produced `activity-based rating: 69 / 100` with the durations,
  99.5 % observation coverage, 100 % policy coverage, formula, policy and role shown beside it.
- **Not verified:** any live upload; real manager-owned policies (Phase 3); a rating from a real person's desktop
  session (idle values on that desktop were scripted).

### Option B hardening of the unapplied activity migration (2026-12-03; local only)
Authorized locally from checkpoint `49325a4`; nothing applied, no remote write. One rating per session per formula
version; the 80 % threshold decided on exact integer milliseconds by the agent and repeated by the database (so rounded
coverages cannot move a result across the floor; clients cannot lower the floors); rating/status/coverage consistency;
JSON structure checks for `app_ms`, `domain_ms`, `browser_apps` (shape only: identifier-shaped text still passes);
enumerated source labels and versions; `policy_source` limited to `synthetic-local`, `policy_version` format-bound
(neither proves who issued a policy). Details: `docs/supabase/contracts/RATING_CONTRACT.md`, `docs/supabase/contracts/ACTIVITY_CONTRACT.md`,
`docs/supabase/records/LIVE_VERIFICATION_PACKET_PHASE2B.md` (revision 2) and `docs/supabase/records/MIGRATION_DIFF_option_b.diff`.
- **Local verification:** Maven 280 tests, 0 failures; Node 5 tests; local PostgreSQL **18.4** suite 202 PASS, 13 EDIT,
  5 LIMIT (the real agent payload is the compatibility baseline). PostgreSQL 17 is not installed here, so 17 was not run.
- **Synthetic hostname for the live test (verified locally):** a private UTS namespace (`unshare --user --map-root-user
  --uts`) makes the agent's upload send `synthetic-f` and not the real host name; the host is not renamed and no product
  code changed. The complete daemon under the namespace is not yet verified (planned dry run against a mock).
- **Still open:** approval to apply the revised migration, create F/G/H and run Phase A; the privacy, consent, retention
  and local-law review.

### Clock-in event inheritance fix (2026-12-03; local only; commit `b9a9ea3`)
The step-0 dry run of the packaged agent found that a second session on one profile started with the previous
session's events (old event ids re-sent under the new session id; the old running time counted in the new session's
rating). Fixed (a new session starts with only its own CLOCK_IN), with a regression test that fails on the old code;
Maven 281 tests, Node 5, local SQL 202 PASS / 13 EDIT / 5 LIMIT. The two-session dry run was repeated (hostname
`synthetic-f`; one rated and one insufficient case; ratings equal an independent recompute). Record, impact evidence
(local only; remote not checked) and housekeeping: `docs/supabase/records/CLOCKIN_EVENTS_FIX.md`. The Phase A packet is revision 3
and awaits fresh approval. This fix is kept out of any workspace or Phase 3 change set.

### Makefile: one-step setup (2026-12-05; local only)
`make setup` = `deps` (install only what is missing: JDK 21 with jpackage, Maven, secret-tool and gnome-keyring, xprop, xprintidle; apt, dnf or pacman) + `package` (stops a running agent first and restarts it) + `link` + `config` (URL and publishable key from `web/supabase.public.js`; placeholders and secrets never used; an existing settings file is never changed) + `keyring-check`. New: `deps-check` (read-only report), `deps`, `setup`; the Makefile now exports the Maven it found so `scripts/Package.java` uses the same one. Verified in a fresh clone with an isolated profile and command directory and `sudo` neutralised: full setup in about 20 s, settings file mode 600 with no placeholders, second run does nothing, a running agent is stopped and restarted from the new build. **Incident during that test:** my first attempt passed the isolation variables as one unquoted argument that this shell did not split, so a `make stop` reached your real agent and stopped it (08:18:30, `CLOCKED_OUT`, no session lost); it was restarted straight away from your installed command (new pid, same profile, settings files and command links unchanged, screenshots still off) and the test was redone with an isolation check that must pass first.

### Screenshot disclosure corrected; re-acknowledgment required; in-session upload proposal (2026-12-05; local code, tests and docs; no hosted, Auth, role, class-code, policy or migration change)
**Fix.** The screenshot disclosure said uploaded images are readable by "only you". The hosted storage policy (`evidence_workspace_read`, `mon_can_read`) also lets the Owner and Admins who have monitoring access, of the workspace the session was recorded in, read a current member's images through the API (infrastructure administrators can read everything). The text (`ActivitySettings.screenshotsDisclosure`) now states those rules and says that switching the web viewer off (a display setting) does not remove that access; turning screenshots off stops new captures but deletes nothing already uploaded. **Disclosure version `screenshots/2` -> `screenshots/3`:** an opt-in recorded under the old wording is NOT honoured, is not rewritten or deleted, and capture stays off until the person types `yes` to the new text; `keyring status`, `keyring screenshots status` (also when no agent runs) and the window say a renewed acknowledgment is required. Declined, wrong, stale or no-terminal answers leave screenshots off and change no other collector's file. No evidence deleted; docs updated (`docs/supabase/contracts/SCREENSHOTS.md`, `docs/supabase/contracts/MONITORING_CONTRACT.md`, README).
**Tests (local only):** `mvn -o test`: 285 pass, 0 fail (4 new in `ScreenshotRenewalTest`: wording and access rules, old opt-in not honoured and not carried forward, enabling touches only screenshots, and the real agent daemon refuses missing/old/other acknowledgments with every other consent file byte-identical; 3 mutations caught). `scripts/test-screenshot-renewal.sh`: the real CLI in a pseudo-terminal against a throwaway profile, 14/14 (found and fixed: with no agent running the status text omitted screenshots entirely).
**This machine.** The installed `keyring` is still the OLD build until `sh scripts/dist.sh` and `keyring restart` (not done). Because the old build would have captured under the wrong wording, screenshots were switched OFF with the existing command (`keyring screenshots off`): the other collectors' files are byte-identical, nothing deleted (no stored images existed). Re-enabling needs the new build and `keyring screenshots on`.
**Proposal (design only, nothing implemented or enabled):** `docs/supabase/records/IN_SESSION_UPLOAD_PROPOSAL.md`: optional in-session upload limited to clock-in, break, resume and clock-out; off by default with its own opt-in (`live-events/1`); break reasons withheld until after clock-out; screenshots, app/domain data and logs stay after-clock-out; offline journal, idempotent upserts on stable ids, unchanged read access, and a dashboard that never infers a stop from silence. Decisions for the owner are listed at its end.

### Stay signed in on reload; collectors enabled on this machine; real-time upload explained (2026-12-05)
**Web:** the session is now kept in the tab's `sessionStorage` (reload keeps you signed in; closing the tab ends it; another tab starts signed out) and renewed with the refresh token before expiry (proactively, and once on a 401); sign-out revokes only the local session. Local stand-in got the refresh grant, logout and a short-TTL setting (`AUTH_ACCESS_TTL_SECONDS`) for tests. Found and fixed by the new tests: a race that painted "no access" over the sign-in form when a session ended on the landing page. **Regression of the previous change, found and fixed:** the workspace header called `ws_my_permissions` on every page and the Phase 3a rehearsal (fail closed, not widened) stopped; the header and Team tab now use the role from `hub_my_workspaces`. `run_checks.sh` now fails loudly if the rehearsal does not pass. Tests: session 17 (local, 8-second tokens), hosted-intercepted 48, hub 32 (now asserts reload keeps the session), rehearsal 69/69.
**Agent (this machine only, via the supported consent path `keyring <feature> on --yes`):** log monitoring, activity, apps, screenshots (display 11) and browser domains are now ON and persist, so they run in every session. Not changed: shipped defaults stay off (consent), the agent code, any hosted state. Still needed: `sudo apt install xprintidle` (idle time reads "unknown" without it) and the Chromium extension plus `keyring browser install --extension-id ID` (domains record nothing until then). Known inaccuracy for the owner to decide: the screenshots disclosure says images upload "to a private store that only you can read"; hosted storage now also lets an Owner or Admin with monitoring access read members' screenshots (the web viewer is disabled).
**Real time:** by design nothing is uploaded while a session runs (each disclosure says "upload after clock-out"; `Uploader` sends a finished session as one batch and then deletes the local evidence). Live upload needs a new incremental path and a new consent; proposed, NOT started.

### Workspace header and Team overview (2026-12-05; web only, no migration, no hosted change)
Every workspace page now shows the workspace name and your role (it used to show only a tab strip), and Owners and Admins get a **Team** tab (`#/w/<id>/team`): every member with role and task counts (assigned, awaiting review, changes requested, accepted, from `ws_members` and `task_list`, latest 100 tasks), a prompt when submissions wait for review, a link to each person's reviewed work, and a Sessions link only when the Owner has granted monitoring access. Collaborators get no tab and the address is refused. Tests: administration 54, class code 25, regression green. **New file `web/team.js`: a running `npm run dev` must be restarted** (its file list is built at start).

### `join_by_code` APPLIED to the hosted project (2026-12-05; owner-approved, this one migration only)
Hosted version `20261205065829`, name `join_by_code`: `supabase/migrations/20261212000000_join_by_code.sql` (file sha256 `30f9b9d0...6f70` verified before; the 24 statement lines sent hash to `d0eba8cb...291f`). Checked read-only before: project `peicgddznzeumuftieok`; `classroom_roles` and `workspace_admin` applied; this migration absent; **the only class code existed but was switched off by the owner (0 enabled)**; I read counts only, never the value, and changed no class-code setting. Checked read-only after: version recorded; `hub_join` body md5/length `39c3079d...dd/1589` equals the reviewed body; owner `postgres`, `SECURITY DEFINER`, `search_path=""`, grants unchanged (`authenticated` only, `anon` none); 0 enabled codes; no definer function without an empty `search_path`. **Not done (not approved):** no fixture, no live join or invite test, no email, no Auth change, no other migration, no cleanup. The class code is still OFF; a new account can now use an enabled code, so enable it only when you want people to join.

### Class-code and invitation onboarding: review and hosted-change preparation (2026-12-05; local only; NO hosted contact; hosted migration was applied later the same day: see the entry above)
HEAD checked: `f0e9868` plus this review commit; the running `npm run dev` (port 8787, left running) already serves the fixed frontend byte for byte (it renders from disk per request): **no server restart is needed, only a page reload.** Review of `20261212000000_join_by_code.sql` (sha256 `30f9b9d0...6f70`): one function replaced, nothing else. Verified by tests: a confirmed account with no employee record joins an enabled code as a Collaborator; employee and membership are created together or not at all (forced failure after the employee insert leaves nothing); no Admin/Owner/monitoring grant; an account in another organisation, an unconfirmed account, an account with several employee records, and wrong/disabled/reset codes are refused with nothing left behind; existing members' roles and flags are untouched by a re-join; the agent's employee and membership-embed lookups return the expected rows after a join. Concurrency (real parallel sessions): same account x3, one account vs two organisations' codes, join racing a code reset (10 rounds), an Admin re-joining x3: always consistent. UI: "Invitation created. Copy and send this link." with "Nothing has been emailed"; the invitation resumes after sign-in and after sign-up; revoked, wrong-account, second-acceptance and expired links are refused; Transfer ownership works after Members re-renders. No Auth magic link is used for invitations; automated delivery is not built (would need a server-side sender with a provider secret and approved redirect destinations).
Results: SQL 949 PASS on PostgreSQL 18.4 and 17.11 (admin suite 188; 5+1 weakenings caught); HTTP admin 5, classroom 2; browser administration 48, class code 24, frontend-only 42 (intercepted), CSP 29; concurrency 13; Phase 3a rehearsal 69/69. Local Auth stand-in sign-up brake is now configurable (`AUTH_SIGNUP_LIMIT`, raised for the test demo only).
Hosted change for review (applying itself writes no rows: 1,347 rows in 27 tables fingerprinted identical before/after; schema difference = the body of `hub_join` only): see the addendum in `docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md` (previous blocker, effects, proposed post-apply check, stop conditions). Awaiting the owner's decision on that ONE migration; fixtures, a live join test, email delivery and cleanup each need their own approval.

### Join by class code for new accounts and invitation-link fixes (2026-12-05; local code and tests; hosted migration NOT applied)
Reported on hosted: class-code join and invitations "not working". Read-only hosted facts: 11 accounts, 1 owner, 1 enabled class code, 2 pending and 0 accepted invitations, 1 account without an employee record (the one refused by the code). Causes: (1) `hub_join` required an existing employee record in the workspace's organisation, so a new account could never use a code; (2) invitations are never emailed (a link is shown once to the sender), and a new person who opened the link and then created an account lost it. Fixes: migration `20261212000000_join_by_code.sql` (**prepared; its hosted application was blocked and has not been requested again; hosted `hub_join` is still the old function**); web: invitation links survive sign-in and sign-up, the join form shows the organisation message, and a transfer after an invitation re-render no longer crashes (found by the new test). Tests: SQL 931 PASS on PostgreSQL 18.4 and 17.11 (admin suite 170, 4 weakenings caught); HTTP admin 5; browser administration 44, class code 24; concurrency 9; frontend-only 42; Phase 3a rehearsal 69/69.

### `npm run dev` is now frontend-only against the hosted project (2026-12-05; local code and tests only; hosted project NOT contacted by this change)
Plain `npm run dev` (`web/dev/server.mjs`) serves the static app on http://127.0.0.1:8787/ and the browser talks directly to `https://peicgddznzeumuftieok.supabase.co`. It has no gateway, no mock Auth and no database code, never reads `DATABASE_URL`, and does not fall back. The local-database demo is the explicit `npm run dev:local` (`web/dev/local-server.mjs`; `db:*` commands unchanged). **Single checked-in source of truth: `web/supabase.public.js`** (`SUPABASE_URL`, pinned; `SUPABASE_PUBLISHABLE_KEY`). **The publishable key was supplied by the owner in chat and is now checked in** (public by design; it validates, `npm run dev` starts); it was not fetched or guessed. The server refuses a missing, placeholder, secret, service-role, legacy-JWT or connection-string value and any other URL. The `dev:hosted` script, the `.local/hosted.key` / `HUB_PUBLISHABLE_KEY` key sources and `serve_hosted.mjs` were removed (an unused git-ignored copy may still sit in `.local/hosted.key`).
Browser/API changes: `Authorization` is sent only with a signed-in user's access token (the publishable key is `apikey` only, never a bearer); Auth errors use `error_code` (the old code compared the numeric HTTP code, so `email_not_confirmed` was never recognised); SQLSTATE conflicts (40001, 55000, 23505) are conflicts whatever HTTP status the API uses; a 401 while signed in ends the session with a message (found and fixed: the sign-out redirect used to wipe that message). Every test browser is now cut off from the internet (`web/test/cdp.mjs`).
Verification (all INTERCEPTED TEST DOUBLES, not live): `web/test/dev_hosted_test.mjs` 41/41: local PostgreSQL stopped with a canary on its port (0 connections) and a poisoned `DATABASE_URL`; dummy key via a temporary config; app loads, signs in, lists a workspace; Auth and RPC requests go to the pinned origin only (apikey on all; user bearer only after sign-in; none to this server); CSP header = meta (+ frame-ancestors), connect-src exactly `'self'` + the pinned origin, other directives identical to demo; unrelated origin, local DB port and another Supabase project blocked in the browser; 12 setup-error cases; Ctrl+C. Full regression and the Phase 3a rehearsal (69/69) green; `dev:local` clean-checkout test re-run.
Not done (as instructed): no live sign-in, no hosted call, no migration, Auth change, fixture, role, timezone, screenshot viewing or portfolio publishing; `.mcp.json` and `key.txt` untouched. First live sign-in is the owner's.

### Workspace administration migration APPLIED to the hosted project (2026-12-05; on the user's direct instruction)
`workspace_admin` (hosted version 20261205055212) = `supabase/migrations/20261211000000_workspace_admin.sql` verbatim (comments omitted). Read-only check afterwards: all 9 existing memberships are still `employee` with `monitoring_access` NULL (legacy behaviour, nothing changed for them); `workspace_invitations` has RLS on and no client privilege; anonymous can still execute only the two public portfolio functions; no definer function lacks an empty `search_path`; 13 `ws_*` functions are executable by signed-in users only; portfolio publishing is still off. **Not done:** no first-Owner backfill (no hosted workspace has an Owner or Admin yet), no workspace timezones, no hosted browser or API test, no Auth change. **Caution:** `ws_create` lets any email-confirmed account create its own organisation and workspace; if hosted Auth still allows open sign-up (an open item since Phase 2), anyone can sign up and create one. Hosted Auth settings were not touched or inspected. The hosted role rules are now Owner / Admin / Collaborator (Classroom rules superseded).

### Local milestones: `npm run dev` and workspace administration (2026-12-05; local only; no hosted change)
**M1** (`0c1efae`, `279180e`): `npm run dev` is plain Node (`web/dev/server.mjs`; the legacy shell demo now starts the same server). Explicit `db:start|setup|seed|stop|reset`; `dev` never starts, resets, migrates or seeds and refuses non-loopback databases. Auth and API are real fetch requests (inspect in DevTools Network); the terminal logs method, path, status and time only. Hosted-test config and CSP unchanged (`render.mjs` is byte-identical to `render.py`, tested).
**M2** (`398c289`, `5d3f2ae`, this docs commit): sign-up and email confirmation (local Auth stand-in), workspace creation (one transaction, new organisation per account), invitations, Owner/Admin/Collaborator, ownership transfer, monitoring kept separate (`monitoring_access`), Settings -> General/Members. Migration `20261211000000_workspace_admin.sql` is **local only** (supersedes the Classroom rules once applied; not applied hosted). Contract: `docs/supabase/contracts/WORKSPACE_ADMIN.md`.
Results: SQL 924 PASS on PostgreSQL 18.4 and 17.11 (163 new, 16 weakenings caught); HTTP suites OK (admin 4, classroom 2); browser: hub 32, time 41, charts 27, evidence 27, tasks 27, portfolio 29, administration 38, class code 22, markup 8, CSP 29; concurrency 9; renderer parity 8; Phase 3a rehearsal 69/69; clean-checkout run (`npm ci`, `npm run dev`) 24/24.
Gaps: Auth stand-in is not GoTrue; hosted email confirmation, rate limits and password policy unverified; no email delivery (links shown to the sender); no workspace deletion; the hosted project still has the Classroom rules and no Owner anywhere (backfill needs separate approval).

### Phase 3 migrations APPLIED to the hosted project (2026-12-05; project `peicgddznzeumuftieok`; on the user's direct instruction)
Applied in order through the Supabase MCP `apply_migration` (each file's SQL verbatim, comments omitted): `workspace_hub` (version 20261205050613), `monitoring_sessions` (…050657), `monitoring_telemetry` (…050726), `monitoring_evidence` (…050810; adds the `evidence_workspace_read` policy on `storage.objects`), `tasks_reviews` (…051028), `portfolio` (…051052), `classroom_roles` (…051116). Hosted version stamps are application times, not the repo file numbers (`20261204…` to `20261210…`); the earlier drift between `0001`-`0004` file names and hosted stamps is unchanged.
Checked read-only afterwards: all existing memberships (9) are `employee`, so **nobody is a teacher/owner yet** (owner provisioning is pending); no client privilege on any new table (only RLS-guarded `announcements`); anonymous can execute only `public_portfolio_list` and `public_portfolio_entry`; no definer function lacks an empty `search_path`; `portfolio_settings.publishing_enabled = false`. Security advisors: expected INFO/WARN only (RLS with no policy = deny by design; definer functions executable by signed-in users and the two public portfolio functions by anon = by design; four trigger functions with a mutable `search_path` (not client-callable) and Auth leaked-password protection are open items).
**Not done:** Phase 3a packet 2a steps A to E were NOT run as written (the apply was a direct instruction, not that packet); no browser or API test has been run against the hosted project; no fixtures, roles, timezones, Storage objects or Auth changes; the hosted-test build has not been served. Publishing stays off.

### Phase 3 local completion: 3b, 3c, 3d (2026-12-03; local, synthetic data; nothing applied, nothing remote, nothing pushed)
Unapplied migrations: `20261205000000_monitoring_sessions`, `20261206000000_monitoring_telemetry`, `20261207000000_monitoring_evidence`, `20261208000000_tasks_reviews`, `20261209000000_portfolio` (all after the hub `20261204000000`).
Commits: 3b `d659117`/`c394029` (sessions, timesheets), `3f4f0f9`/`435c472` (CPU/RAM, probes, weekly, device context), `cd890bd`/`cf5a2c8` (screenshots, findings, activity, ratings); 3c `e93ef6c`/`7b2d1c0`; 3d `d5f5057`/`6356abc`; this documentation commit follows.
Local results (separate from any hosted result): SQL **693 PASS, 13 EDIT, 5 LIMIT** on PostgreSQL 18.4 and 17.11 (new suites: monitoring 95, telemetry 50, evidence 82, tasks 96, portfolio 65), agent compatibility identical before and after migrations; HTTP suites all OK; real Chromium: 32 hub, 41 time, 27 charts, 27 evidence, 27 tasks, 29 portfolio, 8 markup safety, 29 CSP; Phase 3a harness rehearsal unchanged (69/69). Effective-grants review: no client privilege on any new table except RLS-guarded `announcements`; anonymous may execute only `public_portfolio_list` and `public_portfolio_entry`; all 42 definer functions have an empty `search_path`.
Gaps and disabled features: public publishing is OFF by default (hosted stays disabled pending approved publication and takedown rules); the hosted screenshot viewer is disabled; the local Storage emulation and PostgreSQL 17.11 are **not hosted proof**; hosted clock-in compatibility with the Java agent is **unverified, not failed**; "accepted by a manager" is not Git/code verification (Phase 5). Phase 3a packet 2a steps A to E are still **pending**; Phase 4 not started.
Approval gates (separate): 3a A to E (packet 2a); 3b migrations + timezone provisioning + live Storage; 3c migration; 3d migration + publication rules. Drafts: `docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md`.

### Phase 3b slice 1: sessions, breaks and daily timesheets (2026-12-04; local, synthetic data; nothing applied, nothing remote)
New unapplied migration `20261205000000_monitoring_sessions.sql` (workspace timezone table, read-only `mon_*` functions; no older table or policy changed) and `web/time.js` (+ `ui.js`). Access: an employee reads their own; a manager reads sessions that **record their workspace** for **current members** (not the person's other workspaces);
peers, outsiders, other tenants, anonymous: nothing; break notes are the employee's alone. Time: work = clock-in/resume to break/clock-out minus **known** interruptions; breaks and gaps are never work; no clock-out is never invented and its open time is not counted; an interruption of unknown length is flagged, not deducted; coverage is shown apart and never changes a total;
days are workspace-timezone days (midnight split and DST tested). Local verification: SQL 400 PASS on PostgreSQL 18.4 and 17.11 (95 new; five weakenings caught), HTTP 12, real Chromium 41 (manager and employee journeys, tampering, keyboard focus, wide and narrow layouts). **Not hosted-verified.** Contract and click-through: `docs/supabase/contracts/MONITORING_CONTRACT.md`, `docs/web/README.md`.
The Phase 3a hosted packet (revision 2a, steps A to E) is unchanged and still **pending approval**. Charts, screenshots, findings and app/domain/rating views are the next increments.

### Phase 3a hosted-mode harness and step 0 (2026-12-03; local work plus a read-only recheck; nothing applied, no live API call)
Step 0 of the packet (read-only recheck) was approved and done: the remote state is identical to revision 2 and there are no collisions; steps A to E are not approved. Built locally `web/test/hosted_e2e.mjs` (+ `agent_lookup.mjs`, `hosted_config.mjs`,
`hosted_audit.mjs`, `hosted_api.mjs`) and `web/dev/hosted_rehearsal.sh`: explicit hosted mode pinned to `peicgddznzeumuftieok`, synthetic credentials only from a 0600 file, publishable key only, per-request audit, fail-closed on a wrong project, a rejected or missing credentials file or key, and on any
declared-denied operation that succeeds. Rehearsed against a local database and mock gateway: 23/23 refusal tests, 69/69 harness checks, agent lookup identical at three checkpoints, write inventory unchanged (6 created, 2 edited, 2 deleted, 4 remain; 3 role updates). No real fixture password prepared.
See `docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md` (revision 2a). Fresh approval is required before step A.

### Phase 3a hosted-verification packet, revision 2 (2026-12-03; local work only; nothing applied, no live call)
`docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md` revised from `80cbd0c`. **CSP fixed:** one generated policy (`web/dev/render.py`) in the meta tag and the HTTP header; `hosted-test` allows only `'self'` and the
reviewed project origin and a publishable key only; checked in real Chromium with no live call (28 checks: configured origin allowed, unrelated origins blocked, other directives still enforced, the old self-only meta shown to block the request).
**Agent smoke narrowed:** membership lookup before and after the migration plus one listed denied write (0 rows expected, verified afterwards); no hosted clock-in, device, session, event or sampler write; full hosted clock-in compatibility is
**unverified, not failed** (local evidence kept: identical lookup and upload path before and after the migration, 3 employees, PostgreSQL 18.4 and 17.11). **PostgreSQL 17.11** (throwaway Supabase container) now runs all suites: 305 PASS / 13 EDIT / 5 LIMIT, 103 hub checks.
Exact fixture IDs, three role updates and the announcement write inventory (6 created, 2 edited, 2 deleted, 4 remain) are in the packet. Hard delete accepted for synthetic announcements only; **retention unresolved before real rollout**. Open sign-up, GitHub, leaked-password
protection, hosting and fixture cleanup are outside the requested approval. **No hosted verification has been done.** Fresh approval is required before the first remote write.

### Phase 3a workspace hub (2026-12-03; local, synthetic data; separate from Phase 2B; nothing remote)
Built `web/` (sign-in, landing, People, announcements) and the **unapplied** migration `20261204000000_workspace_hub.sql`.
Verified locally: SQL suite 305 PASS / 13 EDIT / 5 LIMIT on PostgreSQL 18.4 (103 new hub checks; seven deliberate weakenings are
caught); 16 HTTP-level checks as ordinary identities; 32 real-Chromium checks. A manager manages announcements in their workspace;
a member reads but is refused every manager action (also when bypassing the UI with their own session); an outsider (same tenant or
other tenant) is refused when changing the workspace or record id. Contract, enforcement table and the changes needing approval:
`docs/supabase/contracts/HUB_CONTRACT.md`; run it with `web/dev/up.sh`. Not verified: real GoTrue/PostgREST (a local gateway with no
authorization logic stands in), PostgreSQL 17, hosting. Agent and Phase 2B code unchanged.

### Phase A live verification (2026-12-03; project `peicgddznzeumuftieok`; synthetic data)
Applied migration **`20261203105755_activity_windows`** (PostgreSQL 17.12; post-apply checks passed), created fixtures F/G/H, ran
the packaged agent (fix `b9a9ea3`, hostname `synthetic-f` via a private UTS namespace, private keyring, screenshots off, one profile,
two sessions): one **rated** (74.979) and one **insufficient** result, equal to an independent recompute; replay of session 2
left session 1 and all event ids/bindings unchanged; 50 anonymous/same-workspace/cross-tenant attempts, 0 unauthorized
successes, targets unchanged; owner edits and 10 constraint rejections reported separately. Not exercised: domains via Chromium
live, Phase B screenshots, Storage, historical audit. Record: `docs/supabase/records/PHASE_A_VERIFICATION_20261203.md`. The privacy,
consent, retention and local-law review remains unresolved.

### What is verified, by layer (kept separate, not summed; none re-run on 2026-12-03)
- **Local, real machine, Linux/X11:** agent, CLI and JavaFX client, recovery, encryption, journal monitoring
  with real `journalctl` and a synthetic desktop (details above).
- **Mocked or local-SQL:** Maven tests against a mock Supabase (186 recorded on 2026-12-02) and local
  PostgreSQL policy tests (99 PASS, 9 EDIT, 3 LIMIT recorded). These are not live verification.
- **Live (project `peicgddznzeumuftieok`):** the upload, isolation and replay checks recorded in
  "Live verification of log analysis" and the 2026-11-30 sections. Not verified live: see Pending.
- **Not verified anywhere:** Windows, macOS, a non-`adm` account, browser login (no web app exists).

### Unresolved prerequisites and open decisions
- Privacy, consent, retention and local-law review before monitoring real people: **unresolved, not done**.
- Primary customer: companies, cohorts, or both via a workspace-type setting. Recommendation: companies first,
  with a `workspace_type` field reserved. **Pending owner confirmation.**
- Web project location, framework and hosting: proposed in `docs/history/handover.md`, not decided.
- Join credential design (expiring and revocable, separate from `workspaces.code`): to be decided in 3a.
- Housekeeping: `key.txt` in the repository root is gitignored and was deliberately not opened.

### Milestone detail
(Local and mock results first; the live results follow in "Live verification of log analysis".)
Implemented in `com.keyring.analysis`: journal adapter, session-gated worker,
deterministic rules, encrypted persistence, upload, CLI (`keyring monitor`,
`keyring findings`) and window controls. Result schema and data contract:
`docs/supabase/contracts/ANALYSIS_CONTRACT.md`.
- **Verified locally:** `mvn test` 186/186 (new: 46 analysis unit tests, 8 uploader
  tests against the mock server, 1 end-to-end test of the real agent with a scripted
  journalctl); `sh supabase/tests/run_local.sh` passes (99 isolation checks incl.
  `analysis_isolation.sql`). A demonstration with real `logger --journald` entries,
  a packaged agent and a mock server showed: nothing read before clock-in, none
  during a break or after clock-out, ciphertext at rest, no upload while the server
  was down, automatic retry, no duplicates on a second upload, and none of the canary
  secrets in what the server received.
- **Not verified at the time of writing this bullet** (see the live section below for the
  later outcome): the system journal with a non-`adm` account; Windows and macOS
  (reported unsupported).
- **Overhead measured** (demo, 2 s sampling, about 1 minute with 3 crashes and 8 errors):
  analysis thread about 30 ms CPU; the `journalctl` children about 30 ms; the whole
  agent idles near 0.25% of a core. Whole-process figures during the run (about 2.5%)
  are dominated by collectors and upload, not by analysis. RSS 69 MB idle to 100 MB
  after a run and upload; not attributed to analysis (JIT and upload buffers).
- **Final verification, local real-machine checks (2026-12-02):**
  - *Preflight (read-only):* project ref `peicgddznzeumuftieok`
    (`https://peicgddznzeumuftieok.supabase.co`; the display name is not available to the
    tools used here). Remote history = 5 versions `20261130115433`, `…115448`, `…115503`,
    `…115516`, `20261130121006`; all prerequisites of the new migration are present.
    All 7 schema-fingerprint hashes of the live project equal a local build of those 5
    migrations. Remote is PostgreSQL 17.12; the local tests ran on 18.4.
  - *Non-adm account:* **pending.** This machine has one account (`kali`, in `adm` and
    `sudo`; `sudo` needs a password). No group was added or removed. Substitute run: the
    real `journalctl` against journal files this user cannot read ("No journal files were
    opened due to insufficient permissions", exit 1). The packaged agent showed both
    sources `PERMISSION_DENIED`, coverage 0%, evidence `insufficient`, findings
    `LOG-SOURCE-UNAVAILABLE` and `LOG-COVERAGE-INCOMPLETE`, and 0 events counted although a
    readable crash was written. A missing `journalctl` showed `UNAVAILABLE` the same way.
    Missing access never appeared as zero errors or complete coverage. This does not
    replace a test as a genuine non-`adm` user.
  - *Monitoring dialog (synthetic Xvfb desktop, real packaged window, clicks by xdotool):*
    open -> disclosure text matched the configured source and approved app; **Cancel** ->
    nothing persisted, agent OFF; open -> **OK** -> `monitoring.json` `enabled=true`,
    `disclosure=log-monitoring/1`; clock-in by clicking the window; **Turn off** ->
    persisted `enabled=false` at once, session unaffected; an event written while off was
    not ingested; **re-enable** (dialog, OK) -> 0 events counted for the disabled period;
    a new event counted; clock-out by clicking. Server-side (mock) totals: 2 crashes
    (first running period + after re-enable), none for events written before clock-in or
    while disabled; no canary strings in uploaded rows. The window's status text matched
    the agent's at each step. Cosmetic: the disclosure's hard line breaks wrap oddly in
    the dialog.
  - *Defect found and fixed:* `keyring monitor status` printed `null windows waiting`
    when local evidence storage was unavailable; it now says so. 186/186 tests pass.
- **Limits:** results upload after clock-out only (delayed by decision); an
  employee can inject journal entries, so findings are not tamper-proof; approved
  application names match exactly.

## Live verification of log analysis (2026-12-02, project `peicgddznzeumuftieok`)
**Status: the live checks that were run passed. The whole suite is NOT complete** (see
"Not run"). Nothing was deleted; fixtures stay until separate approval.

**Applied:** migration recorded as **`20261202145926`** (`analysis_windows_findings`) through
`apply_migration`; no `db push`, no history repair. The repo file was renamed to that version.

**Commands and tools:** `apply_migration`; one SQL insert for the fixtures (bcrypt hashes
only; plaintext passwords were generated locally, never printed, and deleted afterwards);
packaged agent `keyring start`, `keyring login <email> --password-stdin`,
`keyring monitor on --yes`, `keyring clock-in TEST-WS`, `keyring clock-out` with **no display
set**, so screenshots reported `unsupported (headless JVM (no display))`; synthetic events
with `logger --journald` (raw text carried a password, a path, a URL with a token, and this
machine's hostname); a Python client (`urllib`) using password-grant tokens of the three
test users and the anonymous publishable key only (no service role) for every
authorization check; read-only privileged SQL only to inventory rows and to compare
before/after table hashes. The harness script lives in the session scratch folder and is
not committed.

**Fixtures created (all synthetic, `example.com`):**
| Kind | IDs |
|---|---|
| `auth.users` C, D, E (`xyz-live-c@`, `-d@`, `-e@`) | `c0000000-0000-4000-8000-000000000001`, `d0000000-0000-4000-8000-000000000001`, `e0000000-0000-4000-8000-000000000001` |
| `auth.identities` (email) | `11d97bc6-73fc-4ad3-a8cb-84402c3aef92` (C), `4ccc69da-dcec-445c-83e6-ee044a9bbcf9` (D), `43f25c68-ecc9-4cc6-9a68-552c4e002872` (E) |
| `tenants` | `e0000000-0000-4000-8000-000000000002` (E) |
| `workspaces` | `e0000000-0000-4000-8000-000000000003` (`TEST-WS-E`) |
| `employees` | C `c0000000-0000-4000-8000-000000000004` and D `d0000000-0000-4000-8000-000000000004` (both in existing tenant A / `TEST-WS`), E `e0000000-0000-4000-8000-000000000004` |
| `workspace_members` | (`a0000000-…0003`, C), (`a0000000-…0003`, D), (`e0000000-…0003`, E) |
Created by the agent run (as C): device `478ec26d-2878-42ba-a08f-37f86356493f` (its `hostname`
column holds this machine's host name: existing behaviour); session
`999db37a-3f09-400f-a886-65953b4f125e` (workspace `TEST-WS`); events `f4f69208-9daf-4c3c-ae90-6c3d4c95854b`
(CLOCK_IN), `226d553d-663a-4c7f-94dc-934cb999f5dc` (CLOCK_OUT); telemetry `0488a2d2-065a-4238-acaa-5dc251707a23`
`3504870e-f30e-4b8b-b178-8df7b9f4df98` `6d469739-3d87-4081-9b31-8dd8d6ae024f`
`713ff587-ed3a-43da-9aab-c9da48726f05` `99098af2-7fce-477b-8cfc-c81a45d12c26`; analysis windows
`4e9d1eec-4565-5162-8bc3-e07aaf0158d2` (window, partial, ended at clock-out) and
`ea83a2a5-2aee-5f72-802a-02b1a94ef4db` (session summary); findings
`27591916-2dce-544c-a844-9883fada6fec` (`LOG-CRASH-REPEAT`), `c22f40e3-c56a-5f42-bfa1-8784eaeac64d`
(`LOG-APP-ERROR-BURST`), `ec5ea49d-2740-52a6-ae65-776159e0e7da` (`LOG-OUTPUT-NOT-AVAILABLE`).
Unexpected objects: **none**. No observations, no screenshots, **0 Storage objects**, 0 rows with the
forged-row ID prefix `f0000000-`. Existing users, passwords and rows were not touched
(`auth.users` hash and all 10 existing tables unchanged).

**Passed**
- Session upload through the real agent; analysis uploaded after clock-out. Persisted values equal
  the agent's: 3 crashes, 6 errors for the approved app, coverage 1.0 over 25.5 s; the two entries written
  before clock-in were not counted. Scan of all analysis rows: no hostname (compared with the stored
  device hostname), no canary, path, URL or raw message.
- Reads (46): C sees exactly its own rows in the 2 new and 10 existing tables; D (same tenant and workspace)
  and E (other tenant) see none of C's or A's rows; anonymous gets 401 everywhere.
- UPDATE/DELETE attempts (98) by D, E and anonymous against C's rows and A's existing rows in
  `analysis_*`, `work_sessions`, `session_events`, `telemetry_samples`, `observations`, `screenshots`,
  `devices`, `employees`, `workspace_members`: no row returned or changed. Of 48 updates, 22 affected zero
  rows (RLS) and 26 were refused (403/401); all 50 deletes refused or zero rows (C cannot delete its own
  analysis rows either: no DELETE privilege). A zero-row response was not accepted as proof: after
  all phases every one of the 14 compared table hashes equals the snapshot taken before the attacks,
  including `analysis_findings` once the single intentional change was reversed; with the pre-restore
  difference limited to one field of one row.
- Forged inserts, all refused and none created (verified by absence of any `f0000000-` row): D and E posting
  windows/findings as C or onto C's session, window or finding ids by upsert; C forging another employee's
  device, another tenant, another workspace, another employee's session, another employee id, an invalid
  `scope`, a finding with a foreign session or workspace, a non-`LOG-` rule id, a `kind` of `score`;
  anonymous inserts and upserts. C rebinding its own window to another session, device, employee, tenant or
  scope, and its own finding to another session, employee, workspace, tenant, a non-existent window,
  a non-`LOG-` rule or a `score` kind: all refused. Counts: 24 + 14 refusals.
- Replay (reported separately from access control): C re-sent its 2 windows and 3 findings by id with
  `merge-duplicates`: no duplicates, values identical.
- Privileges, by `has_table_privilege`, not by a destructive operation: on the new tables
  `authenticated` holds only INSERT, SELECT, UPDATE; `anon` holds nothing; no DELETE, TRUNCATE, REFERENCES,
  TRIGGER or MAINTAIN for either. Existing tables: no client TRUNCATE or DELETE (as before).
- Advisors after the change: security unchanged (one existing warning, leaked-password protection off);
  no new performance finding other than "unused index" on the new, empty tables.

**Permitted by design (not a failure; the test expectation was wrong)**
Moving a finding to another window of the same session, employee, workspace and tenant. Observed live: C
re-pointed finding `27591916-…` from its window to its session-summary window. Contract check: the policy and
the documented relationships are met (same session/employee/workspace/tenant; the windows share the session's
device; the contract defines no rule-to-scope pairing and no relation between a finding's time range and its
window's). Classified as an owner edit. Restored by C's own sign-in with a conditional update (id **and** the
expected current `window_id`): one row, only `window_id` changed back to
`4e9d1eec-4565-5162-8bc3-e07aaf0158d2`. The table has no `updated_at` and no triggers, so no audit
timestamp changed. Table hash then equalled the pre-test hash.

**Not run / not covered**
- A genuine non-`adm` account (still the stand-in test only); browser login (none exists; sign-in is email
  and password); Windows and macOS.
- Live forged **inserts into the existing tables** (for example D posting a session for C); the live run covered
  existing tables for reads, updates and deletes only. Those inserts are covered by the local
  `same_workspace_isolation.sql`, not by this live run.
- Storage cross-access (no objects were created in this run); a live check with the system journal;
  open-session upload (delayed by design); `anon` privilege cleanup below.

**Observation, pre-existing, not changed:** `anon` and `authenticated` hold MAINTAIN (and `anon` also
REFERENCES and TRIGGER) on all 10 existing application tables, from the project's default privileges.
MAINTAIN allows VACUUM, ANALYZE, REINDEX, CLUSTER and LOCK TABLE; PostgREST does not expose those statements.
The new tables do not have it. Revoking it from the old tables needs its own approved migration.

**Cleanup:** agent and test processes, the private keyring session and the synthetic X display were stopped;
the plaintext credential files were deleted. Database fixtures and rows stay.

## Pending (not verified)
| Item | Blocked on |
|---|---|
| Clock-in, upload and refresh through the application with the real account | the owner running a session; sign-in and workspace now work (`DEV-WS`) |
| Disable the GitHub provider (and delete its OAuth app) | dashboard action by the owner (no tool available here can change it) |
| Live isolation between two employees of one workspace, older tables | reads, updates and deletes were run live on 2026-12-02; inserts remain (row below) |
| Live system-journal coverage | a monitored session on a machine that reads the system journal under a non-`adm` account |
| Windows runtime | a Windows machine |
| macOS runtime, incl. screen-recording permission | a Mac |
| Migration filename reconciliation (`0001`–`0004`) | approval; not performed |
| Live inserts by a same-workspace peer into the existing tables; Storage cross-access | not run live (local SQL covers inserts) |
| Revoke MAINTAIN/REFERENCES/TRIGGER from `anon`/`authenticated` on the 10 older tables | its own approved migration |
| Non-`adm` account check of the journal sources | a second ordinary account on a real machine (none here; no sudo) |

## Changes after the closeout (2026-12-02, local only; nothing remote)
- Renamed the product from `xyz` to **KeyRing**: command `keyring` (window
  `keyring-ui`), Java package `com.keyring`, profile `~/.keyring-agent`,
  `keyring.properties`, `KEYRING_HOME`, unit `keyring-agent.service`, key store
  service `keyring-agent`, encrypted-file marker `KRG1`. The synthetic Supabase
  accounts keep their `xyz-live-` names; applied migrations were not edited.
- Short commands: `keyring start|stop|restart|ui|logs`, `clock-in CODE`,
  `break REASON`; `stop` now waits for the agent to exit.
- `Makefile`: `make start|stop|status|login|clock-in|...`, `make keyring`
  (installs `secret-tool`), `make link` (user) and `make install` (system-wide).
  Guards refuse rebuilds or installs while an agent runs.
- Sign-in is **email and password only** (`keyring login you@example.com`,
  hidden prompt, `--password-stdin`, or the window's form). Browser/OAuth code,
  PKCE, the loopback listener and the provider/redirect settings were removed.
- Fixed: `keyring ui` opened no window (packaged launchers must not inherit
  `_JPACKAGE_LAUNCHER`); `status` crashed on an unreachable display; tests read
  the developer's real profile (now isolated); a stored sign-in is no longer
  described as plaintext.
- Verification: `mvn -B clean test` 129/129; `sh supabase/tests/run_local.sh`
  passes; rebuilt package exercised on temporary profiles (start/stop/restart,
  break text with shell metacharacters, window, install into a temporary prefix,
  wrong password against the real project, hidden prompt in a pseudo-terminal).
- Not verified: a successful email sign-in typed into the application with a
  real account (none exists yet); the install into the real `/opt`.

## Live project observed read-only (2026-12-02)
- Migration history: five rows, the last `20261130121006_revoke_client_truncate`.
  Client TRUNCATE grants: 0. Security advisor: only leaked-password protection.
- Providers (public settings): email on, GitHub **on**, Google off; sign-up
  **open** (`disable_signup=false`). Decision by the owner (2026-12-02): disable
  GitHub; leave sign-up for the Phase 3 employee sign-up page, since the tool
  offers only sign-in and clock-in. GitHub not yet disabled (README §7).
- A third Auth user exists that is **not a test fixture**: created through the
  application's GitHub sign-in on 2026-11-30, no password, no employee row, so
  no workspace and no uploads. It is the owner's real account: do not delete.
  **Update, 2026-12-02 (at the owner's request):** tenant `Dev`, workspace
  `DEV-WS`, employee and membership rows were added for it (IDs in
  `docs/supabase/records/FIXTURES.md`), so it now has a workspace. Later the same day a
  password was set on it at the owner's request (a weak, owner-chosen one that is
  not recorded here; the owner was advised to replace it). `keyring login` with
  that account then succeeded through the application (workspace listed, sign-in
  stored encrypted), and a wrong password was refused: the first email sign-in
  with a real account.
  It is evidence that the browser sign-in completed once live (token exchange,
  encrypted storage); the flow has since been removed.

## Remote changes made on 2026-11-30
Authorization: the owner's instruction "apply migrations 0001-0004 to Supabase
and run the live checks". Creating the test accounts and rows was the
implementer's means of running the checks; it was reported afterwards, not
itemized in advance.

1. Applied four migrations (history versions `20261130115433`, `…115448`,
   `…115503`, `…115516`); these create the tables, policies, grants and the
   private `evidence` bucket.
2. By direct SQL: 2 Auth users and identities, 2 tenants, 2 workspaces,
   2 employees, 2 memberships.
3. Through the public API as those users: 2 devices, 2 sessions, 7 events,
   20 telemetry rows, 4 screenshot rows, 2 observations, 4 Storage objects.
   The replay test re-upserted one session's rows and object.
4. Auth activity: password sign-ins, one refresh-token rotation, one global
   sign-out of test user A.
5. Forged-write attempts by test user B: all rejected, nothing stored.

No provider, URL or other project setting was changed. Earlier the same day,
before authorization, only reads and two deliberately invalid token-exchange
requests were sent. The closeout itself made **no remote writes**. Exact IDs
and paths: `docs/supabase/records/FIXTURES.md`. Nothing has been deleted.

## Migration `0005` and re-run (2026-11-30, after the closeout)
Authorization: the owner's instruction "apply 0005 and re-run the live upload
and isolation checks".

Remote changes: migration `20261130121006_revoke_client_truncate` applied
(file: `supabase/migrations/20261130121006_revoke_client_truncate.sql`); new
random passwords set by SQL on the two synthetic users (since deleted locally);
sign-ins and one token refresh; 2 more sessions with 7 events, 20 telemetry
rows, 4 screenshots and objects, 2 observations; 1 more synthetic device.

Verified after applying:
- [x] `anon`/`authenticated` TRUNCATE grants 20 → 0; `service_role` keeps 10;
      hash of all other grants unchanged; `postgres` default privileges no
      longer give clients TRUNCATE; `supabase_admin` defaults untouched.
- [x] Schema fingerprint equals a local build on all seven aspects; remote
      statement hash of `0005` equals the repository file.
- [x] Packaged agent upload: 5 events match local to the millisecond, 19/19
      telemetry (none during the break), 3/3 screenshots with matching sha256
      and size, authorized retrieval, token refresh, local evidence removed.
- [x] Offline then replay: no duplicates (6/6 checks).
- [x] Cross-tenant and anonymous isolation: 46/46; earlier sessions intact.
- [x] Local: `run_local.sh` passes with all migrations (69 PASS, 7 EDIT,
      3 LIMIT).
- Not re-run: server sign-out/revocation, same-workspace live
  check. TRUNCATE refusal was checked remotely by privilege lookup only, not by
  attempting it.
- Security advisor unchanged (leaked-password protection only).

## Live checks performed (first run)
Sign-in used the EMAIL password grant from a test harness, handed to the agent
over its normal local channel. At that time the application offered only browser
OAuth; email and password sign-in was added afterwards and OAuth removed
(2026-12-02), so this harness login is now the same request the application sends.

- [x] Membership lookup and workspace binding with a real token.
- [x] Real token refresh (agent given an expired token; server rotated it).
- [x] Packaged agent session: 5 events and times match local to the millisecond.
- [x] 19/19 telemetry rows; none during the break.
- [x] 3/3 screenshots (synthetic display): row and object sizes and sha256 match;
      `KeyRing fetch-shot` verified; local evidence removed after confirmation.
- [x] Observation upload (GPU "unsupported" from the agent; nested synthetic
      data from the harness).
- [x] Unreachable server keeps records; replay of an identical pending session
      leaves counts at 1 session, 2 events, 1 sample, 1 screenshot, 1 object,
      1 observation. (Unreachability was simulated with a dead address.)
- [x] Isolation, 46 checks: other tenant and anonymous read nothing from all 10
      tables; forged event/telemetry/observation/screenshot/session writes and
      object read/write/list denied; no public URL; owner cannot delete.
- [x] Server sign-out → refresh rejected → AUTH_REQUIRED, session kept pending.

Not covered live: a sign-in typed into the application by a real user, a real network drop during upload,
same-workspace isolation. The harness that ran these checks is not in the repo.

## Proposed live same-workspace check (needs approval; nothing created)
Remote writes it would make, all synthetic and added to `docs/supabase/records/FIXTURES.md`:
one Auth user `xyz-live-c@example.com` with identity (random password, then
discarded), one `employees` row in tenant A, one `workspace_members` row for
`TEST-WS`. C would attempt to read, update and attach to A's existing records
and objects; every attempt should be refused. A broken policy would let an
attempt alter A's synthetic rows. C also performs one positive upload of its own.

## Migration history
Statements and deployed schema match the repository. One inconsistency remains:
`0001`–`0004` have repository versions `0001`–`0004` but remote versions are
timestamps (`0005` already matches). **Do not run `db push`.** Proposed, local
only, awaiting approval:
`0001_phase1_min_tables.sql` → `20261130115433_phase1_min_tables.sql`,
`0002_phase1_rls.sql` → `20261130115448_phase1_rls.sql`,
`0003_phase1_evidence.sql` → `20261130115503_phase1_evidence.sql`,
`0004_phase2_observations.sql` → `20261130115516_phase2_observations.sql`;
then `supabase migration list` must show five matched rows.

## Privileges
TRUNCATE removed from client roles by `0005`. Still held by them and deferred:
REFERENCES, TRIGGER, MAINTAIN. `service_role` holds no SELECT/INSERT/UPDATE/
DELETE on the application tables.

## Local tests
- `mvn -B clean test` at closeout → 132 run, 0 failures at closeout; 129 run, 0 failures after
  the 2026-12-02 changes below.
- `sh supabase/tests/run_local.sh` → TRUNCATE 11/11 tables without `0005`,
  0/11 with it; same-workspace suite 69 PASS, 7 EDIT, 3 LIMIT either way. Local
  stubs stand in for Supabase's auth, storage and API layers.

## Employee editability (current, allowed behaviour)
An employee can, with their own token: rewrite their session times, rewrite or
add events (turn a break into work), rewrite telemetry, observations and
screenshot metadata, replace their screenshot files, and insert backdated
sessions. They cannot delete rows. **Records are self-reported and not
tamper-evident.** UPDATE cannot simply be revoked: the application uploads with
`ON CONFLICT DO UPDATE`, which Postgres refuses without UPDATE (tested), and
Storage overwrite needs it too.

Known gaps within their own rows: a session or screenshot may name a colleague's
`device_id`, and a screenshot row may point at a colleague's object path. The
object stays unreadable to them, but a manager view that trusts `object_path`
would show the colleague's image under their name.

## Advisors (2026-11-30)
Security: leaked-password protection disabled (WARN). Performance: 12 unindexed
foreign keys (INFO); 18 policies re-evaluate `auth.uid()` per row (WARN).

## Platform and test matrix
| Platform | Unit/integration | Agent | Screenshots | Key store | Package | Autostart |
|---|---|---|---|---|---|---|
| Kali 2026.2 x86_64, X11 (Xvfb for captures) | 129/129 | pass | pass (synthetic) | real, isolated | pass | files verified; transient unit pass; real login NOT run |
| Linux Wayland | status logic only | not run | reported unsupported | - | - | - |
| Linux aarch64 | - | not run | - | - | profile only | - |
| Windows | command/parse logic only, on Linux | NOT RUN | NOT RUN | NOT RUN | NOT RUN | file content only |
| macOS x86_64/arm64 | command/parse logic only, on Linux | NOT RUN | NOT RUN | NOT RUN | NOT RUN | file content only |

Command: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -B test`
(Maven 3.10.0, JDK 21.0.11-ea) → 129 run, 0 failures, 0 errors, 0 skipped (2026-12-02).

## Platform checks still to run (each on a real machine)
1. `mvn test`, `java scripts/Package.java`; start the packaged agent.
2. clock-in → status → close window → samples continue → kill agent → restart →
   paused → `recover` → clock-out.
3. `KeyRing status` shows encryption on; files under `screenshots/` start `KRG1`.
   Repeat with the key store locked.
4. Screenshot with each display selected; on macOS with Screen Recording
   permission both granted and denied.
5. `agent install`, log out, log in: agent running; reboot with an open session:
   paused. `agent uninstall`: profile intact.
6. Windows: a second local account cannot connect to the socket or read the
   profile. macOS: same.
7. Check each collector's values against the OS's own monitor.

## Known defects and limitations
- macOS without Screen Recording permission may capture only wallpaper/own
  windows; Java cannot detect this (only single-colour frames are rejected).
  Must be resolved or disproved before trusting macOS screenshots.
- Windows: no peer-credential check (directory ACL only); no crash supervision;
  location, DPAPI and counters never executed.
- Wayland capture, Intel/Apple GPU, macOS location, per-process network bytes:
  not implemented.
- Open sessions upload only after clock-out.
- Memory-only sign-in ends with the agent; collection then waits for sign-in.
- Session/outbox records are unencrypted; `outbox/uploaded/` and `quarantine/`
  grow without a retention limit.
- Retrying a partial session resends its telemetry (idempotent, not minimal).
- Encryption of old plaintext records runs at agent start or after `recover`.
  Replaced plaintext is not securely erased from the device.
- The storage cap is checked before writing, so it can overshoot by one record.

---

# Historical records (superseded where they conflict with the above)

Browser (OAuth) sign-in existed first, for GitHub and briefly Google; it was
removed on 2026-12-02 and email and password is the only sign-in. References to
browser sign-in, GitHub or the redirect URL below are historical.

The product was later renamed from `xyz` to KeyRing; the records below keep
the names in use when they were written.

## Milestone E — independent agent: implemented, demonstrated on Linux (2026-11-30)
Behaviour:
- `xyz agent run|start|stop|status`: one long-running agent per profile
  (`daemon.lock`) owning the only collector (`collector.lock`).
- CLI and UI are clients over a Unix domain socket (0600, owner-only profile,
  peer-user check); no network listener. UI starts the agent if needed;
  closing it changes nothing.
- Without an agent: `clock-in`/`resume`/`recover` refuse; `clock-out`,
  `break`, `status`, `upload` work locally.
- Restart with an open session: collection paused until `xyz recover` / UI
  button, including while on break; stale acknowledgements are discarded.
- Samples/captures that finish after a break or clock-out are discarded.
- `xyz agent install|uninstall`: systemd user unit + XDG autostart (Linux),
  LaunchAgent (macOS), Startup-folder script (Windows).
Fixed Phase 1 defects:
- A `]`/`}` in a break reason made `session.json` unreadable (reproduced live);
  control characters broke JSONL lines and server JSON.
- In-flight captures could be stored after break/clock-out.
- The UI display selection never reached a running collector.
Verification: `mvn -B test` → 93 run, 0 failures (JDK 21.0.11, Kali, X11).
Demo (packaged dist, Xvfb :91, synthetic profile, MOCK server): UI open/close
with samples continuing; second agent and `xyz collect` refused (exit 3);
`kill -9` → restart → no samples until recover; transient systemd user unit
restarted the killed agent into the paused state; clock-out + upload.
Not verified: installed autostart across a real logout/reboot; macOS/Windows.

## Milestone F — automatic synchronization: implemented (mock server only)
- One upload owner in the agent (`SyncWorker`); `upload.lock` still guards CLI
  runs without an agent. Triggers: poll (10 s), clock-out, sign-in, `upload`.
- States: DISABLED, IDLE, SYNCING, OFFLINE, AUTH_REQUIRED, BLOCKED, RETRYING.
  Backoff 5 s doubling to 5 min with jitter on a monotonic clock; AUTH_REQUIRED
  does not retry and never opens a browser.
- All sessions' boundaries are sent before any evidence. Per session:
  pending / partial (`.partial` marker) / confirmed. Evidence is deleted only
  after full server confirmation; one unreadable image no longer blocks others.
- Offline authorization: cached membership authorizes clock-in and collection
  for `auth.offline-max-days` (default 7) after the server last confirmed it,
  refreshed every 6 h while online. A clock set back more than a day also
  expires it. Revocation is learned only when the device reaches the server.
- A session stamped at clock-in stays uploadable if the login lapsed before
  clock-out (previously it became permanently local-only).
Fixed Phase 1 defects found against the REAL project (read-only calls):
- `/auth/v1/settings` nests providers under `external`; the client looked at
  the top level, so login always reported "provider not enabled".
- PKCE exchange must be JSON `{auth_code, code_verifier}`; the client sent
  form data (real server: `bad_json`). The mock now enforces both shapes.
Verification: `mvn -B test` → 103 run, 0 failures. Demo (packaged, MOCK
server): HTTP 500 while clocking out → RETRYING → automatic upload after
recovery; row counts grew exactly once.

## Milestone G — recovery and protected storage: implemented
- Persistence stays file-based; every replaced record is temp + fsync +
  atomic rename + directory fsync; appends are flushed and survive a torn
  previous line. Damaged lines and unlisted images are moved to `quarantine/`
  after upload, never silently dropped. Corrupt `session.json`: operations
  report it; `xyz recover` moves it aside.
- AES-256-GCM (JDK) for telemetry lines, screenshot images and screenshot
  metadata, and for the persisted sign-in (`auth.enc`). One random key per
  profile in the OS key store (`secret-tool` / Keychain / DPAPI); only its
  fingerprint is in the profile. Missing, wrong or locked key: refuse, explain,
  delete nothing, never create a replacement over encrypted data. No plaintext
  fallback. Session/outbox records stay plaintext (0600) so clock-out never
  needs the key.
- Phase 1 plaintext evidence and `auth.json` migrate when the agent starts.
- Evidence stops at the storage cap (now includes telemetry) or below 100 MB
  free; clock-out is unaffected.
- Silence over 2 minutes between collecting ticks (suspend, stall, clock jump)
  requires acknowledgement; acknowledgements add a `RECOVERY_ACK` session
  event. Event times never run backwards.
Fixed Phase 1 defects: a pre-login session (or another employee's) could be
bound to whoever was signed in at clock-out; a closed session could be
overwritten by the next clock-in if queuing had failed.
Verification: `mvn -B test` → 123 run, 0 failures. Demo with a REAL GNOME
Keyring in an isolated D-Bus session (`secret-tool` 0.21.8 unpacked into a
temporary directory; not installed): plaintext migration, ciphertext on disk,
upload + checksum retrieval (MOCK server), locked keyring (commands stay under
1.2 s after fixing two blocking paths found by the demo), unlock.
Not verified: macOS Keychain, Windows DPAPI, KWallet, real power loss, real
disk-full, real suspend/resume.

## Milestone H — collectors and platforms: implemented; Linux/X11 verified only
- Optional collectors, one at a time off the sampling thread, RUNNING-only:
  processes (own user, name/pid/CPU %/RSS; no arguments), network interface
  byte counters (+ Linux TCP connection counts per own process, no addresses),
  GPU (NVIDIA / Linux amdgpu), location (opt-in; Windows service or Linux
  GeoClue demo client; macOS unsupported). Each reports OK / UNSUPPORTED /
  DENIED / FAILED with source and units. Not collected: payloads, keystrokes,
  clipboard, passwords, repository contents.
- Upload to a new `observations` table (migration `0004`, NOT applied). Until
  it exists, sessions with observations stay "partial" and are kept.
- Screenshots: Wayland reports unsupported; single-colour frames are rejected.
- Fixed: Linux memory use counted reclaimable cache as used (MemFree instead
  of MemAvailable).
- Packaging: `java scripts/Package.java` builds a jpackage app image with a
  bundled runtime on Linux, macOS or Windows (JavaFX classifier by OS profile).
- `0004` also narrows 0002/0003: sessions must match the caller's workspace and
  tenant; screenshots must belong to the caller's own session.
Verification: `mvn -B test` → 132 run, 0 failures. Packaged Linux x86_64 demo
(bundled runtime, no JAVA_HOME, Xvfb, real keyring, MOCK server). Migrations
0001-0004 applied to a LOCAL PostgreSQL 18 with stub auth/storage schemas:
cross-user reads empty, forged writes denied; without 0004 the cross-tenant
session and cross-session screenshot inserts succeeded. This is not proof
about the deployed project. systemd unit passes `systemd-analyze verify`.

---

# docs/history/status.md — Phase 1 CLOSED 2026-11-30: IMPLEMENTATION COMPLETE — LIVE INTEGRATION VERIFICATION PENDING

No live Supabase writes were made; no live success is claimed. Mocked tests
are not proof of deployed RLS or Storage policies.

## Final verification (this closing pass)
- Command: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` +
  `export PATH="$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin:$PATH"`
  then `mvn test` → **76 run, 0 failures, 0 errors** (BUILD SUCCESS, ~10 s):
  7 AgentService · 9 Config · 6 AuthFlow · 6 Upload · 9 UploadC ·
  14 Collector · 5 EvidenceStore · 16 MilestoneD · 4 CloseMessages.
  Prior suites untouched, all green.
- Package: `mvn -q -DskipTests package` then `sh scripts/dist.sh` →
  `dist/xyz-agent-0.1.0-phase1-linux-x86_64/` (`bin/xyz`, `bin/xyz-ui`,
  `lib/xyz-agent.jar` + 3 JavaFX Linux jars, `conf/`, `README.txt`).
  Launchers verified from outside the repo (`/tmp`, `XYZ_HOME` set):
  CLI status/clock-in/upload-failure/recover/lock-refusal; UI under Xvfb
  with recovery warning, 0 exceptions.
- Tested environment: Kali GNU/Linux Rolling, XFCE/X11, JDK 21.0.11-ea
  (`/usr/lib/jvm/java-21-openjdk-amd64`; the default `java` 25 is a JRE
  without `javac` — build requires `JAVA_HOME` set), Maven 3.10.0 (wrapper
  cache), JavaFX 21.0.8 Linux, JUnit 5.11.4/5.13.4/6.0.3 (jupiter).
- Distribution requirements: Linux x86_64, installed Java 21+ JRE
  (launchers refuse older), X11 display for the UI. NOT self-contained
  (needs system Java); no installer/service/signing (later work).
- Secret sweep: clean — no service-role keys, tokens, private keys, or
  OAuth secrets in the tree (real publishable keys used only in /tmp).

## Foreground/UI-hosted collector limitation (preserved, by design)
No background daemon exists and none was added. Collection is hosted by a
`CollectorEngine` (single-thread, in-process): `xyz collect` runs one in the
foreground holding an exclusive `collector.lock` (a second refuses with the
owner pid); the UI hosts its own engine while open and becomes an observer
when the lock is held. Closing the window stops UI-hosted collection (Cancel
restarts it); only a separately running `xyz collect` continues; stopping it
stops collection. Heartbeat is a liveness hint, never proof. Unfinished
sessions resume recording only after explicit acknowledgement
(`xyz recover` / UI button); gaps are explicitly not coverage. Independent
background execution is Phase 2.

## Unapplied migrations (all in supabase/migrations/, none applied)
- `0001_phase1_min_tables.sql` — tenants, workspaces, employees, memberships,
  devices, work_sessions, session_events, telemetry_samples, screenshots.
- `0002_phase1_rls.sql` — session/event RLS + least-privilege grants.
- `0003_phase1_evidence.sql` — telemetry/screenshot RLS + screenshot binding
  columns + private `evidence` bucket + owner-folder storage policies.
Apply in numeric order via an authorized migration run (or SQL editor);
`0002` alone breaks evidence uploads, `0001` alone breaks all uploads.

## Remaining Supabase human setup (in order; needs project access)
1. Authentication > Providers: enable GitHub (OAuth app client ID/secret);
   email stays pending.
2. Authentication > URL Configuration: add redirect
   `http://127.0.0.1:43721/callback` (must match `auth.redirect-port`).
3. Apply migrations `0001` → `0002` → `0003` in order.
4. Sign the test user up/in; copy the real Auth user UUID.
5. Seed one tenant + workspace (`code='TEST-WS'`) + employee
   (`auth_user_id` = that UUID) + workspace membership. RLS and storage
   policies key off this UUID.
6. Local `~/.xyz-agent/xyz.properties`: project URL + publishable/anon key
   (placeholders only in the repo sample; never commit the real file).

## Live acceptance checks still pending (Phase 1, not Phase 2)
With setup above authorized and complete:
1. Real login: `xyz login` completes the GitHub browser flow; `status`
   shows the provisioned identity + membership.
2. Session/event upload: clock in/out → `xyz upload` writes one
   `work_sessions` row + lifecycle `session_events` rows.
3. Telemetry upload: `telemetry_samples` rows with explicit units
   (cpu_pct 0–100, byte counts), nulls where unavailable.
4. Screenshot upload + authorized retrieval: `screenshots` metadata rows +
   `evidence/<uid>/<sid>/*.jpg` objects; `xyz fetch-shot <id>` returns
   sha256-verified bytes.
5. Retry without duplication: second `xyz upload` reports nothing pending;
   row/object counts unchanged (stable IDs/paths).
6. Cross-user access rejection: a second test identity gets 403/empty for
   the first user's rows and objects.

## Known defects / limits (carried, unchanged in scope)
- Collection needs a running `xyz collect` or open UI; nothing survives
  reboot or window close by itself (Phase 2).
- Token storage 0600-not-keyring; memory-only default (Phase 2: keyring).
- `shots-index.jsonl` append-only; evidence cap bounds bytes, not sample
  lines (upload clears per session).
- Linux x86_64 JavaFX only; heartbeat is hint-only.
- Telemetry associates via session join (by design, no per-row tenant columns).
