# KeyRing API reference

This is the complete reference for the backend that the web portal (`web/`) and the desktop agent (`src/`) talk to.
It is written from the migrations in `supabase/migrations/` and the two clients (`web/api.js`, `src/main/java/com/keyring/auth/SupabaseClient.java`).
If this file and a migration disagree, **the migration wins**; then fix this file.

There is no custom server. The "API" is **Supabase**: Auth (GoTrue), PostgREST over PostgreSQL, and Storage.
Almost all business logic is PostgreSQL functions (`/rest/v1/rpc/<name>`), and the rules (who may read what) live there, never in a client.

Contents: [1 Basics](#1-basics) · [2 Auth](#2-auth) · [3 Errors](#3-errors-and-how-clients-should-read-them) · [4 Roles and access rules](#4-roles-and-access-rules) · [5 Workspaces and people](#5-workspaces-people-and-invitations) · [6 Tasks](#6-tasks) · [7 Dashboard, lists, search, profile](#7-dashboard-cross-workspace-lists-search-profile) · [8 Notifications and messages](#8-notifications-and-messages) · [9 Monitoring reads](#9-monitoring-reads-mon_) · [10 Portfolio](#10-portfolio) · [11 Agent write path](#11-agent-write-path-direct-tables-and-storage) · [12 Not built](#12-not-built-yet) · [13 Adding an endpoint](#13-adding-or-changing-an-endpoint)

---

## 1. Basics

| | |
|---|---|
| Base URL | the project URL, e.g. `https://peicgddznzeumuftieok.supabase.co` (the only origin the portal's CSP allows; `web/supabase.public.js`). Locally, `web/dev/gateway.py` plays the same role on `http://127.0.0.1:<port>` |
| Functions | `POST {base}/rest/v1/rpc/<name>` with a JSON object of named parameters (`p_...`) |
| Headers | `apikey: <publishable key>` always; `Authorization: Bearer <access token>` when signed in; `Content-Type: application/json` |
| Publishable key | `sb_publishable_...`. It identifies the project and is public. It is **never** used as a user's bearer token. **A secret or service-role key must never be in any client or in this repository** |
| Returns | a function declared `returns table (...)` answers a JSON **array** of rows (possibly `[]`); `returns jsonb` answers one JSON object; `returns uuid/int/text` answers a bare JSON scalar; `returns void` answers `null` / empty body |
| Times | `timestamptz` values are ISO-8601 UTC. The portal shows them in **IST (Asia/Kolkata)**; the workspace time zone (`workspaces` settings) decides which *day* a timesheet total belongs to |
| Durations | `*_ms` fields are milliseconds (`bigint`) |
| Ids | all ids are UUIDs. A missing id and an id you may not see are answered **identically** (so ids cannot be probed) |
| Paging | two styles: keyset (`p_before` = the last row's timestamp, newest first) and offset (`p_limit`, `p_offset`, with `total_count` on each row). Limits are per function (below) and refused outside them |
| Text | all user text is plain text, stored verbatim, and must be rendered as text (never as markup) |
| Callers | `authenticated` can call every function below unless the table says otherwise. `anon` can call only `public_portfolio_list` and `public_portfolio_entry` |
| Table access | clients have **no** direct table access to workspaces, tasks, notifications, messages, invitations, codes, etc. (RLS on, no policy). The only direct table writes are the agent's evidence upserts ([section 11](#11-agent-write-path-direct-tables-and-storage)) |

Example (shell):
```sh
curl -s "$URL/rest/v1/rpc/hub_my_workspaces" -H "apikey: $PUBLISHABLE" -H "Authorization: Bearer $ACCESS_TOKEN" \
     -H "Content-Type: application/json" -d '{}'
```

## 2. Auth

Email and password only (no OAuth). Supabase Auth endpoints used:

| Call | Used by | Notes |
|---|---|---|
| `POST /auth/v1/token?grant_type=password` body `{email, password}` | portal, agent | returns `{access_token, refresh_token, expires_in|expires_at, user}` |
| `POST /auth/v1/token?grant_type=refresh_token` body `{refresh_token}` | portal, agent | the portal renews ~30 s (or a quarter of the lifetime) before expiry and retries a 401 once |
| `POST /auth/v1/signup` body `{email, password}` | portal | whether a confirmation email is required is a hosted Auth setting this repo does not change |
| `POST /auth/v1/resend` body `{type:"signup", email}` | portal | "Resend confirmation" |
| the confirmation link (fragment `#access_token=...&refresh_token=...`) | portal | `adoptSession()` in `web/api.js` |

Error codes from Auth arrive as `error_code` (e.g. `email_not_confirmed`); PostgREST errors arrive as `code` (a SQLSTATE).
The portal keeps the session in the tab's `sessionStorage` (closing the tab ends it). The agent keeps it in memory, or encrypted in `$KEYRING_HOME/auth.enc` when `auth.persist-tokens=true`.

An **account** (Supabase `auth.users`) is not yet a person in a workspace. An account becomes an **employee record** (`employees`, in one *tenant* = organisation) when it creates a workspace (`ws_create`), joins by class code (`hub_join`) or accepts an invitation (`ws_invite_accept`). Creating a workspace or joining needs a **confirmed email**.

## 3. Errors and how clients should read them

Every function raises a SQLSTATE and a plain-English message. Branch on the SQLSTATE (`code`), show the `message`.

| SQLSTATE | Meaning | Typical messages | Portal behaviour |
|---|---|---|---|
| `42501` insufficient_privilege (HTTP 401/403) | not signed in, not a member, not allowed, or the thing does not exist (deliberately the same answer) | `sign in first`, `no access to this workspace`, `not permitted`, `only the Owner can ...` | shown as "You do not have access" |
| `22023` invalid_parameter_value (HTTP 400) | the input is out of range or malformed | `limit must be between 1 and 100`, `unknown status`, `enter a valid email address` | shown inline |
| `55000` object_not_in_prerequisite_state | wrong state: stale, already done, read-only | `this task changed since you opened it; reload and try again`, `this workspace is archived: it is read-only until the Owner restores it`, `this invitation is no longer pending` | treated as **409 conflict** |
| `40001` serialization_failure | lost a race (e.g. two submissions) | | treated as 409 |
| `23505` unique_violation | duplicate | | treated as 409 |
| `54000` program_limit_exceeded | rate limit | `you are sending too fast: wait a moment` (messages: 30 per sender per minute) | shown inline |

PostgREST's own HTTP status for `40001`/`55000` varies between versions, so `web/api.js` (`ApiError`) and the local gateway both map `23505`, `40001` and `55000` to **409** and clients must not depend on the raw status.
Network failure is reported by the portal as status 0 ("Cannot reach the service").

## 4. Roles and access rules

Roles are **per workspace** (a person can be Owner of one and Collaborator of another). The database stores three values; the UI uses the friendly names.

| Stored (`role` in rows) | UI name | Count per workspace |
|---|---|---|
| `owner` | Owner | exactly one |
| `manager` | Admin | any |
| `employee` | Collaborator | any |

Summary (full matrix: `docs/web/overview.md` "Workspace roles", `docs/supabase/contracts/WORKSPACE_ADMIN.md`):
- **Owner**: everything in the workspace, incl. roles, settings, archive/delete, transfer ownership, granting monitoring access.
- **Admin**: tasks, reviews, announcements, class code, invite/remove Collaborators, name and time zone. Cannot touch Admins, the Owner, or grant monitoring.
- **Collaborator**: own tasks, own records; sees the Owner, the Admins and themself in People.
- **Monitoring access is separate from administration.** Owners and Admins read other people's sessions, screenshots, telemetry, activity and ratings **only if the Owner granted `monitoring`** (`ws_set_monitoring`); Collaborators never read other people. For workspaces that predate this switch, the old rule (Owner/Admin read) still applies until set explicitly.
- A membership counts only when the employee's tenant equals the workspace's tenant. A workspace in another organisation is never visible.
- **Archived** workspaces are read-only (writes raise `55000`). **Deleted** workspaces are invisible and restorable by the Owner for 30 days.

"Visibility rule" below means: Owner/Admin see every task/person of the workspaces they manage; anyone else sees only their own tasks and the Owner, Admins and themself.

---

## 5. Workspaces, people and invitations

### Workspaces

| Function | Who | Returns / does |
|---|---|---|
| `hub_my_workspaces()` | signed in | table `(workspace_id, name, clock_in_code, role, joined_at, description, icon, color, target_date, archived_at)` for the caller's live workspaces. `clock_in_code` is what the agent's `clock-in` uses; it grants nothing by itself |
| `ws_create(p_name, p_slug, p_description?, p_icon?, p_color?, p_target_date?)` -> uuid | confirmed email | one transaction: new tenant (if the account has none), employee record, workspace, Owner membership. Name 1-80 chars; identifier 3-40 lowercase letters/digits/hyphens. Fails if the account has several employee records |
| `ws_settings(p_workspace)` -> jsonb | member | `name, identifier, timezone, can_edit, description, icon, color, target_date, archived_at, is_owner` |
| `ws_settings_update(p_workspace, p_name, p_timezone)` | Owner, Admin | name 1-80; time zone must be a known IANA name |
| `ws_profile_update(p_workspace, p_description, p_icon, p_color, p_target_date)` | Owner, Admin | the workspace "face" shown on cards |
| `ws_my_permissions(p_workspace)` -> jsonb | member | `role, employee_id, can_manage_members, owner, can_invite_admin, can_invite_collaborator, can_set_roles, can_transfer_ownership, can_edit_settings, can_grant_monitoring, can_monitor, can_leave` - **for drawing the UI only; every action is re-checked** |
| `ws_archive(p_workspace)` / `ws_unarchive(p_workspace)` | Owner | archived = read-only, still listed |
| `ws_delete(p_workspace, p_confirm)` | Owner | must be archived first; `p_confirm` = the workspace identifier typed exactly. Soft delete; restorable 30 days |
| `ws_restore(p_workspace)` | Owner | within 30 days |
| `ws_deleted_list()` | signed in | table `(workspace_id, name, identifier, deleted_at, restorable_until, restorable)` for workspaces the caller owns |
| `ws_transfer_ownership(p_workspace, p_to, p_confirm)` | Owner | `p_to` = another member's employee id; `p_confirm` = identifier typed exactly; former Owner becomes Admin; atomic |
| `ws_set_monitoring(p_workspace, p_employee, p_enabled)` | Owner | grants/withdraws monitoring access for an Owner/Admin (also for themself). Collaborators never read others |

### Members and class code

| Function | Who | Returns / does |
|---|---|---|
| `hub_people(p_workspace)` | member | table `(employee_id, email, role, joined_at, is_me)` under the visibility rule |
| `ws_members(p_workspace)` | Owner, Admin | table `(employee_id, email, role, joined_at, is_me, monitoring, can_set_role, can_remove, can_receive_ownership)` - full member list with per-row capabilities |
| `hub_set_role(p_workspace, p_employee, p_role)` | Owner | `p_role` is `admin` or `collaborator` (stored `manager`/`employee`). Ownership moves only through `ws_transfer_ownership` |
| `hub_remove_member(p_workspace, p_employee)` | Owner (any but Owner); Admin (Collaborators) | the Owner cannot be removed |
| `hub_join_info(p_workspace)` | Owner, Admin | table `(code, enabled)` - the **class code** (join code) state |
| `hub_join_set(p_workspace, p_enabled, p_rotate=false)` -> text | Owner, Admin | turn the class code on/off; `p_rotate` issues a new code (old one stops at once). Returns the code |
| `hub_join(p_code)` -> uuid (workspace id) | confirmed email | joins as **Collaborator**. Refusals are identical for wrong/disabled/rotated codes. Refused if the account already belongs to a different organisation |

Two codes exist and are unrelated: the **clock-in code** (`workspaces.code`, used by the agent, grants nothing) and the **class code** (`workspace_join_codes`, joins a workspace).

### Invitations

| Function | Who | Returns / does |
|---|---|---|
| `ws_invite(p_workspace, p_email, p_role)` -> jsonb | Owner (Admin or Collaborator); Admin (Collaborator only) | `{id, email, role, token, expires_at}`. **The token is returned once**; only its SHA-256 is stored. Link: `#/invite/<token>`. Nothing is emailed by the database. 7-day expiry, one pending invitation per address+workspace, an existing member cannot be invited |
| `ws_invitations(p_workspace)` | Owner, Admin | table `(id, email, role, state, invited_by_email, created_at, expires_at, can_manage)` - never the token |
| `ws_invite_resend(p_invitation)` -> jsonb | Owner (any invitation); Admin (Collaborator invitations only) | issues a fresh token and expiry: `{id, email, role, token, expires_at}` |
| `ws_invite_revoke(p_invitation)` | Owner (any); Admin (Collaborator invitations only) | pending invitations only |
| `ws_invite_lookup(p_token)` -> jsonb | the invited, confirmed account | `{workspace_name, role, email, expires_at}` |
| `ws_invite_accept(p_token)` -> uuid | the invited, confirmed account | joins with the invited role; the account's email must equal the invited address |

Not built: listing the caller's own pending invitations (`ws_my_invitations`) and linking an invitation to a task (`docs/pending.md` section B).

### Announcements

| Function | Who | Does |
|---|---|---|
| `hub_list_announcements(p_workspace)` | member | table `(id, workspace_id, title, body, author_email, created_at, updated_at, can_manage)` |
| `hub_post_announcement(p_workspace, p_title, p_body)` -> uuid | Owner, Admin | title 1-120, body 1-5000. Notifies the other members |
| `hub_update_announcement(p_id, p_title, p_body)` | Owner, Admin | |
| `hub_delete_announcement(p_id)` | Owner, Admin | |

## 6. Tasks

Two parallel state fields, tied together in the database:
- `state` (delivery workflow): `assigned` -> `submitted` -> `accepted`, or `submitted` -> `changes_requested` -> `submitted`. `accepted` is final.
- `status` (board): `todo`, `in_progress`, `in_review`, `on_hold`, `completed`. **Only an Owner/Admin sets it by hand** (`task_set_status`); submitting moves the task to `in_review`; a review moves it to `completed` (accepted) or `in_progress` (changes requested). A task that is `on_hold`, `in_review` or `completed` refuses a submission.

Task rules: title 1-120, instructions/notes 1-5000, feedback <= 5000, plain text. Each task has a per-workspace number (`TSK-0001` style, stored as an integer, never reused). A task cannot be assigned to its own author. Up to 10 assignees. `priority`: `urgent|high|medium|low`; `estimated_hours` > 0, <= 1000, <= 2 decimals. Deadline must be in the future when created and is fixed afterwards. Links: `https://` only, <= 258 chars, <= 5 per revision, never fetched by the server. Submissions and reviews are append-only.

| Function | Who | Returns / does |
|---|---|---|
| `task_create(p_workspace, p_assignee, p_title, p_instructions, p_deadline?, p_priority='medium', p_estimated_hours?, p_more_assignees uuid[]='{}', p_status='todo', p_due_date?)` -> uuid | Owner, Admin | `p_assignee` is the first assignee's employee id; extra assignees in `p_more_assignees`. `p_status`: `todo`, `in_progress` or `on_hold`. `p_due_date`: a calendar date; the deadline becomes 23:59:59 that day in the workspace time zone (give it or `p_deadline`, not both). The task gets its per-workspace number. Errors: `a task is assigned to someone other than its author`, `the assignee is not a member of this workspace`, `the deadline must be in the future`, ... |
| `task_list(p_workspace, p_assignee?, p_state?, p_limit=25, p_before?, p_search?, p_sort='newest', p_offset=0, p_status?)` | member | table `(task_id, title, assignee_id, assignee_email, deadline, state, revision_count, created_at, updated_at, is_assignee, priority, estimated_hours, status, assignees jsonb, workspace_archived, task_number, created_by_email, created_by_name)`. Sorts: `newest, oldest, deadline, priority, title, state`. `p_before` works with `newest` only; every order pages with `p_offset` (0-10000). Search matches title or instructions, <= 100 chars, literal |
| `task_list_all(p_scope='assigned', p_workspace?, p_status?, p_search?, p_sort='deadline', p_limit=25, p_offset=0)` | signed in | across workspaces; `p_scope`: `assigned`, `managed` (Owner/Admin workspaces), `all`. Table `(task_id, workspace_id, workspace_name, workspace_role, workspace_timezone, workspace_archived, title, assignee_id, assignee_email, deadline, state, revision_count, created_at, updated_at, completed_at, is_assignee, priority, estimated_hours, status, assignees jsonb, total_count, task_number, created_by_id, created_by_email, created_by_name)`. `limit` 1-100. Sorts: `deadline, newest, oldest, priority, title, status, workspace`. **Ignores deleted workspaces; shows archived ones marked** |
| `task_detail(p_task)` -> jsonb | assignee, Owner/Admin | `task_id, task_number, created_by_id, created_by_name, comment_count, can_edit, can_edit_text, can_delete, workspace_id, title, instructions, deadline, state, revision_count, priority, estimated_hours, status, assignees[{id,email}], workspace_archived, can_set_status, accepted, created_at, updated_at, timezone, author_email, is_assignee, can_submit, can_review, revisions[{submission_id, revision, note, links, session_id, submitted_at, submitted_by_email, review{decision, feedback, reviewer_email, reviewed_at}}]`. Feedback is visible only to the assignees and managers |
| `task_update(p_task, p_title?, p_instructions?, p_deadline?, p_due_date?, p_clear_deadline=false, p_priority?, p_estimated_hours?, p_clear_estimate=false)` -> jsonb | Owner, Admin | `{changed: [field names]}`. Null = unchanged; nothing changed = no write. Title and instructions are refused (`55000`) once a revision has been handed in; an accepted task is final; archived workspaces are read-only. Writes an `updated` history entry (field names, and from/to for title, priority, deadline, estimate; never the instructions text) and notifies the assignees (`task_updated`) |
| `task_delete(p_task)` | Owner, Admin | only a task with no submission, no tracked time (`TASK_START`) and no portfolio entry (`55000` otherwise). Removes its history, comments and notifications; `task_deletions` records who, which number and title |
| `task_assignee_add(p_task, p_employee)` / `task_assignee_remove(p_task, p_employee)` | Owner, Admin | not the task's author, must be a workspace member, max 10, at least 1 remains; the first assignee is replaced by the longest-standing remaining one if removed; accepted task final. Add uses the existing `assigned` history entry and notification; remove writes `unassigned` |
| `task_comment_add(p_task, p_body)` -> uuid | assignee, Owner/Admin | 1-2000 chars plain text, max 20 per person per minute (`54000`); append-only; notifies assignees and the creator (`task_commented`, title only) |
| `task_comment_list(p_task, p_limit=50, p_before_seq?)` | assignee, Owner/Admin | table `(id, seq, author_id, author_email, author_name, mine, body, created_at)`, newest first; limit 1-100. Comments are visible to everyone who sees the task (not private like review feedback) |
| `task_draft_save(p_workspace, p_id?, p_title='', p_instructions='', p_deadline?, p_priority='medium', p_estimated_hours?, p_status='todo', p_assignees uuid[]='{}')` -> uuid | Owner, Admin (own drafts) | create (`p_id` null) or replace a draft; incomplete fields allowed; max 50 per workspace. A draft is not a task: no number, no history, no notification, in no list or count |
| `task_draft_list(p_workspace?)` | the draft's creator | table `(id, workspace_id, workspace_name, title, instructions, deadline, priority, estimated_hours, status, assignee_ids, assignees jsonb, created_at, updated_at)`; only your own, only workspaces you still manage |
| `task_draft_delete(p_id)` / `task_draft_publish(p_id)` -> uuid | the draft's creator | publish runs `task_create` with the saved fields (all task rules apply: title, instructions, an assignee, a future deadline, not yourself) and deletes the draft in the same transaction; a refused publish keeps the draft |
| `task_set_status(p_task, p_status, p_note?)` | Owner, Admin | note <= 500 chars, kept in history. Setting the status it already has records nothing. An accepted task is final |
| `task_submit(p_task, p_expected_revision, p_note, p_links='[]', p_session?)` -> jsonb | assignee | `{submission_id, revision, ...}`. `p_expected_revision` must equal the task's current `revision_count`, otherwise `55000` "this task changed since you opened it". Moves the task to `in_review` |
| `task_review(p_submission, p_decision, p_feedback?)` | Owner, Admin (not the assignee) | `p_decision` = `accepted` or `changes_requested` (feedback required for the latter). Only the latest submission, only once |
| `task_activity(p_task, p_limit=50, p_before?)` | assignee, Owner/Admin | table `(id, kind, detail jsonb, actor_email, created_at, seq)` - the history (assigned, status changes, submissions, reviews) |
| `task_time_summary(p_task)` -> jsonb | assignee, Owner/Admin | `{task_id, total_ms, span_count, has_open_span, spans[{employee_email, start, end, ms}], by_person[{employee_id, email, ms}]}`. An unfinished span is reported as open and **never counted** |
| `task_time_report(p_workspace, p_employee?, p_task?, p_from?, p_to?)` | per the **monitoring** rule | table `(task_id, title, employee_id, employee_email, total_ms, span_count, has_open_span)`; range <= 366 days. Without `p_employee`, a monitoring-enabled Owner/Admin sees everyone; anyone else only their own rows |

How task time is recorded: the agent writes `TASK_START` and `TASK_STOP` events (reason = task id) into the open session; these are read by `task_time_*`. There is no per-task table.

## 7. Dashboard, cross-workspace lists, search, profile

| Function | Returns / does |
|---|---|
| `dash_overview(p_months=6)` -> jsonb | for the signed-in person only, per live workspace: `counts` (total, open, overdue, due today in the workspace's time zone, by status, completed this month/last month), `monthly` (last N months: created, completed, tracked ms from the person's own timesheet), `days` (tracked ms per day, last 180 days). `p_months` 1-12. Counts are exact |
| `people_all(p_search?, p_workspace?, p_limit=25, p_offset=0)` | table `(employee_id, workspace_id, workspace_name, email, display_name, role, joined_at, is_me, can_manage, total_count)`; one row per person per workspace, under the visibility rule; search by name or email, <= 100 chars; limit 1-100 |
| `search_all(p_query, p_limit=10)` | table `(kind, id, workspace_id, workspace_name, title, detail)`; `kind` is workspace, task (title only) or person; query 2-100 chars matched literally; limit 1-25 per kind; repeats the visibility rules |
| `profile_get()` -> jsonb | the caller's own profile (`email`, `display_name`, `job_title`) |
| `profile_set_job_title(p_job_title)` -> jsonb | 1-80 chars, no control characters; blank clears. Applies to all of the login's employee rows; returns the profile |
| `profile_update(p_display_name)` -> jsonb | 1-80 chars, no control characters; blank clears. Applies to all of the login's employee rows |
| `profile_names(p_workspace)` | table `(employee_id, display_name, job_title)` for exactly the people `hub_people` lets the caller see |
| `profile_history(p_workspace, p_employee, p_limit=25, p_before?)` | table `(task_id, title, state, deadline, revision_count, last_submitted_at, accepted_at, created_at, is_own)` - a person's reviewed work; never feedback text |

## 8. Notifications and messages

Notifications are created **only by database triggers** (task assigned, status changed, submission reviewed, task updated, task commented, invitation created, announcement posted). They carry ids and titles, never feedback, instructions, bodies, tokens or emails. The actor is never notified. Retention: pruned 90 days after read; at most 500 per person.

| Function | Does |
|---|---|
| `notif_list(p_limit=25, p_before?, p_unread_only=false)` | table `(id, workspace_id, workspace_name, kind, task_id, payload jsonb, created_at, read_at)`; limit 1-100 |
| `notif_unread_count()` -> int | for the sidebar badge (the portal polls it every 60 s while the tab is visible) |
| `notif_mark_read(p_ids uuid[])` -> int | at most 100; ids that are not yours are ignored |
| `notif_mark_all_read()` -> int | |

Messages: one conversation between exactly two members of **one** workspace; only the two participants can read it (no override, not even the Owner). Starting: Owner/Admins can message any member; a Collaborator can message the Owner and Admins. Body 1-2000 chars, max 30 per sender per minute (`54000`). Archived workspace: readable, not writable (`55000`). Deleted: invisible.

| Function | Does |
|---|---|
| `msg_start(p_workspace, p_with)` -> uuid | start or reuse the conversation with member `p_with` (employee id) |
| `msg_conversations()` | table `(conversation_id, workspace_id, workspace_name, workspace_archived, other_employee_id, other_email, other_name, last_body, last_at, unread)` |
| `msg_thread(p_conversation, p_limit=50, p_before_seq?)` | table `(id, seq, mine, body, created_at)`; limit 1-100; page backwards with `p_before_seq` |
| `msg_send(p_conversation, p_body)` -> uuid | |
| `msg_mark_read(p_conversation)` | |
| `msg_unread_count()` -> int | polled every 60 s for the badge; the open thread polls every 10 s |

## 9. Monitoring reads (`mon_*`)

All are read-only and use one rule, `mon_can_read(workspace, employee)`: the caller **is** that employee, **or** the caller is an Owner/Admin with monitoring access in that workspace **and** the employee is a current member of it. The rule follows the **record's workspace**, not the person. Data is device-reported and owner-editable: present it as self-reported, not tamper-proof. Missing data is "no records", never zero.

| Function | Returns / does |
|---|---|
| `mon_workspace_context(p_workspace)` | table `(timezone, is_manager, my_employee_id)` (member only) |
| `mon_sessions(p_workspace, p_employee, p_from?, p_to?, p_limit=25, p_before?)` | newest first; table `(session_id, clock_in_at, clock_out_at, state, work_ms, break_ms, interruption_ms, unknown_interruptions, event_count, device_label, received_at, sample_count, work_minutes, sampled_minutes, is_own)`; limit 1-100; date range <= 92 days |
| `mon_session_detail(p_session)` -> jsonb | `{session_id, workspace_id, employee_id, is_own, timezone, clock_in_at, clock_out_at, received_at, state, device_label, employee_email, totals{work_ms, break_ms, interruption_ms, unknown_interruptions, has_open_segment}, events[{at,type,reason}], segments[{start,end,kind}], days[{day,...}], coverage{sample_count, first_sample_at, last_sample_at, work_minutes, sampled_minutes}}`. Break notes are visible only to the employee |
| `mon_timesheet(p_workspace, p_employee, p_from, p_to)` | table `(day, work_ms, break_ms, interruption_ms, sessions, open_sessions, unknown_interruptions)`; range 1-62 days; **only days with records** are returned |
| `mon_live_board(p_workspace)` | Owner/Admin with monitoring: table `(employee_id, email, role, session_id, state, state_since, clock_in_at, last_event_at, last_received_at, session_received_at, received_live, event_count, is_open, analysed_windows, finding_count)` |
| `mon_minutes(p_session)` | one-minute batches uploaded during a running session: table `(batch_id, minute_start, minute_end, received_at, updated_at, counts jsonb, meta jsonb, received_live)` |
| `mon_telemetry(p_session, p_buckets=96)` -> jsonb | CPU/RAM time series: `{state, no_records, sample_count, points[{t, n, cpu_n, cpu_avg, cpu_max, mem_n, mem_used_avg, mem_total}], bucket_ms, breaks[...], first/last_sample_at, head_gap_ms, tail_gap_ms, ...}`; buckets 1-240 |
| `mon_observations(p_session, p_limit=50, p_before?)` | table `(at, kind, status, source, detail, summary jsonb, received_at)` (processes/network/gpu/location probes, minimised); limit 1-100 |
| `mon_probe_summary(p_session)` -> jsonb | `{count, ok, unsupported, denied, failed, first_at, last_ok_at, last_at, tail_gap_ms}` |
| `mon_devices(p_workspace, p_employee)` | table `(hostname, os, sessions, first_session_at, last_session_at)` |
| `mon_screenshots(p_session, p_limit=24, p_before?)` -> jsonb | screenshot metadata (no paths); limit 1-48 |
| `mon_screenshot_ref(p_screenshot)` -> jsonb | `{object_path, mime_type, at, received_at, width_px, height_px, object_present}`. Fetch the image with the caller's own token: `GET /storage/v1/object/authenticated/evidence/<object_path>` (Storage re-authorizes; no signed link is issued). `web/api.js: fetchEvidenceImage` accepts only `<uuid>/<uuid>/<uuid>.(png|jpg)`, <= 4 MiB |
| `mon_findings(p_session, p_limit=50)` -> jsonb | log-analysis findings with `rule_id, kind, dimension, severity, evidence_quality, coverage, explanation, limitations` plus window coverage; limit 1-100. Keep "technical observations", "monitoring gaps" and "employee output" visibly separate (`docs/supabase/contracts/ANALYSIS_CONTRACT.md`) |
| `mon_activity(p_session)` -> jsonb | idle/app/domain usage: `{windows, partial_windows, idle_ms, unknown_ms, unobserved_ms, ..., apps[{name, ms}], domains[{name, ms}], *_enabled, ...}` (`docs/supabase/contracts/ACTIVITY_CONTRACT.md`) |
| `mon_rating(p_session)` -> jsonb | activity-based rating with its breakdown (`rating, label, state, formula_version, policy_version, productive_ms, neutral_ms, unproductive_ms, uncategorized_ms, idle_ms, observation_coverage, ...`); `no_rating` when no policy (`docs/supabase/contracts/RATING_CONTRACT.md`) |

Internal helpers (`mon_can_read`, `mon_session_segments`, `mon_day_split`, `task_spans`, `notif_push`, `my_live_workspaces`, `portfolio_me`, `portfolio_accepted`, `portfolio_projection`, `msg_participant`, ...) are executable by nobody but other definer functions.

## 10. Portfolio

Private work profile and an opt-in public portfolio. Publishing is **off** project-wide by default (`portfolio_settings.publishing_enabled = false`).

| Function | Who | Does |
|---|---|---|
| `portfolio_status()` -> jsonb | signed in | `{publishing_enabled}` |
| `portfolio_mine(p_workspace, p_limit=25, p_before?)` -> jsonb | member | the caller's entries with exact public preview and blockers; limit 1-50 |
| `portfolio_save(p_workspace, p_id?, p_task?, p_display_name?, p_title, p_contribution, p_summary, p_public_link?)` -> uuid | the author | draft; editing a published entry unpublishes it. A linked task (optional) must be one of the caller's own in that workspace; `accepted_by_manager` in the public projection is true only when that task's latest revision was accepted |
| `portfolio_publish(p_entry)` / `portfolio_unpublish(p_entry)` | the author | publish needs publishing switched on and a chosen public name |
| `public_portfolio_list(p_limit=24, p_before?)` -> jsonb | **anon + authenticated** | published entries, allow-listed fields only; limit 1-48 |
| `public_portfolio_entry(p_id)` -> jsonb | **anon + authenticated** | `{id, display_name, title, contribution, summary, public_link, published_at, accepted_by_manager}` |

---

## 11. Agent write path (direct tables and storage)

The desktop agent is the only client that writes tables directly. Every write is an **idempotent upsert on a client-generated UUID** (`?on_conflict=id`), so retrying is always safe. RLS restricts each row to the signed-in employee's own tenant/workspace.

| Call | Purpose |
|---|---|
| `GET /rest/v1/employees?auth_user_id=eq.<uid>` and `GET /rest/v1/workspace_members?employee_id=eq.<id>` (+ workspace `code`) | membership lookup for clock-in. Cached for `auth.offline-max-days` (default 7) |
| `POST /rest/v1/devices` (+ `GET ...?employee_id=eq.`) | register this computer (`hostname`, `os`) |
| `POST /rest/v1/work_sessions?on_conflict=id` | one row per work session: `id, tenant_id, workspace_id, employee_id, device_id, clock_in_at, clock_out_at` |
| `POST /rest/v1/session_events?on_conflict=id` | `type` (`CLOCK_IN`, `BREAK_START`, `RESUME`, `CLOCK_OUT`, `RECOVERY_ACK`, `TASK_START`, `TASK_STOP`; the last two carry the task id in `reason`), `reason`, `at` |
| `POST /rest/v1/telemetry_samples?on_conflict=id` | CPU % and memory; `null` = unavailable (never a fake zero) |
| `POST /storage/v1/object/evidence/<auth uid>/<session id>/<screenshot id>.jpg` with header `x-upsert: true`, then `POST /rest/v1/screenshots?on_conflict=id` | object bytes first (private `evidence` bucket, first path segment must equal the caller's auth uid), then the metadata row |
| `POST /rest/v1/observations?on_conflict=id` | `kind` in `processes|network|gpu|location`, `status` in `OK|UNSUPPORTED|DENIED|FAILED`, `data jsonb` |
| `POST /rest/v1/analysis_windows`, `analysis_findings` | on-device log analysis results (`docs/supabase/contracts/ANALYSIS_CONTRACT.md`) |
| `POST /rest/v1/activity_windows`, `activity_ratings` | idle/app/domain windows and ratings (`docs/supabase/contracts/ACTIVITY_CONTRACT.md`, `docs/supabase/contracts/RATING_CONTRACT.md`) |
| `POST /rest/v1/evidence_batches` | one-minute live batches during a session (`docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`) |
| `POST /rest/v1/rpc/mon_batches_supported` | the agent asks whether the server accepts live batches |

Order inside one upload: session row and events first, then evidence; local evidence is deleted only after the server confirms. A closed session is uploaded automatically; an open session waits for clock-out unless the person enabled live sending.

Managers read this data only through the `mon_*` functions above; they cannot `select` another person's `work_sessions`, `session_events`, `telemetry_samples` or `devices`. Screenshot object reads by managers are allowed by the `evidence_workspace_read` storage policy under the same monitoring rule.

Employee-editability caveat (inherited by every viewer): with their own token an employee can update (not delete) their own evidence rows, so present all of it as **self-reported** (`docs/history/handover.md`, "Employee editability").

## 12. Not built yet

Everything in `docs/pending.md` sections B to G (section A is built). In API terms the missing functions are:
`ws_my_invitations`, id-based invitation accept/decline, task-linked invitations; facet counts and multi-value filters for `task_list_all`; editing or deleting a comment, comment search and mentions; cross-workspace activity aggregates, flagged-time exclusion, `delete_screenshot`, app/site categories; attachments and avatars (need storage and a CSP decision); organisations, seats, plans, billing and a super-admin app (planned only).

## 13. Adding or changing an endpoint

1. Write a new migration `supabase/migrations/<timestamp>_<name>.sql`. Use `security definer` with `set search_path = ''`, an explicit caller check at the top, `revoke all ... from public` and `grant execute ... to authenticated` (and to `anon` only for public data). Never edit an applied migration.
2. Add an isolation test in `supabase/tests/` (positive and negative cases, other-tenant and anonymous callers) and register it in `supabase/tests/run_local.sh`.
3. Add the wrapper in `web/api.js`, then the page code.
4. Add an HTTP test (`web/test/*_api_test.py`) and a browser test (`web/test/e2e_*.mjs`); register in `web/dev/run_checks.sh`.
5. Write or update the contract in `supabase/<TOPIC>_CONTRACT.md` and add the function to **this file**.
6. Do not apply the migration to the hosted project without the owner's explicit approval (`docs/DEVELOPMENT.md`, "Migrations").
