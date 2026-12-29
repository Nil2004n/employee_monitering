# Hosted API check, 2026-12-27 (after migration `20261222000000_dashboard_overview.sql`)

All six migrations `20261216`..`20261222` are on the hosted project. This records what was called, what came back and what was desired. No credentials were used beyond the project's public (publishable) key. No account's password or token was needed or read; emails were kept out of the output.

## 1. Over HTTP with only the public key (no sign-in): 85 endpoints, 85 as desired
Every `/rest/v1/rpc/<function>` the portal can call, with valid argument names and dummy values.
* Desired: every function refuses an unauthenticated caller with HTTP 401 and SQLSTATE `42501` ("permission denied for function ..."), except the two public portfolio reads, which answer HTTP 200.
* Got: 83 x 401/42501; `public_portfolio_list` 200 (`[]`); `public_portfolio_entry` 200 (`null`). Nothing else answered.
* Internal helpers (`notif_push`, `msg_participant`, `task_spans`, `tasks_completed_at`) and an unknown function: HTTP 404 (not exposed). `my_live_workspaces`: 401 permission denied.
* Tables (`tasks`, `task_assignees`, `task_events`, `notifications`, `conversations`, `conversation_members`, `messages`, `employees`, `workspaces`, `workspace_members`, `work_sessions`, `announcements`): `GET` gave 401/42501 for every one.
* Infrastructure: `/rest/v1/` root 401 ("secret key required"), `/auth/v1/health` 200, `/auth/v1/settings` 200, a wrong password at `/auth/v1/token` 400 `invalid_credentials`, `/auth/v1/user` with no token 401, an anonymous storage listing 200 `[]`.

## 2. As signed-in roles, inside one transaction that was rolled back: 156 checks, all as desired (after correcting 5 expectations of mine)
Roles simulated with the project's own claims mechanism: an Owner (2 workspaces), a Collaborator of one of them, a Collaborator elsewhere, and an account with no workspace. Tasks, a review, notifications and a message were created through the real functions and compared with the expected values. Afterwards the tables held what they held before (0 tasks, 0 notifications, 0 messages, no display names).
* **Existing endpoints** (hub, workspace, monitoring, portfolio, tasks): shapes and counts as expected; the Owner without monitoring grants was refused exactly where the access rule says.
* **New endpoints:**
  * `profile_*`: name set, trimmed, shown through `profile_names`.
  * `search_all`: one person row per workspace (two for the Owner, who is in two).
  * `dash_overview`: counts 0 before tasks, then 2/2/2 for the Collaborator (total/open/todo) and 1 completed this month after the review. Its tracked time equals `mon_timesheet` for the month and for the 180 days.
  * `task_list_all`: scopes, search in title and instructions, sort by priority, total count.
  * `people_all`: 4 for the Owner, 3 for the Collaborator, equal to `hub_people`.
  * `task_create/set_status/submit/review/activity`: the whole flow, `completed_at` set on completion and cleared when it leaves Completed, a finished task frozen (55000), 6 history events.
  * `notif_*`: 2 assignments and 3 status changes for the assignee, none for the actor; the review produced one notice and the status change it caused was folded in; no feedback text in any payload; mark one, mark all, ids that are not yours mark nothing.
  * `msg_*`: start, resend returns the same conversation, send (trimmed), unread per side, mark read, a third party refused on thread, send and mark-read.
* **Refusals as desired:** a Collaborator cannot create tasks, set statuses, invite, archive, rename, change roles, read the Owner's sessions or the live board; a stranger sees nothing and cannot update a profile or create a workspace; every bad argument (short search, limit 0 or 101, bad scope, sort, status, 81-character name, months 0 or 13) answers 22023; internal functions and the six new tables answer 42501.

## Findings
* A conversation (2 members, no messages) existed on the hosted project that this check did not create: someone used Messages in the live portal after the migrations. It was left untouched.
* Five of my own expectations were wrong, not the database: `mon_workspace_context` returns a table (not JSON); one person appears once per workspace in `search_all` and `people_all`; the Owner's conversation list also holds that earlier conversation; and a stable function does not see a change made earlier in the same statement (so "unread after mark-read" must be a separate statement, as the portal does).
* Not checked: calls with a real user's token through HTTP (needs a login), Storage downloads, the extension's upload path, and the browser pages against hosted data.
