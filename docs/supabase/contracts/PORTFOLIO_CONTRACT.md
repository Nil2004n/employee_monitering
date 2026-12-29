# Private profile and opt-in portfolio (Phase 3d; **prepared locally, not applied**)

Migration `migrations/20261209000000_portfolio.sql` (unapplied; depends on the hub, monitoring-sessions (`mon_can_read`) and tasks migrations). Web: `web/profile.js`. Synthetic data and local verification only.
**Public publishing is switched off in the database by default** and stays disabled in any hosted environment until the owner approves publication and takedown rules.

## Private profile
`profile_history(workspace, employee)`: the tasks of one employee **in one workspace** with state, revision count, last submission and acceptance time. Same rule as the monitoring views (the employee, or a manager of that workspace for a current member; nothing else; no other workspace's history).
No feedback text and no task instructions: those stay in the task page under the task rules. "Accepted" means a workspace manager accepted a submission; **it is not a Git or code verification** (Phase 5).

## Portfolio entries
Entries (`portfolio_entries`) are written by the employee and are **private drafts by default**. No client privilege on the table; owner functions only (`portfolio_save`, `portfolio_mine`, `portfolio_publish`, `portfolio_unpublish`), each acting only on the caller's own entries. A manager sees none of them (not even drafts). Fields: public name (chosen by the employee, never the email), title, contribution, summary, optional `https` link, optional link to **one of the employee's own tasks** (private; used only for the marker).
Nothing is copied from a task: employer or client material is never published automatically (the editor warns). **Editing a published entry returns it to draft**, so only content the employee previewed and published is ever public. The owner sees an **exact preview** (the same projection the public gets) and what blocks publishing (no public name).
**Publish and unpublish are explicit actions.** `portfolio_settings.publishing_enabled` (owner-provisioned, default false) must be true for a new publication: while false, the employee can still draft and preview and the page says why Publish is unavailable. Turning the switch off blocks new publications; **it does not unpublish** existing entries (takedown is the owner's unpublish or an owner-run operation: a separate process, not designed here).

## Public projection (anonymous)
Only two functions are executable by anonymous callers: `public_portfolio_list` (limit 1 to 48, keyset) and `public_portfolio_entry`. They return published entries and nothing else; a draft or missing id is the same `null`. **Allowlist:** `id`, `display_name`, `title`, `contribution`, `summary`, `public_link`, `published_at`, `accepted_by_manager`.
**Never exposed:** employee id or email, workspace, task title or instructions, submissions, review comments or feedback, timesheets, telemetry, screenshots, logs, ratings. Tested: the keys are exactly the allowlist, and private strings seeded in the fixture (an email, a task title, instructions, feedback text, all ids) never appear in anything public. Anonymous requests to the tables or to any other function are refused.
`accepted_by_manager` is **derived** from a real accepted review of the linked task (assigned to the same employee in the same workspace, state `accepted`, an `accepted` review); a task that is merely submitted, or whose only review asked for changes, gives `false`. It is the only review fact made public, is not typed by the employee, and is not a Git verification. The employee's contribution text is labelled as written by the employee.
The page renders every field as text (markup-like input shown literally) and links as `https` anchors with `rel="noopener noreferrer nofollow"`.

## Verification and approvals
Local only: `portfolio_isolation.sql` 65 checks on PostgreSQL 18.4 and 17.11 (six deliberate weakenings caught, one gap found and closed), HTTP 5 tests (anonymous direct requests included), real Chromium 29 checks (draft, preview, publish, anonymous view, unpublish, direct requests, manager and peer access, the publishing switch). **Not hosted-verified.**
Needs separate approval (nothing applied): applying this migration (two tables, eleven functions), a hosted-verification packet for 3d, and **the publication and takedown rules before the switch is ever turned on**. Out of scope: public hosting of the portfolio, Git or PR verification, employer or client approval workflow, moderation, search, comments.
