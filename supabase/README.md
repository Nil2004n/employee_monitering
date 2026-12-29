# supabase/ - database, contracts and tests

| Path | What |
|---|---|
| `migrations/` | the schema, in order. Append-only; see `../docs/DATABASE.md` for rules and hosted status |
| `tests/` | SQL isolation tests (`*_isolation.sql`), run by `tests/run_local.sh` (PostgreSQL 18) and `run_pg17.sh` on throwaway local databases. `local_stub.sql` imitates Supabase's `auth`/`storage` |
| `*_CONTRACT.md` and friends | one document per feature: the rules it promises, who may do what, what it deliberately does **not** do, how it was verified |

Start with `../api_doc.md` (every function), then the contract of the area you are changing.

## Contracts: current, read these

| File | Feature |
|---|---|
| `HUB_CONTRACT.md` | first workspace hub (announcements, people). Its roles part is superseded by `WORKSPACE_ADMIN.md` |
| `WORKSPACE_ADMIN.md` | **current roles** (Owner/Admin/Collaborator), sign-up, workspaces, invitations, ownership transfer, monitoring access |
| `CLASSROOM_ROLES.md` | class code (join code) rules; roles part superseded by `WORKSPACE_ADMIN.md` |
| `MONITORING_CONTRACT.md` | sessions, breaks, timesheets, who may read what (`mon_can_read`) |
| `SCREENSHOTS.md` | screenshot behaviour, states, retention, private viewing |
| `ACTIVITY_CONTRACT.md` | app usage, idle time, input recency, browser domains |
| `RATING_CONTRACT.md` | activity-based rating (policy driven) |
| `ANALYSIS_CONTRACT.md` | on-device log analysis: result schema, rules, limits (what the logs do **not** establish) |
| `LIVE_EVIDENCE_CONTRACT.md` | one-minute evidence batches during a running session, receipt times |
| `TASKS_CONTRACT.md` | tasks, submissions, private reviews, task time, priority/estimate, statuses/board, assignees, history, workspace archive/delete |
| `PORTFOLIO_CONTRACT.md` | private profile and opt-in public portfolio |
| `NOTIFICATIONS_CONTRACT.md`, `MESSAGES_CONTRACT.md`, `ACCOUNT_SEARCH_CONTRACT.md`, `DASHBOARD_CONTRACT.md` | the Dec 2026 features: notifications, direct messages, display name + global search, dashboard summary + cross-workspace lists |

## Verification and history records (read only when you need the evidence trail)

| File | What |
|---|---|
| `FIXTURES.md` | synthetic rows that exist on the hosted project (do not delete outside the listed ids) |
| `PHASE_A_VERIFICATION_20261203.md`, `LIVE_VERIFICATION_PACKET_PHASE2B.md` | the executed live check of the activity migration and its approved plan |
| `HUB_HOSTED_VERIFICATION_PACKET.md`, `PHASE3_HOSTED_VERIFICATION_DRAFTS.md` | prepared (not run) hosted-verification plans for the portal |
| `HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md` | release packet for the live-evidence migration |
| `HOSTED_API_CHECK_20261227.md` | the read-only API check after the dashboard migration |
| `MIGRATION_PREFLIGHT_20261203.md`, `MIGRATION_DIFF_option_b.diff` | preflight and hardening diff for the activity migration |
| `CLOCKIN_EVENTS_FIX.md` | fix record: a new session inherited the previous session's events |
| `IN_SESSION_UPLOAD_PROPOSAL.md` | proposal behind the optional upload-during-session feature |

## Rules of thumb

- A new feature gets a migration, an isolation test, a contract section and an entry in `../api_doc.md`.
- Hosted project: `peicgddznzeumuftieok`. Applying a migration there needs the owner's explicit approval.
- Do not run `supabase db push` (version-name mismatch for `0001`-`0004`, see `../docs/DATABASE.md`).
