# handover.md — Phase 2 → Phase 3

State: IMPLEMENTATION COMPLETE ON LINUX; live data and isolation checks
PASSED; browser sign-in and Windows/macOS verification PENDING. Read `status.md` first. Branch `main`, local commits only, nothing
pushed: `c76dbd6` Phase 1 baseline, `54211c9` E, `86f18c0` F, `b67fbd6` G,
`84a2848` H, then this documentation commit. `.mcp.json` is intentionally
untracked.

## Code map
| Package | Responsibility |
|---|---|
| `daemon` | agent process, local protocol, status report, launcher |
| `cli`, `ui` | clients |
| `agent` | session state machine and `session.json` |
| `collect`, `collect.probe` | scheduler, evidence store, sensors, probes |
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
- Mock results are not live verification. No remote writes without approval.

## Server contract for Phase 3 (deployed 2026-11-30)
Tables: `tenants`, `workspaces`, `employees`, `workspace_members`, `devices`,
`work_sessions`, `session_events`, `telemetry_samples`, `screenshots`,
`observations`; private bucket `evidence`, paths `<authUid>/<sessionId>/<shot>.jpg`.
- Worked time: derive from `session_events` (`CLOCK_IN`, `BREAK_START`,
  `RESUME`, `CLOCK_OUT`). `RECOVERY_ACK` marks a recorded gap, named in
  `reason`. Treat any gap in samples as unknown, never as inactivity.
- `clock_out_at` and events appear only after upload; a session can be present
  with its evidence still arriving. There is no server-side "complete" flag:
  add one if the website must distinguish this.
- `observations.data` keys carry units; `status` may be UNSUPPORTED, DENIED or
  FAILED; process data is a top-15 snapshot.
- Event times may carry a "clock moved backwards" note; device time is
  untrusted.
- Current RLS lets employees see only their own rows. Employees can also UPDATE
  their own session, event and evidence rows (needed for idempotent upsert), so
  records are not tamper-evident. Decide this before manager review is built.
- Manager read access needs a role model and new RLS and Storage policies,
  tested with cross-tenant denial. Do not use service keys in a browser.
- Screenshots must be served by authorized, short-lived access only.
- Data retention, employee-facing disclosure and consent (processes, location,
  screenshots) need decisions before real people are monitored.

## Next steps, in order
1. Enable GitHub sign-in (README §7) and verify browser login. Add a migration
   revoking TRUNCATE, indexing foreign keys and wrapping `auth.uid()`. Decide
   whether to remove the synthetic fixtures.
2. Run the platform checklist on Windows and macOS.
3. Phase 3: employee and manager websites against the verified schema.

Phase 3 has not been started.
