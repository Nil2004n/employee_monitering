# handover.md — Phase 2 in progress

Done: Milestone E (independent agent) — see status.md. Baseline commit
`c76dbd6`. Next: Milestone F (automatic synchronization).

---

# handover.md — Phase 1 CLOSED → Phase 2 (concise handover)

Phase 1 is IMPLEMENTATION COMPLETE; LIVE INTEGRATION VERIFICATION PENDING.
No Phase 2 work has begun. No remote writes were made; no live success claimed.

## Repo state at close (2026-11-30)
- Commit: `adf1825` ("Initial commit") — the ONLY commit.
- Uncommitted changes: the ENTIRE Phase 1 implementation (all files below
  are untracked; nothing is staged or modified in HEAD):
  `.gitignore`, `README.md`, `config/`, `handover.md`, `plan.md`, `pom.xml`,
  `scripts/`, `src/`, `status.md`, `supabase/`.
  (`target/` and `dist/` are git-ignored build outputs; `.mcp.json`
  predates Phase 1 work.) Nothing was committed, stashed, or reverted.
- Verify: `git log --oneline`, `git status --short`.

## What Phase 1 delivered (A–D)
- Shared `AgentService` (stable IDs, idempotent clock-out, break/resume,
  restart-safe sessions, no invented end times).
- GitHub PKCE login (memory-only tokens default; opt-in 0600 file),
  membership validation, pre-login sessions stay local-only.
- Outbox + explicit idempotent `upload` (sessions, events, telemetry
  batches, Storage objects + metadata); failure records with next actions;
  `upload.lock` against overlapping runs; corrupt files kept and reported.
- Collector: JDK CPU/RAM + Robot screenshots for bound RUNNING sessions;
  single-thread engine, `collector.lock` leadership, heartbeat-as-hint,
  recovery acknowledgement before a pre-existing session may record again;
  close dialogs that match reality (stop / separate continues / gap warning).
- Runnable dev tree `dist/xyz-agent-0.1.0-phase1-linux-x86_64/` (launchers,
  JavaFX jars, sample config, README.txt). Verified outside the repo.
- Docs: README (env, ordered setup checklist, commands, exit codes,
  troubleshooting), plan.md (close-out section), status.md (final record).
- Tests: 76/76 green (unit + mocked-HTTP + Xvfb UI + packaged-launcher runs).

## Collector limitation (preserved deliberately)
Foreground `xyz collect` or UI-hosted collection only. No daemon, no
service, no start-on-login, no auto-reconnect sync. Closing the UI stops
UI-hosted collection; reboot ends everything until a human restarts it and
acknowledges the interruption. Heartbeat is hint-only.

## Pending Phase 1 live checks (human-gated; NOT Phase 2)
Setup: enable GitHub provider → allow-list `http://127.0.0.1:43721/callback`
→ apply migrations `0001`→`0002`→`0003` (authorization required) → sign up
test user, copy Auth UUID → seed tenant/`TEST-WS`/employee/membership →
local `xyz.properties` (publishable key only).
Then: real login → session/event upload → telemetry upload → screenshot
upload + `fetch-shot` checksum → retry-no-dup → second-identity 403/empty.
Full order and assertions: status.md §C.

## Phase 2 (not started)
1. Independent background-agent execution (daemon/service, supervision,
   start-on-login) to replace foreground/UI-hosted collection.
2. Automatic reconnect synchronization with backoff (keep explicit-upload
   conflict semantics).
3. Stronger reboot recovery: fsync/journaling, crash-mid-write repair,
   stale-lock/heartbeat reconciliation.
4. Protected/encrypted offline storage: OS keyring, encrypted evidence
   at rest (replaces memory-only/0600 dev modes).
5. Remaining collectors (GPU/process/network) behind the Sensor boundary.
6. Windows/macOS packaging + capability parity, signing, auto-update,
   production installers (dist/ is a dev tree).
7. Manager/operations surfaces per the eight-phase plan.

## Do not (standing rules, carried forward)
- Report mocked tests as live verification.
- Commit secrets, `xyz.properties`, `auth.json`, `target/`, `dist/`, /tmp keys.
- Apply migrations or seed the remote project without explicit authorization.
- Capture a real personal desktop for testing; Xvfb synthetic only.
