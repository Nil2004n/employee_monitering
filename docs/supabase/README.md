# supabase/ - database, contracts and tests

| Path | What |
|---|---|
| `migrations/` | the schema, in order. Append-only; see `docs/supabase/DATABASE.md` for rules and hosted status |
| `tests/` | SQL isolation tests (`*_isolation.sql`), run by `tests/run_local.sh` (PostgreSQL 18) and `run_pg17.sh` on throwaway local databases. `local_stub.sql` imitates Supabase's `auth`/`storage` |
| `*_CONTRACT.md` and friends | one document per feature: the rules it promises, who may do what, what it deliberately does **not** do, how it was verified |

Start with `docs/api/api_doc.md` (every function), then the contract of the area you are changing.

## Contracts: current, read these

| File | Feature |
|---|---|
| `docs/supabase/contracts/HUB_CONTRACT.md` | first workspace hub (announcements, people). Its roles part is superseded by `docs/supabase/contracts/WORKSPACE_ADMIN.md` |
| `docs/supabase/contracts/WORKSPACE_ADMIN.md` | **current roles** (Owner/Admin/Collaborator), sign-up, workspaces, invitations, ownership transfer, monitoring access |
| `docs/supabase/contracts/CLASSROOM_ROLES.md` | class code (join code) rules; roles part superseded by `docs/supabase/contracts/WORKSPACE_ADMIN.md` |
| `docs/supabase/contracts/MONITORING_CONTRACT.md` | sessions, breaks, timesheets, who may read what (`mon_can_read`) |
| `docs/supabase/contracts/SCREENSHOTS.md` | screenshot behaviour, states, retention, private viewing |
| `docs/supabase/contracts/ACTIVITY_CONTRACT.md` | app usage, idle time, input recency, browser domains |
| `docs/supabase/contracts/RATING_CONTRACT.md` | activity-based rating (policy driven) |
| `docs/supabase/contracts/ANALYSIS_CONTRACT.md` | on-device log analysis: result schema, rules, limits (what the logs do **not** establish) |
| `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md` | one-minute evidence batches during a running session, receipt times |
| `docs/supabase/contracts/TASK_MANAGEMENT_CONTRACT.md` | task edit and delete, per-workspace numbers, comments, drafts, assignees add/remove, creator, job title |
| `docs/supabase/contracts/TASKS_CONTRACT.md` | tasks, submissions, private reviews, task time, priority/estimate, statuses/board, assignees, history, workspace archive/delete |
| `docs/supabase/contracts/PORTFOLIO_CONTRACT.md` | private profile and opt-in public portfolio |
| `docs/supabase/contracts/NOTIFICATIONS_CONTRACT.md`, `docs/supabase/contracts/MESSAGES_CONTRACT.md`, `docs/supabase/contracts/ACCOUNT_SEARCH_CONTRACT.md`, `docs/supabase/contracts/DASHBOARD_CONTRACT.md` | the Dec 2026 features: notifications, direct messages, display name + global search, dashboard summary + cross-workspace lists |

## Verification and history records (read only when you need the evidence trail)

| File | What |
|---|---|
| `docs/supabase/records/FIXTURES.md` | synthetic rows that exist on the hosted project (do not delete outside the listed ids) |
| `docs/supabase/records/PHASE_A_VERIFICATION_20261203.md`, `docs/supabase/records/LIVE_VERIFICATION_PACKET_PHASE2B.md` | the executed live check of the activity migration and its approved plan |
| `docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md`, `docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md` | prepared (not run) hosted-verification plans for the portal |
| `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md` | release packet for the live-evidence migration |
| `docs/supabase/records/HOSTED_API_CHECK_20261227.md` | the read-only API check after the dashboard migration |
| `docs/supabase/records/MIGRATION_PREFLIGHT_20261203.md`, `docs/supabase/records/MIGRATION_DIFF_option_b.diff` | preflight and hardening diff for the activity migration |
| `docs/supabase/records/CLOCKIN_EVENTS_FIX.md` | fix record: a new session inherited the previous session's events |
| `docs/supabase/records/IN_SESSION_UPLOAD_PROPOSAL.md` | proposal behind the optional upload-during-session feature |

## Rules of thumb

- A new feature gets a migration, an isolation test, a contract section and an entry in `docs/api/api_doc.md`.
- Hosted project: `peicgddznzeumuftieok`. Applying a migration there needs the owner's explicit approval.
- Do not run `supabase db push` (version-name mismatch for `0001`-`0004`, see `docs/supabase/DATABASE.md`).
