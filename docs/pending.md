# Pending work

This is the to-do list for the next developer. Before starting an item read `docs/ARCHITECTURE.md`, `docs/DEVELOPMENT.md` (section 5, the feature checklist) and `docs/api/api_doc.md` (what already exists); when an item is done, delete it here and document it in `docs/api/api_doc.md` and the matching `supabase/*_CONTRACT.md`.

**Update 2026-12-28: gap analysis against the new mockups in `ui/`** (12 images: Dashboard, Task Management, Create Task x5, Edit Task, and `Time track.png`, an overview board of the Owner/Admin flows).
Sections A to F below are the current to-do list, in suggested build order. The older numbered sections 1 to 9 further down are kept for history; their status is in the update notes just under this block.
`ui/` has no desktop-tool designs, so section F lists only what the web screens imply for the agent. Screens that were legible only as thumbnails in `Time track.png` (the Collaborator view of Activity Monitoring, the delete-screenshot modal) are marked "verify".

Already built since the first mockup: notifications, messages (per workspace), global search, display name (no picture), `dash_overview`, `task_list_all`, `people_all`, task `completed_at`.
Still "Coming soon" pages: Invitations, Download Tracker, Help & feedback.

Convention: each item says what is missing in the database (**DB**) and in the portal (**UI**). As before, prepare the migration, add tests, and do not apply it to the hosted project without approval.

**Update 2026-12-28 (second pass): the screens in `ui/` are now built in the portal as far as the existing backend allows** (see `docs/web/README.md`, "Mockup screens"). Dashboard, Tasks (table, Create task, Edit task drawer, filter drawer), Activity Monitoring (team page, member page with five tabs) and the shared pieces (avatars, tooltips, drawers, dialogs, date-range pill) exist and are tested. What remains is only what each screen **shows but cannot do yet**, because the database has no function for it. Each of these is visible in the portal as a disabled control or a "not available yet" note, never as fake data:

| On screen | Why it is inert | Section |
|---|---|---|
| "Created by" column (shows "—"), the "Created by" filter | the database now returns the creator (`created_by_*`); the column and filter are not wired yet | A |
| Priority dropdown, due date and title edits, "Edit task" fields other than status, "Remove" assignee, "Delete task" | the database now has `task_update`, `task_delete`, `task_assignee_add/remove`; the controls are not wired yet | A |
| Draft tab and "Save as draft" | the database now has drafts (`task_draft_*`); the tab and button are not wired yet | A |
| Task number (a short `TSK-xxxx` reference taken from the task id is shown instead) | the database now numbers tasks per workspace (`task_number`); the portal still shows the short id | A |
| Invite from a task: the invitation is created and its one-time link is shown, but the person is not attached to the task | invitations are not linked to tasks | B |
| Rich-text buttons (bold, italic, link, @mention), attachments, upload image | plain text only; no storage/attachments table | F |
| Idle, Active and Flagged splits (legend entries are dimmed; "–" in the totals) | not aggregated per day or per task | D, E |
| Time per task per day, category tags on apps and sites, delete screenshot, exclude flagged time | no per-day task roll-up, no category table, no delete or exclude RPC | D |
| "Now: N on now" on workspace pulse cards for Collaborators | live board is Owner/Admin only (privacy decision, see E) | E |
| Facet counts in the filter drawers are computed in the browser over at most 500 tasks | no facet RPC | C |

## A. Tasks: edit, delete, comments, numbers, drafts (database BUILT 2026-12-29; the portal screens are next)
**Database: done** in `supabase/migrations/20261229000000_task_management.sql` (contract: `docs/supabase/contracts/TASK_MANAGEMENT_CONTRACT.md`; functions: `docs/api/api_doc.md` section 6). Built: `task_update` (title, instructions, deadline or due date, priority, estimate), `task_delete` (only a task nobody has worked on), per-workspace task numbers (`TSK-0001`), drafts (`task_draft_*`, a separate table), comments (`task_comment_add/list`), `task_assignee_add/remove`, creator and number in `task_list` / `task_list_all` / `task_detail`, `task_create` with a starting status and a due date, job title (`profile_set_job_title`, returned by `profile_get` and `profile_names`).
Decisions taken: numbers are per workspace; title and instructions are fixed once work has been handed in; delete is refused when there is a submission or tracked time; an accepted task is final; comments are visible to everyone who sees the task.
Hosted status of this migration: see `docs/supabase/DATABASE.md`.
- **UI, still to do (wrappers already exist in `web/api.js`: `tasks.update`, `remove`, `addAssignee`, `removeAssignee`, `comments`, `comment`, `draftSave`, `drafts`, `draftDelete`, `draftPublish`, `account.setJobTitle`).** Wire the Edit task drawer (all fields, Remove assignee, Delete with confirmation), the row menu (Edit / Delete), the Tasks / Draft tabs and "Save as draft", the "Created by" column and filter (`created_by_*` is now returned), `TSK-0024` numbers in tables and the drawer, a comments panel on the task page, priority dropdown in tables, job title under each member, and the create-task status and date fields. Then remove the matching rows from the "second pass" table at the top of this file.
- **Not built (decide first):** editing or deleting a comment, comment search, @mentions (notifications for them), attachments (section F).

## B. Invitations tied to tasks, and the Invitations page
- **DB, task-linked invites.** The mockup invites a person from inside a task ("Invite member", workspace locked "from your task") and shows them as a pending assignee until they accept ("Task access will be granted after the invitation is accepted"). Add a `pending_task_assignments` link (invitation, task) that is turned into a real `task_assignees` row when the invitation is accepted, and removed when it is revoked.
- **DB, invitations list** for the signed-in email: `ws_my_invitations()`, id-based `ws_invite_accept_id(id)` and `ws_invite_decline(id)`. The token must never be listed.
- **DB, task view of pending invites.** Return pending invitees with the task: email, sent date, status, for the "3 assigned, 2 joined" tooltip, plus Resend and Cancel (`ws_invite_resend` and `ws_invite_revoke` exist).
- **UI.** `#/invitations` page (replaces the Coming soon page), the "Invited" row in the dashboard workspace list, the pending avatar and tooltip in task tables, "Pending invitations" in the edit drawer, and the nested Invite-member modal (email, workspace role with its explanation, Send invitation).

## C. Filters and facet counts (shared by Dashboard, Tasks and Activity Monitoring)
- **DB.** A facet RPC returning counts for the current filter: per workspace (with the caller's role), per status (with an "Open only" shortcut), per priority, due-date presets (Any time / Overdue / Due this week / Next 30 days / No due date), and per person (created by, assignees, with the workspaces they share with the caller). `task_list_all` needs multi-value filters for workspace, status, priority, creator and assignee, a due preset, a date range and an "Assigned to me" switch.
- **UI.** The right-hand filter drawer with Clear and Apply, a red dot on the Filter button when filters are active, the search-people picker with counts, and the "Assigned to me" toggle.
- Activity Monitoring has its own drawer (workspace, task, people) with "Show N members".

## D. Activity Monitoring (largest piece)
**Team page**
- **DB.** One cross-workspace aggregate per member and range: tracked, active, idle, flagged and break time, tasks worked on (a task shared by several people counted once), per-task hours (for the tooltip), workspaces and roles. Today there is `mon_live_board` per workspace and the team page per workspace; `mon_timesheet` has only work / break / interruption.
- **DB, day split.** Active vs idle is in `activity_windows` (per minute) and flagged is in findings; neither is combined per day, and idle is not tied to a task. Needed for the dashboard's "Working hours" chart too (see E).
- **UI.** Date range and search (members or tasks), three cards (Total Tracked Hours with an active/idle/flagged bar; Tasks Worked On; Flagged Time), the stacked "Team activity" bar per member with a hover breakdown, and the team table (job title, workspace avatars and role tooltip, tasks, tracked, View details, sort, paging). Collaborators see only their own time (verify).

**Member detail** (`Overview / Activity / Screenshots / Websites & Apps / System Usage`)
- **Overview, DB.** A per-day timeline of active / idle / flagged / break blocks with clock-in and clock-out markers, "Off 45m" gaps and "Not tracking" spans; per-day totals; the day > workspace > task table (sessions, tracked, active, idle, flagged). Interruptions and gaps exist per session; the per-task and per-day roll-ups do not.
- **Flagged time, DB.** The tooltip says "Counted in tracked time; admin can exclude". Add an exclusion table (finding or interval, who excluded, when, reason), an RPC for Owner/Admin to exclude and restore, and make tracked-time totals honour it. Everything that shows tracked time (timesheets, dashboard, task time) must agree.
- **Screenshots, DB.** `delete_screenshot(id)` for Owner/Admin and the person, which removes the row and the storage object and records who did it; a "Delete this screenshot?" confirmation (verify the exact wording and who may delete). Captions need the app or site, task and workspace per screenshot. The mockup says "captured every 4 min"; the agent default is one per 30 minutes (a product decision, see F).
- **Websites & Apps, DB.** Per-day top apps and sites with duration and a category tag: Productive / Neutral / Uncategorized / Flagged. `mon_activity` returns apps and domains but there is no category table and no admin screen to set categories per workspace.
- **System usage, DB.** CPU and RAM charts with a device card (model, OS, RAM). `mon_telemetry` and `mon_devices` exist; check multi-day ranges (hourly buckets for 1 to 2 days, then daily) and peak/average figures per range.
- **UI.** All five tabs, the date range and filter drawer, expandable days, "Collapse all", status dropdown in the workspace/task table.

## E. Dashboard additions
- **Date range** driving the whole page (the first build uses fixed 30/90-day selects).
- **Six cards:** Workspaces, Task created, Assigned to others, Assigned to me, Completed, Tracked Hours. `dash_overview` needs "created by me" and "assigned to others" counts and a custom range.
- **Working hours chart:** one stacked bar per day (Active, Flagged, Idle, Break), with today marked live. Depends on the per-day split in D.
- **Task table:** Created by, avatar stacks with a members tooltip, inline Priority and Status, row menu, complete circle. Depends on A and C.
- **Workspace pulse cards:** your hours, workspace tasks done, "Next due" (with overdue in red) and "Now: N on now, M tracking". The last needs per-workspace live counts. `mon_live_board` is Admin-only today, so showing "on now" to Collaborators is a privacy decision to make first (it could be counts only, never names).

## F. Cross-cutting items
- **Avatars and images.** Only initial tiles exist. Profile pictures and the workspace "Upload image" need a storage bucket, size and type limits, and a CSP change (images are allowed from `'self'` and `data:` only, and a test asserts that a foreign image is blocked).
- **Workspace colour palette.** The mockup has 8 colours and the hint "Black, Green and Amber are used by your other workspaces"; the portal has 7 and no hint. The nested "Create workspace" modal returns to the task being created.
- **Rich-text description** (bold, italic, lists, link, @mention). The database stores plain text of at most 5000 characters. Choose a safe stored format (a small Markdown subset, rendered as text nodes, is consistent with the CSP and the no-innerHTML rule). @mentions should create notifications.
- **Attachments.** Table `task_attachments` (task, uploader, name, size, content type, storage path), bucket, RLS, 25 MB limit, download and delete, and an allowed-type policy. Also decide scanning. Search over attachment names is optional.
- **Job title** on the profile, shown in member lists, task assignees and the team table.
- **Download Tracker, Help & feedback.** Unchanged from sections 4 and 9 below: signed installer or release links with version and checksum, and a feedback table.
- **Tool (desktop agent), implied by the web screens.** (1) Screenshot cadence: 4 min in the mockup versus 30 min now. (2) Flagged intervals tied to a site and a task, and an "uncategorized site" signal. (3) Idle and active time attributed to the running task: task start/stop events are not joined to `activity_windows`. (4) A live "today" feed for the person's own chart. No desktop-window mockup exists in `ui/`; ask for one before changing the Java window.

## G. Organisations, subscriptions and billing (planned 2026-12-28; nothing built yet)
Source: the reviewed plan. **Development rule: build everything, enforce nothing.** No seat, plan or payment restriction is applied until you approve switching it on.

### G1. Capacity and tenancy (do first)
- Decision: keep the one shared database (every table already has `tenant_id`, RLS and security-definer RPCs; an account belongs to one organisation). No per-tenant databases. Later escape hatch: an enterprise tier on its own Supabase project with the same code.
- Capacity is unmeasured and the hosted plan is unknown. The load is agents uploading per-minute activity windows, telemetry and screenshots, plus portal reads, not logins.
- Load test with synthetic agents (100, 500, 2,000 concurrent) on a staging project: p95 latency, DB CPU, connections, storage growth.
- Likely first limits: connections (use the pooler), evidence table size (monthly partitions, retention), screenshot storage egress.
- Deliverable: a capacity note (users per plan tier) and the index, retention and batching changes the test calls for.

### G2. Data
- `plans` (individual, team, organisation, enterprise): seat limit, workspace limit, feature flags (screenshots, app and site tracking, retention days), price placeholder.
- `subscriptions`: one per tenant: plan, seats purchased, status (trialing, active, past_due, suspended, cancelled), period dates, billing contact. An individual is a tenant with one seat.
- `seat_assignments`: which employee holds a seat, who assigned it, when. The seat count is enforced in the database, never in the browser.
- `organisation_keys`: long random code per tenant, hashed at rest, rotatable, revocable, optional expiry.
- `billing_events` (idempotent, provider-neutral) and an audit log of every plan, seat and key change.
- `platform_settings` with one switch `billing_enforcement`, default off.

### G3. Organisation page and the join paths
- Organisation page like a GitHub organisation: Members, Workspaces, Billing, Settings; org roles Owner, Admin, Member. Workspaces keep Owner, Admin, Collaborator.
- Organisation key: joins the organisation and takes one seat (portal and desktop agent). Workspace class code (exists): joins one workspace as Collaborator.
- Default path for most employees is one code: a new account enters only the class code; one shared database function checks the organisation is active and has a free seat, then gives the seat and the workspace membership together. No free seat: "No seats available. Ask your organisation owner."
- Two-code path stays for Admins or people not yet placed in a workspace: key first, class code later.
- Email invitations use the same function: accepting joins the organisation, takes a seat, adds the workspace role. The clock-in code is unchanged and grants no access.
- Removing a seat removes that person's workspace memberships at once; history stays under retention rules. An account still belongs to one organisation (several is a later decision).

### G4. Enforcement, written but switched off
- While `billing_enforcement` is off the entitlement function always answers "allowed". Seat usage is still recorded and shown, so the Billing page and super-admin display real numbers.
- The real refusal logic (no seats, suspended, past due, feature not in plan) is written in full but kept commented in the migrations, marked `ENFORCEMENT-OFF`, so enabling it is a reviewed change.
- When on: checks sit in the existing RPCs (join by key or class code, invite, clock-in, screenshot upload, workspace creation). Suspended or past-due tenants keep read access and export, new tracking is refused with a clear message, after a grace period. The agent fetches its entitlement at login.
- Tests cover both modes. Turning enforcement on in the hosted project needs your explicit approval.

### G5. Portal Billing page
- Owner-only: plan, seats used and available, change seats, view and rotate the key, invoices list, payment method area "not connected yet". Employees see only "your seat is provided by <organisation>".

### G6. Super-admin site (separate app)
- Own origin, own login, platform-staff role in its own table, MFA, every action audited.
- Tenants, plans, seats, status, usage and revenue summaries; extend trials, suspend, reactivate, issue credits.
- Billing and usage metadata only: employee screenshots and activity stay unreadable to staff by policy and RLS.

### G7. Payment gateway (placeholder)
- Provider-neutral interface (create customer, create checkout, change seats, cancel, parse webhook) with a stub adapter that runs locally and can simulate success and failure.
- The real adapter and webhook endpoint are written as commented code with TODO markers; nothing live is called. Webhooks update subscriptions through idempotent `billing_events`.

### G8. Phases and open questions
- Phases: 1 load test and capacity note; 2 schema, RLS, entitlement function with isolation tests; 3 organisation key, seat assignment, agent changes; 4 Organisation and Billing pages; 5 super-admin app; 6 gateway adapter (commented). Each migration is prepared, tested and not applied without approval.
- Open: prices, tiers and trial length; whether an individual can later become an organisation; whether non-tracking org Owners and Admins use a seat (suggested: no); mid-month seat purchases prorated now or from the next renewal; which gateway, countries and currencies.

## Suggested build order
(G, organisations and billing, is independent of A to F; its first step is the load test.)
1. **A**, then **B**, then **C**: they unblock the Task screens and the Dashboard table.
2. **D** (Activity Monitoring): the per-day / per-member aggregate first, then Team page, then Member detail tabs.
3. Flag exclusion and screenshot delete (D), then app and site categories.
4. **E** once A, C and D exist.
5. **F** items that need a storage or CSP decision (attachments, images) last, after that decision.

---
# Earlier items (history)

**Update 2026-12-27:** sections 7 (dashboard aggregates, `completed_at`) and 8 (cross-workspace tasks and members lists with search and paging) are now BUILT in `20261222000000_dashboard_overview.sql` (APPLIED to the hosted project 2026-12-27); see `docs/supabase/contracts/DASHBOARD_CONTRACT.md`. Still open from section 8: a cross-workspace live view for managers.

**Update 2026-12-24:** items 1 (notifications), 2 (messages, per workspace only), 5 (global search) and 6 (display name; no avatar picture) are now BUILT locally, with migrations `20261216`..`20261221` APPLIED to the hosted project on 2026-12-23. See `docs/supabase/contracts/NOTIFICATIONS_CONTRACT.md`, `docs/supabase/contracts/MESSAGES_CONTRACT.md`, `docs/supabase/contracts/ACCOUNT_SEARCH_CONTRACT.md`. The sections below keep the original wording for history; what remains of them: cross-workspace messages (undecided), email notifications, an invitation link target in notifications, avatar uploads, search over comments or attachments (do not exist yet). Items 3, 4, 7, 8 and 9 are unchanged.

The portal now follows the dashboard mockup (`ui/dashboard-original.jpg`): sidebar frame, Dashboard, and cross-workspace Task, Member and Activity Monitoring pages.
Everything below is something the mockup shows that the **database does not support yet**. The portal shows these as "Coming soon" pages or approximates them
in the browser. Nothing here has a migration yet. When one is built, follow the rule used so far: prepare the migration, add tests, do not apply it without approval.

Status key: **Soon page** = the sidebar item opens a "Coming soon" page; **Approximated** = the page works today from existing data, but not exactly.

## 1. Notifications — Soon page (`#/notifications`)
- Table `notifications` (recipient employee, workspace, kind, payload, `created_at`, `read_at`), and RPCs `notif_list(limit, before)`, `notif_unread_count()`, `notif_mark_read(ids)`, `notif_mark_all_read()`.
- Producers: task assigned, status changed, submission reviewed (accepted / changes requested), invitation received, announcement posted. Easiest as triggers on the existing `task_events` / invitation / announcement tables.
- UI to add: the unread badge on the sidebar item (the mockup shows "3"), the list page, mark-read.

## 2. Messages — Soon page (`#/messages`)
- Tables for conversations, members and messages (direct and per workspace); RLS so only participants read. RPCs to list conversations, page messages, send, mark read.
- Decide first: direct messages across workspaces, or per workspace only. A person's workspaces can belong to different organisations (see the join-by-code rule), so cross-workspace DMs need a policy.
- Realtime delivery needs a Supabase Realtime channel or polling.

## 3. Invitations list — Soon page (`#/invitations`)
- Today an invitation is only reachable through its token link (`ws_invite_lookup` / `ws_invite_accept`). Add `ws_my_invitations()` returning pending invitations addressed to the signed-in email (workspace name, role, inviter, expiry), and `ws_invite_decline(id)`.
- Accepting from the list needs an id-based accept (the token is deliberately never shown to the invitee in a list).
- With this, the dashboard's "My Workspaces" card can also show an "Invited · pending" row, as in the mockup.

## 4. Download Tracker — Soon page (`#/download`)
- Serve the signed installer (or links per OS) from storage or a release URL, with a version and checksum. The agent is currently built locally (`docs/agent/installation.md`); Windows is experimental and there is no signed installer.
- Optional: list the person's registered devices (`mon_devices` exists per workspace and employee) and their last-seen time.

## 5. Global search — Soon page (`#/search`, the sidebar search box)
- One RPC `search_all(q, limit)` over the caller's workspaces: workspaces, tasks (title), people (email). It must reuse the existing visibility rules (Collaborators see only their own tasks).
- Per-workspace task search already exists (`task_list` with `p_search`).

## 6. Profile display name and avatar
- The greeting and the account button take the name from the email address (`nilotpal.guha@…` becomes "Nilotpal Guha"). Add `display_name` (and optionally `avatar_url`) to the person's profile, with an RPC to read and update it, and use it everywhere an email is shown today.

## 7. Dashboard aggregates — Approximated
The Dashboard combines per-workspace calls in the browser: for each workspace, `mon_workspace_context`, `task_list` (the person's 100 most recent tasks) and `mon_timesheet` (three 60-day calls). That is correct but chatty, and limited in these ways:
- **Completion date.** There is no `completed_at` on a task. "Completed this month" and the chart's "Tasks completed" use `updated_at` of completed tasks, which is final once a task is accepted but is not recorded as such. Add `tasks.completed_at` (set where `status` becomes `completed`; backfill from `task_events`).
- **Task limit.** Counts cover only the 100 most recent tasks per workspace.
- **History limit.** Hours cover the last 180 days. `mon_timesheet` accepts at most 62 days per call.
- **Suggested RPC:** `dash_overview(p_months int)` returning, per workspace, role, task counts by status, overdue and due-today counts, tasks created and completed per month, and tracked work per month, computed in SQL for the caller only. The dashboard would then make one call.
- "Tracked Hours" compares the last 30 days with the 30 days before. The mockup says "vs last week"; either is a one-line change once the RPC exists.

## 8. Cross-workspace task and activity lists — Approximated
- `#/tasks` (Task) lists only tasks the person is assigned to, built from one `task_list` call per workspace. An Owner or Admin cannot yet see "all tasks I manage across workspaces" in one place. Needs the RPC above or `task_list_all(...)` with paging and filters.
- `#/activity` (Activity Monitoring) shows the person's own tracked time and links into each workspace's Sessions, Live and Team pages. A real cross-workspace monitoring view for managers (live status of everyone, findings, ratings) needs an aggregate RPC over `mon_live_board`.
- `#/members` (Member) calls `hub_people` once per workspace. There is no search or paging there; add them with a `people_all` RPC if the lists grow.

## 9. Other mockup details
- **Role label "Invited".** The mockup shows Owner, Admin and Invited. Real roles are Owner, Admin and Collaborator; "Invited" depends on item 3.
- **Status dropdown for everyone.** The mockup shows a status dropdown on every task. By design (and in the database) only an Owner or Admin sets a status by hand; Collaborators move a task by submitting it. The portal shows the dropdown to managers and a plain badge to everyone else. This is a product decision, not missing backend.
- **"+" on My Tasks.** Opens a workspace picker for the workspaces where the person is Owner or Admin (only they can create tasks). A "personal task" with no workspace does not exist.
- **Help & feedback — Soon page (`#/help`).** No help centre or feedback inbox is connected. A `feedback` table plus an RPC would be enough to start.
