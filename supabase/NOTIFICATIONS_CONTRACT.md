# Notifications: contract

Migration `20261220000000_notifications.sql` (APPLIED to the hosted project 2026-12-23).

## What creates one (database triggers only; no client can insert)
* Task assigned: the new assignee. Task status changed: every assignee except the person who changed it. Submission reviewed: every assignee, with the decision only; the status change that the same review caused (same transaction) is folded into it.
* Invitation created: the account whose email address was invited, if one exists. Announcement posted: every other member of the workspace.
* The person who did the action is never told. A person who is no longer a member of the workspace is not told (an invitation is the exception: the invitee is not a member yet). A deleted or archived workspace creates nothing, and a deleted workspace's old notifications are hidden and not counted.

## What it carries
Ids and titles (task title, announcement title, workspace name, status names, the review decision, the invited role). **Never** review feedback, task instructions, announcement bodies, monitoring data, the invitation token or any email address. The recipient is the login (auth user), so one person with several organisation records sees one list.

## Reading
`notif_list(limit, before, unread_only)`, `notif_unread_count()`, `notif_mark_read(ids)` (ids that are not the caller's are ignored, never an error), `notif_mark_all_read()`. The table has no client privileges.
Retention: a notification is pruned 90 days after it was read, and a person keeps at most 500 (the oldest go first); both are applied when the person's next notification is created.

## Not built
Email delivery (needs an owner-chosen sender), push, per-kind preferences, notifications for submissions to the reviewers, comments or mentions (those features do not exist yet), a link target for the invitation notice (the invitee uses the emailed link; an invitations list is pending item 3).

## Verified (local only)
`supabase/tests/notifications_isolation.sql`: 59 checks on a throwaway PostgreSQL 18; twelve deliberate weakenings, all caught (three first slipped through and needed new checks, now present). Real Chromium: `web/test/e2e_notifications.mjs` (16 checks).
