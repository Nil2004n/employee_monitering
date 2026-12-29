# docs/history/handover.md — Phase 2 closeout → Phase 2B / Phase 3

> **Orientation (2026-12-29):** this file is a dated hand-over from the end of Phase 2 and is kept for its **blockers and approval gates**. Its test counts and some state lines are older than the code. For the current picture start at `README.md` (documentation map), `docs/ARCHITECTURE.md`, `docs/DEVELOPMENT.md` and `docs/api/api_doc.md`; the to-do list is `docs/pending.md`.

State: IMPLEMENTATION COMPLETE; LINUX AND LIVE UPLOAD PATH VERIFIED; REAL-ACCOUNT
SIGN-IN, WINDOWS/macOS AND THE LISTED LIVE GAPS PENDING. The **log-monitoring and
on-device analysis milestone is closed** (2026-12-02): Linux local/mock tests and
executed live upload, isolation and replay checks passed, with the remaining gaps in
`docs/history/status.md`. Branch `main`, pushed to `origin/main` (GitHub Actions CI runs Linux and Windows; see `docs/history/status.md`). `.mcp.json` is
intentionally untracked. **Windows is experimental** (runner evidence only, not a real desktop): `docs/agent/installation.md` section 7 and `docs/platforms/cross_platform_implementation_status.md`. **Phase 2B (remaining endpoint features) is in progress (work-activity evidence, `docs/history/plan.md`); Phase 3 has not been started.**

## Blockers
Before real employees use it:
1. Email and password sign-in works through the application with the owner's
   real account (workspace `DEV-WS`); that account's password is weak and should
   be replaced. A full clock-in → upload → refresh session with it has not yet
   been run.
2. Each target OS other than Linux/X11 is unrun.
3. Data retention, disclosure and consent are undecided.
4. The GitHub provider is still enabled on the project (dashboard action,
   README §7). Open sign-up is intentionally left for the Phase 3 employee
   sign-up page; this tool has sign-in and clock-in only.

Before Phase 3 manager features (see also `docs/history/plan.md`, stages 3a-3b):
5. No manager role or read policies exist.
6. Employees can edit their own records, including their analysis windows and findings (see below).
7. A screenshot row may point at a colleague's object: validate that
   `object_path` starts with the owner's auth UID and session, in the database,
   before any viewer trusts it.

Before using the Supabase CLI against the project:
8. Rename migration files `0001`–`0004` to the remote versions (`docs/history/status.md`);
   no `db push` until `migration list` matches.

## Day-to-day (see README)
`make start`, then `keyring login you@example.com`, `keyring clock-in DEV-WS`,
`keyring status`, `keyring clock-out`; `keyring monitor on|off|status` and
`keyring findings` for log monitoring. Tests: `make test` (217) and
`make db-test`. Package: `make package`; `make link` puts `keyring` on the PATH.

## Release candidate (2026-12-05): live evidence, IST, screenshot viewing - awaiting approval
`20261214000000_live_evidence.sql` is APPLIED to the hosted project (2026-12-05, owner-approved). `20261213000000_live_board.sql` is also APPLIED (owner-approved). Still prepared, **not performed**:  to the hosted project; deploy web; ship agent; run the synthetic pilot. Exact files, checksums, order, expected effects, pilot, stop conditions and recovery: `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`. Contract: `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`. Local test commands: `make test` (Java), `sh supabase/tests/run_local.sh` and `run_pg17.sh` (SQL), `web/dev/run_checks.sh` (HTTP, Chromium, hosted-mode mocks, IST and evidence unit tests), `node extension/test/journey.mjs` (real Chromium/Firefox extension journeys; needs `mvn -q compile` first), `sh scripts/test-live-consent.sh` (consent prompts). Real-employee rollout stays gated on notice/consent, retention rules, verified hosted access and platform support.

## Awaiting approval (prepared, not performed)
- The file rename in item 7.
- Deleting the synthetic data (`docs/supabase/records/FIXTURES.md`, including "Added for the analysis
  check"); currently kept. Scope every delete to the listed IDs.
- A migration revoking MAINTAIN (and REFERENCES, TRIGGER for `anon`) on the 10 older tables.

## Deferred improvements (not blocking)
Foreign-key indexes; `(select auth.uid())` in policies; revoke client
REFERENCES/TRIGGER/MAINTAIN; leaked-password protection; device ownership
checks; server-side "upload complete" flag; retention for local
`outbox/uploaded/` and `quarantine/`; Wayland capture; more GPU and location
sources; a repeatable live-check harness in the repo; signing and installers.

## Employee editability: the contract Phase 3 inherits
With their own token an employee may update their sessions, events, telemetry,
screenshot rows and files and observations, and insert backdated records; they
may not delete, or touch a colleague's records. Idempotent upload **depends** on
UPDATE. So present data as self-reported until the server enforces integrity.
Options to decide in Phase 3, not implemented: ingestion through a server
function that makes accepted records immutable (identical replays succeed,
differing ones are rejected); database triggers doing the same; or an
append-only audit of every change plus server receive times.

## Log monitoring (2026-12-02; milestone closed)
Closed with the status recorded in `docs/history/status.md` ("Milestone closed"). **Phase 3 reads these results:
start with `docs/supabase/contracts/ANALYSIS_CONTRACT.md`.** The Phase 3 screens (manager web platform; employee
read-only area; session and time views, telemetry, screenshots, analysis findings) must keep three things
visibly apart:
1. *Technical device and application observations* (crashes, restarts, resource pressure, connectivity,
   suspend), shown as observations with their evidence quality and limitations.
2. *Monitoring gaps and unavailable sources* (`LOG-COVERAGE-*`, `LOG-SOURCE-UNAVAILABLE`,
   `LOG-DROPPED-EVENTS`, partial windows, coverage below 1): missing data is never "no problems".
3. *Employee output*, which these logs do **not** establish. `LOG-OUTPUT-NOT-AVAILABLE` says so; no score,
   rank or efficiency figure may be derived from them.
Findings are device-reported and owner-editable (an owner can edit their own rows and can re-attach a
finding to another window of the same session), not tamper-proof; label them accordingly.

Entry points: `analysis/AnalysisWorker`
(gating, windows, persistence), `analysis/JournalSource` (adapter),
`analysis/Rules`, `AppContext.onSessionClosed` (finalizes before the outbox
snapshot, so upload cannot race it), `Uploader.uploadAnalysis`. Migration
`20261202145926` is **applied** (2026-12-02) and the live checks are in `docs/history/status.md`. Rules to keep for log analysis: no score or ranking (the F5 activity-based rating is a separate, owner-approved feature), no inference
from low CPU or missing logs, raw text never leaves `JournalSource`/the parser,
new approved identifiers only by the employee's config.

## Code map
| Package | Responsibility |
|---|---|
| `daemon` | agent process, local protocol, status report, launcher |
| `cli`, `ui` | clients |
| `agent` | session state machine and `session.json` |
| `collect`, `collect.probe` | scheduler, evidence store, sensors, probes |
| `analysis` | log sources, rules engine, windows, worker, monitoring consent |
| `activity` | idle-time sources, activity engine, consent, worker (Phase 2B-1) |
| `sync` | outbox, uploader, sync worker |
| `auth` | Supabase client, sign-in, membership cache |
| `secure` | OS key store and encryption |
| `platform` | login startup files |
| `util` | durable writes, process locks, JSON |

## Rules to keep
- Only the agent collects; clients send commands. Clock-out stays local.
- Never take a file lock except through `ProcessLock`.
- No silent resume after interruption; no invented coverage.
- Delete local evidence only after server confirmation.
- No plaintext fallback for tokens or evidence; never auto-replace a lost key.
- Mock or harness results are not live verification.
- No remote writes without approval. Applied migrations are never edited.

## Server contract for Phase 3 (deployed 2026-11-30)
Tables: `tenants`, `workspaces`, `employees`, `workspace_members`, `devices`,
`work_sessions`, `session_events`, `telemetry_samples`, `screenshots`,
`observations`; private bucket `evidence`, paths `<authUid>/<sessionId>/<shot>.jpg`.
- Worked time derives from `session_events` (`CLOCK_IN`, `BREAK_START`,
  `RESUME`, `CLOCK_OUT`); `RECOVERY_ACK` marks a recorded gap. A gap in samples
  is unknown, never inactivity. Device time is untrusted.
- A session can be present while its evidence is still arriving.
- `observations.data` keys carry units; status may be UNSUPPORTED, DENIED or
  FAILED; process data is a top-15 snapshot.
- Employees read only their own rows. `service_role` currently has no table
  data privileges: a server component will need explicit, narrow grants.
  Never put a service key in a browser. Serve screenshots only by authorized,
  short-lived access.

## Agent: screenshots and in-session upload (2026-12-05)
Screenshot consent is now `screenshots/3` (states who can read the images; old opt-ins are not honoured until re-acknowledged: `keyring screenshots on`). Rebuild and restart the installed agent (`sh scripts/dist.sh`, `keyring restart`) to run the new code; screenshots are currently OFF on this machine. Optional in-session upload is a PROPOSAL only: `docs/supabase/records/IN_SESSION_UPLOAD_PROPOSAL.md` (needs the owner's decisions, its own task, a hosted-verification packet and approvals).

## Hosted connection (2026-12-05)
`npm run dev` = frontend only, browser direct to the hosted project; config in `web/supabase.public.js` (holds the real publishable key, supplied by the owner). Open items for the owner: hosted Auth has open sign-up (any confirmed account can create an organisation and workspace), the Auth Site URL / redirect list should include the origin you use (http://127.0.0.1:8787), and no hosted workspace has an Owner yet.

## Local development (2026-12-05)
Local-database demo: `npm ci`, then once `npm run db:start && npm run db:setup && npm run db:seed`, then `npm run dev:local` (`docs/web/overview.md`; plain `npm run dev` is the hosted frontend). Migration `20261211_workspace_admin` (Owner/Admin/Collaborator, invitations, sign-up, monitoring separation) IS applied hosted (2026-12-05, see `docs/history/status.md`); no hosted workspace has an Owner yet (backfill needs a per-workspace decision, `docs/supabase/contracts/WORKSPACE_ADMIN.md`). New web JS files must be added to both renderers (`render.py`, `render.mjs`; parity-tested), `serve_static.py` and `gateway.py` (legacy rehearsal only).

## Hosted state (2026-12-05)
All seven Phase 3 migrations (hub through classroom roles) are APPLIED to the hosted project; see `docs/history/status.md`. Pending: assign the first Owner teacher per workspace (all 9 memberships are students), workspace timezones (default UTC), and a hosted verification run. The hosted-test build config is built with `npm run build:hosted-test` (needs `HUB_PUBLISHABLE_KEY`); the demo still runs on the local database.

## Phase 3 local state (2026-12-03)
3a to 3d exist locally in `web/` and `supabase/` (see `docs/history/status.md` "Phase 3 local completion"); five migrations are prepared and **unapplied**. Launch: `sh web/dev/up.sh`; stop: `web/dev/down.sh`; all checks: `web/dev/run_checks.sh`, `supabase/tests/run_local.sh`, `supabase/tests/run_pg17.sh`.
Next, in order, each needing approval: Phase 3a packet 2a (A to E), then the drafted 3b, 3c, 3d scopes. Do not start Phase 4. Keep `.mcp.json` untracked and `key.txt` unopened. New web JS files must be added to `dev/render.py`, `dev/serve_static.py` and the gateway allow-list.

## Phase 2B and Phase 3: instructions for the next implementer
Read `docs/history/plan.md` first (phase table, Phase 2B, constraints, stages 3a-3d). Phase 3a exists locally in `web/` (see `docs/web/README.md`, `docs/supabase/contracts/HUB_CONTRACT.md`; migration prepared, not applied); Phase 3b slice 1 (sessions and timesheets) is also local (`docs/supabase/contracts/MONITORING_CONTRACT.md`, migration prepared, not applied).
1. **Phase 2B-1** (F1-F6, work-activity evidence) is recorded in `docs/history/plan.md` with its privacy constraints and the
   reversal of the "no productivity score" decision for F5 only. The first slice (apps, idle, input recency) is implemented locally, see `docs/supabase/contracts/ACTIVITY_CONTRACT.md` (migration prepared, not applied). Next in the owner's order: F2 domains (optional), F5 rating on synthetic
   policies, F6 screenshots. Verification debt (`docs/history/status.md`, "Pending") is separate.
2. **Resolve before building:** the owner's confirmation of "companies first, `workspace_type` reserved";
   web project hosting and framework; and the privacy, consent, retention and local-law review, which is an
   **unresolved prerequisite** to monitoring real people.
3. **Order of work:** 3a workspace hub → 3b monitoring views → 3c tasks and review → 3d portfolio.
   Git and PR linking is Phase 5; project administration is Phase 4.
4. **Start 3a from the existing model:** `workspace_members` has no role; add the minimum (a role on the
   membership) and a join credential separate from `workspaces.code`. Policies come first and are tested
   locally with `supabase/tests/run_local.sh` style SQL before any remote step.
5. **Proposed location of the web project (not created):** a `web/` directory in this repository, so
   migrations in `supabase/` and the contract documents stay next to it; the Java agent stays untouched.
   A separate repository is the alternative if the owner wants separate release control.
6. **Code map pointers:** server contract below and `docs/supabase/contracts/ANALYSIS_CONTRACT.md`; the agent writes with
   `sync/Uploader` and `auth/SupabaseClient`; read formats are in `collect/Observation`, `collect/TelemetrySample`
   and `analysis/Finding`, `analysis/WindowRecord`.
7. **Display rules the web layer must keep:** findings are device-reported and owner-editable; logs do not
   establish output (reviewed submissions do); uploads arrive after clock-out, so show observation time and
   upload time separately and never call someone offline because data is stale; no score, rank or
   leaderboard; no cross-platform verification claim.
8. **Housekeeping:** the gitignored `key.txt` in the repository root was not opened; the owner should check
   whether it is needed or holds a secret.
9. Still needed in parallel: reconcile migration filenames (needs approval), create a real employee user and
   verify `keyring login`, upload and refresh with it, disable open sign-up, and run the verification debt.

`0005` (client TRUNCATE revoke) was applied and the live upload and
cross-tenant checks passed again afterwards.
