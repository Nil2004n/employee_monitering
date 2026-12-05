# Phase 3b / 3c / 3d: DRAFT hosted-verification scopes (NOT approved, nothing run)

Status: **draft for review.** No hosted read or write has been made for any of this, and none is authorised. These scopes are separate from, and do not alter or approve, `HUB_HOSTED_VERIFICATION_PACKET.md` revision 2a (Phase 3a steps A to E remain pending). Each scope below needs its own written approval, step by step, in the same style as 2a.
Local results (PostgreSQL 18.4, PostgreSQL 17.11 Supabase image, local Storage emulation, mock servers, real Chromium) are **not** hosted proof. Hosted clock-in compatibility with the Java agent is **unverified, not failed**.

## Common rules (all three scopes)
- Order: 3a (A to E, revision 2a) must be approved and finished first; each scope's migrations are applied only after the prior scope's gate passes. Nothing here is applied by drafting this document.
- Pinned project and publishable key only (the hosted-test configuration and CSP stay as they are); no service-role key, no password in files or logs; synthetic identities only, created by an approved Auth step.
- Every write is listed before it happens; every created row/object/user has a recorded id and a cleanup entry. **Cleanup, rollback and any migration-history repair need separate approval**; none is pre-authorised.
- Stop conditions (any one stops the run, nothing further is attempted, report as-is): a denied probe succeeds; a response contains another person's or workspace's data; an unexpected error code from a function that is not in the table of expected refusals; the migration list differs from the expected one; any request would leave the pinned origin.
- Report local, mock and hosted results separately.

## Scope 3b: monitoring views (sessions, telemetry, evidence)
Migrations, in this order, none applied yet: `20261205000000_monitoring_sessions.sql` (**pending; still unapplied**, includes `workspace_settings` and the `mon_*` session/timesheet functions), `20261206000000_monitoring_telemetry.sql`, `20261207000000_monitoring_evidence.sql`. `20261204000000_workspace_hub.sql` (hub) must already be applied and verified (3a).
**Workspace timezone provisioning (owner step, needs approval):** `workspace_settings` defaults to UTC. A row per workspace with its IANA zone is set by the owner (SQL editor / approved step), never by a client; there is no client path to it. Verify a DST-crossing week reports Monday to Sunday days in that zone.
Fixtures (synthetic): reuse the 3a identities (a manager in A who is an employee in B, a same-workspace peer, a same-tenant outsider, a cross-tenant outsider), plus sessions, interruptions (RECOVERY_ACK "collection interrupted after <ISO>"), telemetry/probes, log findings, activity windows and ratings, and **tiny synthetic images** for evidence.
Write inventory: sessions/events/telemetry/activity/screenshot rows through the approved agent-path (or recorded direct inserts as the employee), objects under the employee's own folder in the `evidence` bucket (live Storage: **separately approved**; the hosted viewer stays disabled in the hosted-test config, `features.screenshots` false, until this step is approved).
Checks: manager of A sees A members' sessions/timesheets/telemetry only, nothing for B (manager-in-A who is an employee in B has no manager rights in B); peers and outsiders refused; employee sees their own; probes are minimised for managers (no process names, no per-process connections, no coordinates); rows with missing or mismatched tenant/workspace/employee attribution are excluded and counted; an open session never gets an invented clock-out; screenshot metadata, reference and bytes are authorised separately and each view re-authorises (no signed links); a forged screenshot row pointing at another's object is refused; pagination limits enforced; agent lookups (`agent_compat`) and the upload path unchanged after the migrations (hosted clock-in compatibility is the thing being measured here).
Expected refusals: 401/403 from the functions for non-members and wrong-workspace managers; 400 for bad limits.
Approvals needed: applying three migrations; timezone provisioning; fixtures; any live Storage use; cleanup.

## Scope 3c: tasks, submissions, private reviews
Migration: `20261208000000_tasks_reviews.sql` (unapplied; needs 3b's `mon_can_read`-era helpers and the hub).
Fixtures: workspace A/B identities as above; tasks across all four states, one with changes requested and a resubmission.
Write inventory: `task_create`, `task_submit`, `task_review` calls as the right identities, each recorded; no direct table writes (tables are closed to clients).
Checks: only a manager of the task's workspace creates/reviews; the assignee submits; reviewer is never the assignee; one review per submission; submissions and reviews are append-only; stale `p_expected_revision` gives 409 and changes nothing; feedback is visible only to the assignee and managers of that workspace (not peers, not other workspaces' managers, not other tenants); links are https only and are never fetched by the server; announcements and hub membership grant no task access; task lists are bounded and paginated.
Approvals needed: applying one migration; fixtures; cleanup.

## Scope 3d: profile and opt-in portfolio
Migration: `20261209000000_portfolio.sql` (unapplied; needs the three above).
**Public publishing stays disabled** (`portfolio_settings.publishing_enabled` false) in any hosted run unless a separate approval states the publication and takedown rules and turns it on. The default hosted scope therefore verifies **private** behaviour and the **disabled** state only.
Checks (switch off): anonymous cannot read the tables or any function except the two public ones; `public_portfolio_list` returns `[]`; `portfolio_publish` is refused; drafts can be saved and previewed by their owner only; a manager sees no portfolio entries; `profile_history` follows the workspace rule (no other workspace, no feedback text).
Optional, separately approved sub-scope (switch on, one synthetic entry): publish, anonymous view shows exactly the allowlisted fields with no private string, edit unpublishes, unpublish takes it down, then the switch is turned off again. Takedown/cleanup is owner-run and needs approval.
Approvals needed: applying one migration; fixtures; (optional) switching publication on and the publication/takedown rules; cleanup.

## Not covered here
Phase 4 (endpoint work), Phase 5 (Git/PR verification), file attachments, payroll, billing, admin, `workspace_type`.

## Addendum (2026-12-05): workspace administration migration (`20261211000000_workspace_admin.sql`)
Not applied hosted; needs its own approval and a hosted-verification step. Scope: apply one migration; read-only check that existing memberships keep their behaviour (all 9 are `employee`); a per-workspace first-Owner backfill decision (see `WORKSPACE_ADMIN.md`, never by row order or sign-in order); with synthetic hosted accounts and **real Auth (email confirmation, rate limits, password policy are unverified)**: sign-up and confirmation, workspace creation, invitations accepted by the intended confirmed account only, role denials, transfer, monitoring non-grant. Stop conditions as above; cleanup and rollback need separate approval (workspace and tenant rows created by sign-up would need removal by the project owner).
