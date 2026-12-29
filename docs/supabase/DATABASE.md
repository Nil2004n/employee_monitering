# KeyRing database

PostgreSQL on Supabase. Everything is in `supabase/migrations/` (27 files) and tested in `supabase/tests/`.
Function-by-function behaviour is in `docs/api/api_doc.md`; the rules of each feature are in `docs/supabase/contracts/` (index: `docs/supabase/README.md`).

## 1. How access works (read this before touching a table)

- **Every table has RLS enabled.**
- **Evidence tables** that the agent writes (`work_sessions`, `session_events`, `telemetry_samples`, `screenshots`, `observations`, `devices`, analysis/activity tables) have owner-scoped policies: an employee can insert/update (never delete) their own rows. Managers do **not** get table access; they read through `mon_*` functions.
- **All newer tables** (`tasks`, `task_*`, `notifications`, `conversations`, `messages`, `workspace_invitations`, `workspace_join_codes`, `workspace_settings`, `portfolio_*`) have RLS on and **no policy and no grant**: clients cannot touch them. Access is only through `SECURITY DEFINER` functions (`set search_path = ''`, caller check first), granted to `authenticated` (and `anon` only for the two public portfolio functions).
- `announcements` is the one hub table with real policies (members read, managers write).
- `TRUNCATE` is revoked from client roles (`20261130121006_revoke_client_truncate.sql`).
- Triggers pin things clients must not change: `tasks_guard` (title, instructions, deadline, assignee, author), `tasks_append_only` (submissions/reviews), `work_sessions_keep_final`, `ws_writable_guard` (archived/deleted workspaces are read-only), `tasks_completed_at`, `announcements_guard`, `workspace_settings_check`.
- Helper predicates used inside policies/functions (not callable by clients except where noted in `docs/api/api_doc.md`): `is_workspace_member`, `is_workspace_manager`, `is_workspace_owner`, `is_workspace_monitor`, `workspace_employee_id`, `mon_can_read`, `ws_can_read_work`, `ws_owned_by_caller`.

## 2. Tables

| Table | Purpose | Notes |
|---|---|---|
| `tenants` | an organisation | one per account today; created by `ws_create` |
| `workspaces` | a team/class/project | `code` = clock-in code; description, icon, colour, target date; archive/delete columns |
| `employees` | a person inside a tenant | `auth_user_id` links to `auth.users`; `display_name` (1-80) |
| `workspace_members` | role per workspace | `role` owner/manager/employee; `monitoring_access` nullable (NULL = legacy rule, true/false explicit) |
| `workspace_join_codes` | class code per workspace | 12 lowercase hex characters (random, stored as is, unique); enabled flag; rotate/disable via `hub_join_set`; no client privilege |
| `workspace_invitations` | invitations | only the SHA-256 of the token is stored; 7-day expiry |
| `workspace_settings` | the workspace time zone (`timezone`, checked against real zones) | unreadable by clients; changed via `ws_settings_update` |
| `announcements` | workspace posts | the only hub table with client policies |
| `tasks` | a task | `state` (delivery), `status` (board), `priority`, `estimated_hours`, `completed_at`, deadline |
| `task_assignees` | up to 10 per task | append-only except removal through `task_assignee_remove` |
| `task_counters` | per-workspace counter behind `tasks.task_number` | row-locked by the insert trigger |
| `task_comments` | comments on a task | append-only; visible to everyone who sees the task |
| `task_drafts` | an Owner/Admin's unsent tasks | not tasks: no number, no history, no notifications, in no count |
| `task_deletions` | who deleted which task (number, title) and when | append-only |
| `task_submissions`, `task_reviews` | revisions and decisions | append-only; one review per submission |
| `task_events` | history (assigned, status, submit, review) | feeds `task_activity` and notifications |
| `notifications` | per-login inbox | written by triggers only; 90-day prune, 500 cap |
| `conversations`, `conversation_members`, `messages` | direct messages | two members of one workspace |
| `portfolio_entries`, `portfolio_settings` | private profile / opt-in public portfolio | publishing switched off by default |
| `devices` | a registered computer | hostname, os |
| `work_sessions` | one clock-in..clock-out | client-generated id; `clock_out_at` null until clock-out (never invented) |
| `session_events` | `CLOCK_IN`, `BREAK_START`, `RESUME`, `CLOCK_OUT`, `RECOVERY_ACK`, `TASK_START`, `TASK_STOP` | |
| `telemetry_samples` | CPU %, memory | `null` = unavailable |
| `screenshots` | metadata; bytes live in Storage | private bucket `evidence`, path `<auth uid>/<session>/<id>.jpg|png` |
| `observations` | processes / network / gpu / location probes | `status` OK/UNSUPPORTED/DENIED/FAILED |
| `analysis_windows`, `analysis_findings` | on-device log analysis | `docs/supabase/contracts/ANALYSIS_CONTRACT.md` |
| `activity_windows`, `activity_ratings` | idle/app/domain windows, rating | `docs/supabase/contracts/ACTIVITY_CONTRACT.md`, `docs/supabase/contracts/RATING_CONTRACT.md` |
| `evidence_batches` | one-minute live batches | `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md` |

Storage: one **private** bucket, `evidence`. Policies: the owner reads/inserts/updates objects whose first path segment equals their auth uid; `evidence_workspace_read` lets a permitted monitor read objects of their workspace's members. No public URLs and no signed links are issued.

## 3. Migrations

Files are applied in name order. **Never edit a migration that has been applied; add a new one.**

| File | Adds | Hosted |
|---|---|---|
| `0001_phase1_min_tables` ... `0004_phase2_observations` | tenants, workspaces, employees, members, devices, sessions, events, telemetry, screenshots, observations, RLS, `evidence` bucket | applied (remote versions are timestamps `20261130115433`..`115516`, see below) |
| `20261130121006_revoke_client_truncate` | revoke TRUNCATE | applied |
| `20261202145926_analysis_windows_findings` | log analysis tables | applied 2026-12-02 |
| `20261203105755_activity_windows` | activity windows, ratings | applied 2026-12-03 |
| `20261204000000_workspace_hub` | roles on memberships, announcements, `hub_*` | applied 2026-12-05 |
| `20261205`..`20261207` monitoring_sessions / telemetry / evidence | `mon_*` reads, `evidence_workspace_read` | applied 2026-12-05 |
| `20261208000000_tasks_reviews`, `20261209000000_portfolio`, `20261210000000_classroom_roles` | tasks, portfolio, owner/manager/employee, class code | applied 2026-12-05 |
| `20261211000000_workspace_admin` | Owner/Admin/Collaborator, invitations, `ws_*`, monitoring access | applied 2026-12-05 |
| `20261212000000_join_by_code` | `hub_join` for new accounts | applied 2026-12-05 |
| `20261213000000_live_board`, `20261214000000_live_evidence` | live board, one-minute batches, `mon_screenshot_ref`, telemetry buckets | applied (owner-approved) |
| `20261215000000_task_time` | `task_time_summary` | applied 2026-12-19 |
| `20261216000000_task_fields_workspace_profile` | priority, estimate, search/sort, workspace face, `task_time_report` | applied 2026-12-23 |
| `20261217000000_task_board_assignees_history_workspace_lifecycle` | statuses/board, several assignees, history, archive/delete/restore | applied 2026-12-23 |
| `20261218000000_profile_display_name` | `profile_*` | applied 2026-12-23 |
| `20261219000000_global_search` | `search_all` | applied 2026-12-23 |
| `20261220000000_notifications` | notifications + triggers | applied 2026-12-23 |
| `20261221000000_messages` | direct messages | applied 2026-12-23 |
| `20261222000000_dashboard_overview` | `dash_overview`, `task_list_all`, `people_all`, `completed_at` | applied 2026-12-27 |
| `20261229000000_task_management` | task numbers, `task_update`, `task_delete`, assignee add/remove, comments, drafts, creator in lists, status and due date on create, job title | applied 2026-12-29 (hosted `20261229163006_task_management`; verified: all 23 function definitions and both check constraints hash identically to the local build) |

**Verified 2026-12-29 (read-only `list_migrations` on the hosted project): all 27 repository migrations are applied (the 27th, `task_management`, on 2026-12-29).** Hosted version stamps by repository file:

| Repository file | Hosted version |
|---|---|
| `0001`..`0004` | `20261130115433`, `...115448`, `...115503`, `...115516` |
| `20261130121006_revoke_client_truncate` | `20261130121006` |
| `20261202145926_analysis_windows_findings` | `20261202145926` |
| `20261203105755_activity_windows` | `20261203105755` |
| `20261204`..`20261210` (hub, monitoring x3, tasks_reviews, portfolio, classroom_roles) | `20261205050613`, `050657`, `050726`, `050810`, `051028`, `051052`, `051116` |
| `20261211000000_workspace_admin` | `20261205055212` |
| `20261212000000_join_by_code` | `20261205065829` |
| `20261213000000_live_board`, `20261214000000_live_evidence` | `20261205104711`, `20261205104612` |
| `20261215000000_task_time` | `20261219105348` |
| `20261216`..`20261221` | `20261223192702`, `192851`, `192910`, `192912`, `192941`, `193004` |
| `20261222000000_dashboard_overview` | `20261227060545` |
| `20261229000000_task_management` | `20261229163006` |

Re-check with the Supabase dashboard (Database -> Migrations) or `supabase migration list` before relying on this after later changes.

**Known inconsistency - do not run `supabase db push`.** Repository files `0001`-`0004` have versions `0001`-`0004`, but the hosted project recorded them as timestamps (`20261130115433`, `...115448`, `...115503`, `...115516`). A rename was proposed in `docs/history/status.md` ("Migration history") and is awaiting approval. Hosted versions of later migrations are the *application time*, not the file prefix (e.g. `20261222...` is `20261227060545_dashboard_overview` there).

**Rules for a new migration**
1. File name `YYYYMMDDHHMMSS_short_name.sql`, later than the last file.
2. One transaction per file; idempotent where possible (`if not exists`, `create or replace`).
3. Every new function: `security definer`, `set search_path = ''`, explicit caller check first, schema-qualify everything (`public.tasks`), then `revoke all on function ... from public; grant execute ... to authenticated;`.
4. Every new table: `enable row level security`; grant nothing to clients unless there is a deliberate policy.
5. Add `supabase/tests/<topic>_isolation.sql`: positive cases and refusals for peer, other tenant, no employee record, anonymous; add it to `supabase/tests/run_local.sh`. Prove the tests can fail with a "deliberate weakening" (comment the check out, see the test fail).
6. Update `docs/api/api_doc.md` and the `*_CONTRACT.md`.
7. **Do not apply to the hosted project without the owner's explicit approval.** Applying is done by a person (dashboard SQL editor or the Supabase MCP `apply_migration`), never by the portal.

## 4. Running the SQL tests

```sh
sh supabase/tests/run_local.sh     # builds throwaway PostgreSQL 18 databases from the migrations ("current" and "latest") and runs every *_isolation.sql
sh supabase/tests/run_pg17.sh      # the same on PostgreSQL 17
make db-test                       # wrapper
```
Needs PostgreSQL server tools (`PGBIN`, default `/usr/lib/postgresql/18/bin`). Nothing remote is touched. `tests/local_stub.sql` stands in for Supabase's `auth` and `storage` schemas and roles.
`task_board_upgrade.sh` proves the upgrade path for data created before the board migration.

## 5. Synthetic data

`docs/supabase/records/FIXTURES.md` lists the synthetic rows created on the hosted project for verification (kept; any delete must be scoped to the listed ids). Local demo data is generated by `web/dev/seed.sql` (users maya, eli, ana, sam, olive, nina; passwords are random and written to `/tmp/hub-demo/passwords.json` or `.local/passwords.json`, mode 0600).

## 6. Open product decisions that affect the schema

Listed with the work they block in `docs/pending.md` (sections A to G): creator on tasks, drafts, comments, attachments, categories for apps/sites, flagged-time exclusion, screenshot delete, cross-workspace messages, organisations/seats/billing (G; shared database kept, per-tenant databases rejected), data retention and consent text (undecided; blocks real-employee rollout, `docs/history/handover.md` "Blockers").
