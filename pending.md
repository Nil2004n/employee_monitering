# Pending backend work

**Update 2026-12-27:** sections 7 (dashboard aggregates, `completed_at`) and 8 (cross-workspace tasks and members lists with search and paging) are now BUILT in `20261222000000_dashboard_overview.sql` (APPLIED to the hosted project 2026-12-27); see `supabase/DASHBOARD_CONTRACT.md`. Still open from section 8: a cross-workspace live view for managers.

**Update 2026-12-24:** items 1 (notifications), 2 (messages, per workspace only), 5 (global search) and 6 (display name; no avatar picture) are now BUILT locally, with migrations `20261216`..`20261221` APPLIED to the hosted project on 2026-12-23. See `supabase/NOTIFICATIONS_CONTRACT.md`, `MESSAGES_CONTRACT.md`, `ACCOUNT_SEARCH_CONTRACT.md`. The sections below keep the original wording for history; what remains of them: cross-workspace messages (undecided), email notifications, an invitation link target in notifications, avatar uploads, search over comments or attachments (do not exist yet). Items 3, 4, 7, 8 and 9 are unchanged.

The portal now follows the dashboard mockup (`ui.jpg`): sidebar frame, Dashboard, and cross-workspace Task, Member and Activity Monitoring pages.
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
- Serve the signed installer (or links per OS) from storage or a release URL, with a version and checksum. The agent is currently built locally (`installation.md`); Windows is experimental and there is no signed installer.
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
