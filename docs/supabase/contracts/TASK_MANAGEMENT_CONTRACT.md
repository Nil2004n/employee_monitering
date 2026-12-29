# Task management: edit, delete, numbers, comments, drafts, assignees, creator (contract)

Migration `supabase/migrations/20261229000000_task_management.sql` (section A of `docs/pending.md`). Tests: `supabase/tests/task_management_isolation.sql` (193 checks) and `task_management_upgrade.sh` (8 checks, the upgrade of existing tasks). **Applied to the hosted project 2026-12-29** (`20261229163006_task_management`; the function and constraint definitions were hashed on both sides and match).
Builds on `TASKS_CONTRACT.md`. Nothing here gives a client a table privilege: new tables have RLS on and no policy; every call is a `SECURITY DEFINER` function with an explicit caller check, and refuses a missing task exactly like a forbidden one (`42501`).

## What changed

| Area | Behaviour |
|---|---|
| **Task number** | `tasks.task_number`, per workspace, from 1, assigned by a trigger from `task_counters` (row-locked, so concurrent creates never collide). Never reused after a delete. Existing tasks were numbered by `created_at` (then id) per workspace; `updated_at` was not touched. Shown as `TSK-0024` by the client (the database stores the integer) |
| **Create** | `task_create` gained `p_status` (`todo` default, `in_progress`, `on_hold`; In review and Completed follow work and are refused) and `p_due_date` (a calendar date; the deadline becomes 23:59:59 of that day in the workspace time zone). Give `p_deadline` or `p_due_date`, not both |
| **Edit** | `task_update(task, title, instructions, deadline, due_date, clear_deadline, priority, estimated_hours, clear_estimate)`: Owner or Admin. Every argument optional (null = unchanged). Returns `{"changed": [...]}`; no change = no write and no history |
| **Delete** | `task_delete(task)`: Owner or Admin, only a task with no submission, no tracked time (`TASK_START` event naming it) and no portfolio entry. Its history, comments and notifications go with it; `task_deletions` keeps who deleted which number and title, and when |
| **Assignees** | `task_assignee_add` / `task_assignee_remove`: Owner or Admin. Not the task's author, must be a member of the workspace, at most 10, at least one must remain. If the "first" assignee (`tasks.assignee_employee_id`) is removed, the longest-standing remaining one takes that place |
| **Comments** | `task_comment_add`, `task_comment_list`: anyone who can see the task (an assignee, or an Owner/Admin of the workspace). 1 to 2000 characters of plain text, append-only (no edit, no delete), at most 20 per person per minute (`54000`). **Not private**: unlike review feedback they are visible to every person who sees the task |
| **Drafts** | `task_draft_save/list/delete/publish`. A separate table: a draft is not a task, so it has no number, no history, sends nothing, and is in no list or count. Visible only to the Owner/Admin who saved it (and only while they still manage that workspace). Fields may be incomplete; publish runs `task_create` with them, so every task rule applies, and deletes the draft in the same transaction. At most 50 per person per workspace |
| **Creator** | `task_list` (+ `task_number`, `created_by_email`, `created_by_name`), `task_list_all` (+ `task_number`, `created_by_id`, `created_by_email`, `created_by_name`), `task_detail` (+ `task_number`, `created_by_id`, `created_by_name`, `comment_count`, `can_edit`, `can_edit_text`, `can_delete`) |
| **Job title** | `employees.job_title` (1 to 80 characters, no control characters). `profile_set_job_title(text)` (blank clears), `profile_get` and `profile_names` return it. `profile_names` has a new third column, so it was dropped and recreated |

## Decisions

1. **What editing means once work exists.** Until the task is accepted an Owner/Admin may change priority, deadline and estimate at any time. **Title and instructions are fixed once a revision has been handed in** (`55000`): the reviewer judged that text. An **accepted** task is final (nothing can be edited, assigned or removed).
2. **Delete is only for a task nobody has worked on.** A task with submissions or tracked time is kept (set it On hold or finish it instead): it is evidence, and the history tables stay append-only.
3. **Numbers are per workspace**, not global (a global counter would leak how many tasks other organisations have).
4. **Drafts are a table of their own** so that "invisible, silent, not counted" holds by construction instead of by a filter in every query.
5. **Edit history never copies the instructions text**; it records the changed field names and, for title, priority, deadline and estimate, the from/to values.
6. **Archived workspaces are read-only** for all of these (`55000`); a deleted workspace is invisible as before.

## History and notifications

`task_events.kind` gained `updated` (detail `{fields: [...], changes: {...}}`) and `unassigned` (detail `{employee_id, email}`). Adding an assignee uses the existing `assigned` event and notification.
`notifications.kind` gained `task_updated` (to every assignee except the editor; payload: title and changed field names) and `task_commented` (to every assignee and the task's creator except the author; payload: title only, never the comment). Not notified: an assignee who is removed, drafts of any kind.

## Guards (defence in depth)

`tasks_guard` pins workspace, creator, creation time and number always, and the editable fields (title, instructions, deadline, priority, estimate, first assignee) unless a task function has set `keyring.task_edit` for the transaction. `tasks_append_only` allows a delete only for removing an assignee (`keyring.task_edit`) or deleting a workable-free task (`keyring.task_delete`). A `before delete` trigger on `tasks` refuses any delete outside `task_delete`. No client can set those settings: the API cannot run `set_config`.

## Errors

`42501` no access (also: a missing id, a Collaborator, someone outside the workspace, another organisation, anonymous); `22023` bad input (past deadline, both deadline and due date, unknown priority/status, estimate out of range, text too long, last assignee, more than 10, limits); `55000` wrong state (accepted task, archived workspace, title after submission, delete with work, already/not assigned); `54000` too many comments.

## Verified

`task_management_isolation.sql`: 193 checks on a throwaway PostgreSQL 18 (every role: Owner, Admin, assignee, other Collaborator, same-tenant outsider, other organisation, anonymous, the table owner). Twelve deliberate weakenings were tried and all were caught (a thirteenth, "anonymous may execute", is a second layer behind each function's own check and is covered by an explicit privilege check). `task_management_upgrade.sh` proves existing tasks are numbered in creation order per workspace, nothing else about them changes, and old tasks edit and delete correctly. The older suites run unchanged with the migration applied (`supabase/tests/run_local.sh`).

## Compatibility

The desktop agent calls `task_list`, `task_detail` and `task_time_summary` with named arguments and reads the answer by column or key name, so the extra columns and keys are ignored. `task_create` gained two trailing parameters with defaults, so every earlier call shape still works. `profile_names` has a third column and was dropped and recreated.

## Portal

Wired in `web/` (2026-12-29): see `docs/web/README.md`, "Mockup screens". Browser check: `web/test/e2e_taskmgmt.mjs` (29 checks).

## Not built

Task-linked invitations (`docs/pending.md` section B), editing or deleting comments, comment search, mentions, attachments, bulk actions, an estimate field in the Edit task drawer, and a job title in the Activity Monitoring team table.
