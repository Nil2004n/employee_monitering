# plan.md — eight-phase plan and checklists

> Phase 1 text below is historical; its live checks were largely completed in
> Phase 2 (see status.md).
>
> **PHASE 1 CLOSED 2026-11-30: IMPLEMENTATION COMPLETE — LIVE INTEGRATION
> VERIFICATION PENDING.** All Milestone A–D work is implemented and locally
> verified (`mvn test`: 76 run, 0 failures). No live Supabase writes were made;
> no live success is claimed. Remaining Phase 1 items are human-gated live
> acceptance checks (see status.md §C). No Phase 2 work begins here.

> Note (discrepancy record): the repo contained no prior plan/status/architecture
> docs, only `LICENSE`, `.mcp.json`, `.claude/`. This file starts the plan from the
> Phase 1 owner prompt. Java replaces C++; JavaFX UI is included from Phase 1.

## Phases

1. **Phase 1 — first working Java employee app + Supabase uploads** (this file's checklist).
   Milestones: A buildable app + UI + shared agent + local clock in/out;
   B auth + workspace/device + session upload; C CPU/RAM + screenshot capture/upload;
   D break/resume + retry + restart behavior + runnable package.
2. **Phase 2 — independent agent, auto sync, recovery, protected storage, collectors, platforms.**
3. **Phase 3 — manager and employee websites.**
4. **Phase 4 — workspace/project administration.**
5. **Phase 5 — Git/project integrations.**
6. **Phase 6 — analytics and Bedrock reports.**
7. **Phase 7 — super-admin and billing.**
8. **Phase 8 — production hardening, signing, auto-update.**

## Endpoint milestone — local log monitoring and on-device analysis (2026-12-02) — CLOSED
Implementation complete; Linux local/mock tests and executed live upload, isolation and replay checks
passed; remaining verification gaps are listed in `status.md`. Next: Phase 3.
- [x] A: Linux journal adapter, cursors, rotation, boot change, oversize/malformed, bounded queues, RUNNING-only gating.
- [x] B: deterministic rules, windows (5 s refresh, 60 s final, partial at break/clock-out/stop), explainable findings, no score.
- [x] C: encrypted local persistence, outbox upload (delayed until clock-out), migration and RLS tests (local, then live).
- [x] D: `keyring monitor` / `keyring findings`, window controls, docs.
- [x] Apply the migration remotely (`20261202145926`) and verify a live upload and isolation (partly: see `status.md` for what was not run).
- [ ] Open-session upload (needs an uploader for open sessions).
- [ ] Windows Event Log and macOS unified-log adapters.
- [ ] Manager view of these results (Phase 3; see `handover.md` for what the views must keep apart).
- [ ] Open verification: genuine non-`adm` account; live system-journal coverage; Windows/macOS; live inserts into older tables by a peer.

## Phase 2 checklist — closed out 2026-11-30 with verification pending

- [x] E: independent agent, clients, recovery, startup adapters (Linux).
- [x] F: automatic sync, backoff, partial state, offline authorization.
- [x] G: durable writes, encryption, migration, interruption handling (Linux).
- [x] H: collectors, screenshot checks, bundled packaging (Linux).
- [x] Live: migrations applied; upload, retrieval, replay, refresh, revocation,
      cross-tenant isolation.
- [x] Closeout: schema/history compared; same-workspace isolation (local);
      TRUNCATE fix prepared; fixtures inventoried.

- [x] `0005` applied; live upload and cross-tenant checks re-passed.

Blockers (pending)
- [x] Renamed to KeyRing; `keyring` command, `make` tasks, `make link`/`install`.
- [x] Sign-in is email and password only (browser OAuth removed 2026-12-02; it
      was exercised once live by the owner with GitHub on 2026-11-30).
- [ ] Real (non-test) employee account created, linked and used end to end.
- [ ] Live same-workspace isolation (needs approval).
- [ ] Windows and macOS runtime.
- [ ] Migration filename reconciliation for `0001`–`0004` (needs approval).

Deferred: performance advisor items, extra privilege revokes, Wayland, further
collectors, real login/reboot and suspend checks, signing (Phase 8).

## Phase 1 checklist

### Milestone A — buildable project, window, shared agent, local clock in/out
- [x] Maven project builds on dev OS (`mvn test`, `mvn package`).
- [x] Shared `AgentService` owns session state (`src/main/java/com/keyring/agent/`).
- [x] JavaFX window: sign-in stub, workspace field, clock in/out, break/resume,
      state + elapsed, collection/screenshot/connection/upload indicators, errors.
- [x] CLI (`keyring status|login|clock-in|break|resume|clock-out`) on same logic.
- [x] Local persistence (`~/.keyring-agent/session.json`, 0600) + file-lock coordination.
- [x] Duplicate clock-in rejected; clock-out idempotent; invalid break/resume rejected.
- [x] Restart reloads open session honestly (no invented stop time).
- [x] Window close explains background continuation; never auto clock-out.
- [x] UI + CLI same-session proven (screenshot test under Xvfb).

### Milestone B — auth + provisioned workspace/device + session upload
- [x] Supabase browser sign-in (GitHub PKCE; removed 2026-12-02, email and password only) with state validation; memory-only
      tokens by default, explicit opt-in 0600 file mode (keyring = later hardening).
- [x] Membership fetch/cache; workspace validation at clock-in; pre-login sessions
      stay local-only and are never attributed on later login.
- [x] Migrations `0001` (tables) + `0002` (RLS least-privilege + grants) written,
      NOT applied (awaiting explicit authorization).
- [x] Upload path: authenticated PostgREST upserts (no second backend); stable
      client IDs; session boundaries + break events; retry-safe; failure keeps
      pending; local clock-out never waits; last upload tracked.
- [x] Mocked tests: config/auth/cancel/failure, unauthorized workspace, payload
      fields, duplicate retry, failure-then-retry, offline clock-out, multiple
      pending, pre-login skip, other-user denial mapping.
- [ ] LIVE (blocked on human setup): enable provider, apply migrations, provision
      tenant/workspace/employee/device, real browser login, one uploaded session,
      retry-no-dup, other-user RLS denial.

### Milestone C — CPU/RAM + screenshots
- [x] CPU/RAM sampler (JDK MXBean; fraction 0-1 + bytes; unavailable=null, never
      zero; 5s default) behind a `Sensor` interface; single-thread engine.
- [x] Screenshot boundary + Robot provider (display enum/selection, JPEG 0.7,
      sha256, DENIED/UNSUPPORTED/FAILED states, one capture at a time);
      300s RUNNING-time default; Linux/Xvfb tested, others explicitly pending.
- [x] Boundaries: RUNNING-only; break pauses + resets shot clock; clock-out
      stops; stale/post-cutoff captures discarded; no blank images as evidence.
- [x] Local evidence: per-session jsonl + JPEGs under home dir (0600/0700),
      storage cap with visible error, survives restart, cleared only on
      confirmed full upload.
- [x] Upload: telemetry batch + object (x-upsert) + metadata upserts; partial
      failures keep pending; retry dedups; only confirmed shots shown available.
- [x] Migration `0003` (telemetry/screenshot RLS, screenshot bindings, private
      `evidence` bucket + storage policies) written, NOT applied.
- [x] Mocked tests (31 new): sampling boundaries, stale rejection, unavailable
      sensors, denial states, bindings/units, restart persistence, dup retry,
      partial failures, 403 mapping. Local demo: real sensor + real Xvfb
      captures (7+6 samples, 2 JPEGs verified, 0 during break/clock-out).
- [ ] LIVE (blocked on human setup): apply `0003`, upload telemetry + shots,
      verify metadata + authorized retrieval + isolation with a second identity.

### Milestone D — resilience + package
- [x] Upload status: idle/in-progress/failed/ok, last failure + next action,
      per-session confirmed-vs-pending; no total success after partial failure.
- [x] Overlapping uploads refused via `upload.lock` (stale-safe, OS-released).
- [x] Restart/recovery: unfinished sessions keep real start, no invented end;
      collection pauses until explicit `KeyRing recover`/UI acknowledgement; gap
      explicitly not coverage; clock-out clears; corrupt snapshots/state kept
      and reported, never silently deleted.
- [x] Close dialogs match reality (own collector stops / separate continues /
      no-collector warning) with Cancel; RUNNING-without-collector warning.
- [x] Runnable dev distribution `dist/keyring-agent-<v>-linux-x86_64/` (launchers
      forward args, work outside repo, Java 21+ check, no secrets).
- [x] Tests: 76 run, 0 failures (18 new D tests); controlled local demo
      (failure → restart → retained pending → truthful status → recover).
- [ ] LIVE (blocked on human setup): browser auth, session + telemetry +
      screenshot upload, authorized retrieval/checksum, retry-no-dup,
      cross-user RLS denial against deployed policies.

### Out of scope for Phase 1
Dashboards, workspace admin UI, git/PM integrations, ML/anomaly reports, billing,
super-admin, full telemetry, auto-update, K8s/Kafka/multi-service backends.

## Phase 1 close-out (2026-11-30)
- Implementation: COMPLETE (Milestones A–D, 76/76 tests, dev package built).
- Live integration verification: PENDING (human-gated; checklist in status.md §C).
- Pending live acceptance checks (Phase 1, not Phase 2): real login;
  session/event upload; telemetry upload; screenshot upload + authorized
  retrieval; retry without duplication; cross-user access rejection.
- Phase 2 owns: background daemon/service, auto-reconnect sync, crash-safe
  storage, keyring, remaining collectors/platforms, signing/updates,
  dashboards (see handover.md). Phase 2 has not begun.
