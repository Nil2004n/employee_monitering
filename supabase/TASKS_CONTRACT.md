# Tasks, submissions and private reviews (Phase 3c; **prepared locally, not applied**)

Migration `migrations/20261208000000_tasks_reviews.sql` (unapplied; depends on `20261204000000_workspace_hub.sql`; independent of the monitoring migrations). Web: `web/tasks.js`. Synthetic data and local verification only.
No endpoint change. **A task never requires telemetry, screenshots, a rating or a session**; a session link is optional context.

## Who may do what (enforced in the database)
| Actor | Read | Act |
|---|---|---|
| Manager of the task's workspace | all tasks of that workspace, every revision, every review and its private feedback | publish a task for a current member (not themselves); review the latest submission, once |
| Assignee | their own tasks (even after leaving the workspace), revisions, reviews and feedback | submit a revision while the task is `assigned` or `changes_requested` |
| Same-workspace peer, same-tenant outsider, manager of another workspace, other tenant, signed in with no employee record, anonymous | nothing (a missing task id answers exactly like a forbidden one) | nothing |
**No client privilege on any of the three tables** (`tasks`, `task_submissions`, `task_reviews`: RLS on, no policy, nothing granted): every read and write is a `SECURITY DEFINER` function with an empty `search_path` and an explicit caller check. A manager in A who is only an employee in B has no manager power in B. The reviewer is never the assignee (a manager who is assigned a task cannot review it).
Feedback is private to the assignee and the managers of that workspace: it is absent from lists, announcements and any public projection. Employees cannot change assignments, deadlines, task text, state or review outcomes: no function offers it, and a trigger pins them even for the table owner.

## State machine
`assigned` --submit (assignee)--> `submitted` --accept (manager)--> `accepted`; `submitted` --request changes (manager, feedback required)--> `changes_requested` --submit (assignee)--> `submitted`. `accepted` is final.
- **Stale and duplicate actions cannot overwrite a decision.** A submission must name the revision it builds on (`p_expected_revision` = the task's revision count): a stale tab or a double click is refused with a conflict (HTTP 409 through the API), and a submit while a revision awaits review is refused. A review applies only to the latest revision, only while the task is `submitted`, and **only once per submission** (unique); a second review is refused and the first stands.
- **Submissions and reviews are append-only** (triggers refuse UPDATE and DELETE): a new revision never replaces what was reviewed; the page shows every revision with its review in order.
- Tested: the loop (publish, submit, request changes, new revision, accept), then stale, duplicate, out-of-turn, peer, other-manager and other-tenant attempts, each shown to leave the records unchanged (a fingerprint before and after).

## Content rules
Title 1 to 120 characters, instructions and notes 1 to 5000, feedback at most 5000 (required when asking for changes), all plain text stored verbatim; **the UI renders them as text** (tested with markup-like input). A deadline must be in the future when published.
**Deadlines** are exact instants (UTC). They are entered as workspace-local time, converted with the workspace timezone (daylight saving included), and shown in that timezone with its name and abbreviation; "overdue" is computed by the viewer's clock against the instant while the task is not accepted. A deadline is fixed once published.
**Links** are user-supplied: `https://` only, no spaces or markup characters, at most 258 characters (PostgreSQL regular expressions allow 255 repetitions), at most 5 per revision, validated in the function **and** by a table constraint (two layers). The page renders an `https` link as an anchor with `rel="noopener noreferrer nofollow"` and `target="_blank"`, anything else as plain text; **the server never fetches a link**, and the page says the links are not opened or checked.
**Attachments are not implemented** (out of scope for Phase 3). If added later they need a separate private storage path with ownership checks, size limits and safe download behaviour, and must never share the screenshot evidence path.

## Verification and approvals
Local only: `tasks_isolation.sql` 96 checks on PostgreSQL 18.4 and 17.11 (five deliberate weakenings caught; two rules, the https scheme and the latest-revision check, are protected by a second layer or unreachable by design and are noted as such in the test history), HTTP 5 tests, real Chromium 27 checks. **Not hosted-verified.**
Needs separate approval (nothing applied): applying this migration (three tables, five functions), and a hosted-verification packet for 3c. Out of scope: Git/PR ingestion, numeric grading, task editing or reassignment, file attachments, project administration.
