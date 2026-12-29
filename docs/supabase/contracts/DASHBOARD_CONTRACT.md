# Dashboard summary, cross-workspace lists, completion date: contract

Migration `20261222000000_dashboard_overview.sql` (APPLIED to the hosted project 2026-12-27, recorded there as `20261227060545_dashboard_overview`).

## `tasks.completed_at`
Set by a trigger when a task's status becomes Completed (an accepted review, or an Owner/Admin), cleared when it leaves Completed. Existing completed tasks are backfilled from the history (the latest "accepted" review or Completed status change), else their last update. Clients cannot write it.

## `dash_overview(p_months 1..12, default 6)`
One call, for the signed-in person only. For each live workspace they belong to, about the tasks they are **assigned** to: `counts` (total, open, overdue, due today in the workspace's time zone, by status, completed this month and last month by `completed_at`), `monthly` (the last N calendar months in the workspace's time zone: created, completed, tracked work in ms from the person's own timesheet) and `days` (tracked work per day for the last 180 days). The counts are exact; nothing is capped at 100 tasks any more. It reads the caller's own timesheet only (an Owner's dashboard shows her own time, never other people's).

## `task_list_all(scope, workspace, status, search, sort, limit 1..100, offset)`
`scope`: `assigned` (tasks I am an assignee of), `managed` (every task of the workspaces where I am Owner or Admin), `all`. Search is literal on title and instructions (at most 100 characters). Sorts: deadline (open first, soonest first, none last), newest, oldest, priority, title, status, workspace. Every row carries `total_count` (matches before paging), the workspace's name, the caller's role there, its time zone and archived flag, the assignees and `completed_at`. It repeats the `task_list` visibility rule: an Owner or Admin sees every task of their workspaces, anyone else only their own.

## `people_all(search, workspace, limit 1..100, offset)`
The people the caller can see across workspaces under the `hub_people` rule (an Owner or Admin sees every member of a workspace they manage; anyone else the Owner, the Admins and themselves), searched by name or email, one row per person per workspace, with `total_count`. Members whose employee record belongs to another organisation are ignored.

All three ignore deleted workspaces; archived ones are shown and marked. `my_live_workspaces()` is an internal helper that clients cannot call.

## Verified (local only)
`supabase/tests/dashboard_isolation.sql`: 87 checks on a throwaway PostgreSQL 18; twelve deliberate weakenings, all caught (three first slipped through and needed new checks). Real Chromium: `web/test/e2e_crosslists.mjs` (28 checks), `e2e_dashboard.mjs` (21).

## Not built
A cross-workspace live view for managers (who is working now across workspaces) and a cross-workspace people action menu; the dashboard's "vs last week" comparison (it compares 30-day windows).
