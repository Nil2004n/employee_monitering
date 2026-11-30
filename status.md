# status.md — Phase 2: IMPLEMENTATION COMPLETE ON LINUX — LIVE AND CROSS-PLATFORM VERIFICATION PENDING (2026-11-30)

Phase 2 is NOT fully verified. Supabase migrations were applied and live data
checks passed on 2026-11-30 (authorized); browser sign-in and Windows/macOS
remain unverified.

## Completion
| Milestone | Implemented | Verified here | Pending |
|---|---|---|---|
| E independent agent | yes | tests + Linux demo, transient systemd unit | installed autostart across logout/reboot; macOS/Windows |
| F auto sync | yes | tests, mock demo, live project | real mid-upload network loss |
| G recovery, protection | yes | tests + real GNOME Keyring (isolated session) | Keychain, DPAPI, KWallet, power loss, real suspend/disk-full |
| H collectors, packaging | yes (gaps below) | tests + packaged Linux x86_64 | other OS/arch, NVIDIA/AMD, GeoClue, Wayland |

## Platform and test matrix
| Platform | Unit/integration | Agent | Screenshots | Key store | Package | Autostart |
|---|---|---|---|---|---|---|
| Kali 2026.2 x86_64, X11 (Xvfb for captures) | 132/132 | pass | pass (synthetic) | real, isolated | pass | files verified; transient unit pass; real login NOT run |
| Linux Wayland | status logic only | not run | reported unsupported | - | - | - |
| Linux aarch64 | - | not run | - | - | profile only | - |
| Windows | command/parse logic only, on Linux | NOT RUN | NOT RUN | NOT RUN | NOT RUN | file content only |
| macOS x86_64/arm64 | command/parse logic only, on Linux | NOT RUN | NOT RUN | NOT RUN | NOT RUN | file content only |

Command: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -B test`
(Maven 3.10.0, JDK 21.0.11-ea) → 132 run, 0 failures, 0 errors, 0 skipped.

## Live verification (2026-11-30, authorized remote writes)
Applied: `0001`–`0004` as migrations `20261130115433_phase1_min_tables`,
`…115448_phase1_rls`, `…115503_phase1_evidence`, `…115516_phase2_observations`
(same statements as the repo files; some comments omitted). Repo filenames do
not carry these versions: reconcile before using `supabase db push`.

Fixtures (SYNTHETIC, still in the project): users `xyz-live-a@example.com` and
`xyz-live-b@example.com` in two tenants, inserted by SQL with random passwords
since discarded; workspaces `TEST-WS`, `TEST-WS-B`; 2 sessions, 4 storage
objects, 2 devices (one with this test machine's hostname and OS version).

Sign-in used the EMAIL password grant from a test harness, handed to the agent
over its normal local channel. The app itself offers only browser OAuth.

- [x] Membership lookup and workspace binding with a real token.
- [x] Real token refresh (agent given an expired token; server rotated it).
- [x] Packaged agent session: 5 events and times match local to the millisecond.
- [x] 19/19 telemetry rows; none during the break.
- [x] 3/3 screenshots (synthetic display): row and object sizes and sha256 match;
      `xyz fetch-shot` verified; local evidence removed after confirmation.
- [x] Observation upload (GPU "unsupported" from the agent; nested synthetic
      data from the harness).
- [x] Unreachable server keeps records; replay of an identical pending session
      leaves counts at 1 session, 2 events, 1 sample, 1 screenshot, 1 object,
      1 observation. (Unreachability was simulated with a dead address.)
- [x] Isolation, 46 checks: other tenant and anonymous read nothing from all 10
      tables; forged event/telemetry/observation/screenshot/session writes and
      object read/write/list denied; no public URL; owner cannot delete.
- [x] Server sign-out → refresh rejected → AUTH_REQUIRED, session kept pending.
- [ ] Real browser login (GitHub provider still disabled).
- [ ] A real network interruption during an upload.
- [ ] Isolation between two employees of the SAME tenant/workspace.
- Security advisor: only "leaked password protection disabled" (WARN).
- Performance advisor: 12 unindexed foreign keys (INFO); 18 policies call
  `auth.uid()` per row instead of `(select auth.uid())` (WARN).
- Found: `authenticated` holds TRUNCATE on all 10 tables (not reachable through
  the REST API, but not least-privilege). DELETE is not granted; anonymous reads
  are refused. Fix in a later migration (not written or applied).

## Platform checks still to run (each on a real machine)
1. `mvn test`, `java scripts/Package.java`; start the packaged agent.
2. clock-in → status → close window → samples continue → kill agent → restart →
   paused → `recover` → clock-out.
3. `xyz status` shows encryption on; files under `screenshots/` start `XYZ1`.
   Repeat with the key store locked.
4. Screenshot with each display selected; on macOS with Screen Recording
   permission both granted and denied.
5. `agent install`, log out, log in: agent running; reboot with an open session:
   paused. `agent uninstall`: profile intact.
6. Windows: a second local account cannot connect to the socket or read the
   profile. macOS: same.
7. Check each collector's values against the OS's own monitor.

## Known defects and limitations
- macOS without Screen Recording permission may capture only wallpaper/own
  windows; Java cannot detect this (only single-colour frames are rejected).
  Must be resolved or disproved before trusting macOS screenshots.
- Windows: no peer-credential check (directory ACL only); no crash supervision;
  location, DPAPI and counters never executed.
- Wayland capture, Intel/Apple GPU, macOS location, per-process network bytes:
  not implemented.
- Open sessions upload only after clock-out.
- Memory-only sign-in ends with the agent; collection then waits for sign-in.
- Session/outbox records are unencrypted; `outbox/uploaded/` and `quarantine/`
  grow without a retention limit.
- Retrying a partial session resends its telemetry (idempotent, not minimal).
- Encryption of old plaintext records runs at agent start or after `recover`.
  Replaced plaintext is not securely erased from the device.
- The storage cap is checked before writing, so it can overshoot by one record.

---

## Milestone E — independent agent: implemented, demonstrated on Linux (2026-11-30)
Behaviour:
- `xyz agent run|start|stop|status`: one long-running agent per profile
  (`daemon.lock`) owning the only collector (`collector.lock`).
- CLI and UI are clients over a Unix domain socket (0600, owner-only profile,
  peer-user check); no network listener. UI starts the agent if needed;
  closing it changes nothing.
- Without an agent: `clock-in`/`resume`/`recover` refuse; `clock-out`,
  `break`, `status`, `upload` work locally.
- Restart with an open session: collection paused until `xyz recover` / UI
  button, including while on break; stale acknowledgements are discarded.
- Samples/captures that finish after a break or clock-out are discarded.
- `xyz agent install|uninstall`: systemd user unit + XDG autostart (Linux),
  LaunchAgent (macOS), Startup-folder script (Windows).
Fixed Phase 1 defects:
- A `]`/`}` in a break reason made `session.json` unreadable (reproduced live);
  control characters broke JSONL lines and server JSON.
- In-flight captures could be stored after break/clock-out.
- The UI display selection never reached a running collector.
Verification: `mvn -B test` → 93 run, 0 failures (JDK 21.0.11, Kali, X11).
Demo (packaged dist, Xvfb :91, synthetic profile, MOCK server): UI open/close
with samples continuing; second agent and `xyz collect` refused (exit 3);
`kill -9` → restart → no samples until recover; transient systemd user unit
restarted the killed agent into the paused state; clock-out + upload.
Not verified: installed autostart across a real logout/reboot; macOS/Windows.

## Milestone F — automatic synchronization: implemented (mock server only)
- One upload owner in the agent (`SyncWorker`); `upload.lock` still guards CLI
  runs without an agent. Triggers: poll (10 s), clock-out, sign-in, `upload`.
- States: DISABLED, IDLE, SYNCING, OFFLINE, AUTH_REQUIRED, BLOCKED, RETRYING.
  Backoff 5 s doubling to 5 min with jitter on a monotonic clock; AUTH_REQUIRED
  does not retry and never opens a browser.
- All sessions' boundaries are sent before any evidence. Per session:
  pending / partial (`.partial` marker) / confirmed. Evidence is deleted only
  after full server confirmation; one unreadable image no longer blocks others.
- Offline authorization: cached membership authorizes clock-in and collection
  for `auth.offline-max-days` (default 7) after the server last confirmed it,
  refreshed every 6 h while online. A clock set back more than a day also
  expires it. Revocation is learned only when the device reaches the server.
- A session stamped at clock-in stays uploadable if the login lapsed before
  clock-out (previously it became permanently local-only).
Fixed Phase 1 defects found against the REAL project (read-only calls):
- `/auth/v1/settings` nests providers under `external`; the client looked at
  the top level, so login always reported "provider not enabled".
- PKCE exchange must be JSON `{auth_code, code_verifier}`; the client sent
  form data (real server: `bad_json`). The mock now enforces both shapes.
Verification: `mvn -B test` → 103 run, 0 failures. Demo (packaged, MOCK
server): HTTP 500 while clocking out → RETRYING → automatic upload after
recovery; row counts grew exactly once.

## Milestone G — recovery and protected storage: implemented
- Persistence stays file-based; every replaced record is temp + fsync +
  atomic rename + directory fsync; appends are flushed and survive a torn
  previous line. Damaged lines and unlisted images are moved to `quarantine/`
  after upload, never silently dropped. Corrupt `session.json`: operations
  report it; `xyz recover` moves it aside.
- AES-256-GCM (JDK) for telemetry lines, screenshot images and screenshot
  metadata, and for the persisted sign-in (`auth.enc`). One random key per
  profile in the OS key store (`secret-tool` / Keychain / DPAPI); only its
  fingerprint is in the profile. Missing, wrong or locked key: refuse, explain,
  delete nothing, never create a replacement over encrypted data. No plaintext
  fallback. Session/outbox records stay plaintext (0600) so clock-out never
  needs the key.
- Phase 1 plaintext evidence and `auth.json` migrate when the agent starts.
- Evidence stops at the storage cap (now includes telemetry) or below 100 MB
  free; clock-out is unaffected.
- Silence over 2 minutes between collecting ticks (suspend, stall, clock jump)
  requires acknowledgement; acknowledgements add a `RECOVERY_ACK` session
  event. Event times never run backwards.
Fixed Phase 1 defects: a pre-login session (or another employee's) could be
bound to whoever was signed in at clock-out; a closed session could be
overwritten by the next clock-in if queuing had failed.
Verification: `mvn -B test` → 123 run, 0 failures. Demo with a REAL GNOME
Keyring in an isolated D-Bus session (`secret-tool` 0.21.8 unpacked into a
temporary directory; not installed): plaintext migration, ciphertext on disk,
upload + checksum retrieval (MOCK server), locked keyring (commands stay under
1.2 s after fixing two blocking paths found by the demo), unlock.
Not verified: macOS Keychain, Windows DPAPI, KWallet, real power loss, real
disk-full, real suspend/resume.

## Milestone H — collectors and platforms: implemented; Linux/X11 verified only
- Optional collectors, one at a time off the sampling thread, RUNNING-only:
  processes (own user, name/pid/CPU %/RSS; no arguments), network interface
  byte counters (+ Linux TCP connection counts per own process, no addresses),
  GPU (NVIDIA / Linux amdgpu), location (opt-in; Windows service or Linux
  GeoClue demo client; macOS unsupported). Each reports OK / UNSUPPORTED /
  DENIED / FAILED with source and units. Not collected: payloads, keystrokes,
  clipboard, passwords, repository contents.
- Upload to a new `observations` table (migration `0004`, NOT applied). Until
  it exists, sessions with observations stay "partial" and are kept.
- Screenshots: Wayland reports unsupported; single-colour frames are rejected.
- Fixed: Linux memory use counted reclaimable cache as used (MemFree instead
  of MemAvailable).
- Packaging: `java scripts/Package.java` builds a jpackage app image with a
  bundled runtime on Linux, macOS or Windows (JavaFX classifier by OS profile).
- `0004` also narrows 0002/0003: sessions must match the caller's workspace and
  tenant; screenshots must belong to the caller's own session.
Verification: `mvn -B test` → 132 run, 0 failures. Packaged Linux x86_64 demo
(bundled runtime, no JAVA_HOME, Xvfb, real keyring, MOCK server). Migrations
0001-0004 applied to a LOCAL PostgreSQL 18 with stub auth/storage schemas:
cross-user reads empty, forged writes denied; without 0004 the cross-tenant
session and cross-session screenshot inserts succeeded. This is not proof
about the deployed project. systemd unit passes `systemd-analyze verify`.

---

# status.md — Phase 1 CLOSED 2026-11-30: IMPLEMENTATION COMPLETE — LIVE INTEGRATION VERIFICATION PENDING

No live Supabase writes were made; no live success is claimed. Mocked tests
are not proof of deployed RLS or Storage policies.

## Final verification (this closing pass)
- Command: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` +
  `export PATH="$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin:$PATH"`
  then `mvn test` → **76 run, 0 failures, 0 errors** (BUILD SUCCESS, ~10 s):
  7 AgentService · 9 Config · 6 AuthFlow · 6 Upload · 9 UploadC ·
  14 Collector · 5 EvidenceStore · 16 MilestoneD · 4 CloseMessages.
  Prior suites untouched, all green.
- Package: `mvn -q -DskipTests package` then `sh scripts/dist.sh` →
  `dist/xyz-agent-0.1.0-phase1-linux-x86_64/` (`bin/xyz`, `bin/xyz-ui`,
  `lib/xyz-agent.jar` + 3 JavaFX Linux jars, `conf/`, `README.txt`).
  Launchers verified from outside the repo (`/tmp`, `XYZ_HOME` set):
  CLI status/clock-in/upload-failure/recover/lock-refusal; UI under Xvfb
  with recovery warning, 0 exceptions.
- Tested environment: Kali GNU/Linux Rolling, XFCE/X11, JDK 21.0.11-ea
  (`/usr/lib/jvm/java-21-openjdk-amd64`; the default `java` 25 is a JRE
  without `javac` — build requires `JAVA_HOME` set), Maven 3.10.0 (wrapper
  cache), JavaFX 21.0.8 Linux, JUnit 5.11.4/5.13.4/6.0.3 (jupiter).
- Distribution requirements: Linux x86_64, installed Java 21+ JRE
  (launchers refuse older), X11 display for the UI. NOT self-contained
  (needs system Java); no installer/service/signing (later work).
- Secret sweep: clean — no service-role keys, tokens, private keys, or
  OAuth secrets in the tree (real publishable keys used only in /tmp).

## Foreground/UI-hosted collector limitation (preserved, by design)
No background daemon exists and none was added. Collection is hosted by a
`CollectorEngine` (single-thread, in-process): `xyz collect` runs one in the
foreground holding an exclusive `collector.lock` (a second refuses with the
owner pid); the UI hosts its own engine while open and becomes an observer
when the lock is held. Closing the window stops UI-hosted collection (Cancel
restarts it); only a separately running `xyz collect` continues; stopping it
stops collection. Heartbeat is a liveness hint, never proof. Unfinished
sessions resume recording only after explicit acknowledgement
(`xyz recover` / UI button); gaps are explicitly not coverage. Independent
background execution is Phase 2.

## Unapplied migrations (all in supabase/migrations/, none applied)
- `0001_phase1_min_tables.sql` — tenants, workspaces, employees, memberships,
  devices, work_sessions, session_events, telemetry_samples, screenshots.
- `0002_phase1_rls.sql` — session/event RLS + least-privilege grants.
- `0003_phase1_evidence.sql` — telemetry/screenshot RLS + screenshot binding
  columns + private `evidence` bucket + owner-folder storage policies.
Apply in numeric order via an authorized migration run (or SQL editor);
`0002` alone breaks evidence uploads, `0001` alone breaks all uploads.

## Remaining Supabase human setup (in order; needs project access)
1. Authentication > Providers: enable GitHub (OAuth app client ID/secret);
   email stays pending.
2. Authentication > URL Configuration: add redirect
   `http://127.0.0.1:43721/callback` (must match `auth.redirect-port`).
3. Apply migrations `0001` → `0002` → `0003` in order.
4. Sign the test user up/in; copy the real Auth user UUID.
5. Seed one tenant + workspace (`code='TEST-WS'`) + employee
   (`auth_user_id` = that UUID) + workspace membership. RLS and storage
   policies key off this UUID.
6. Local `~/.xyz-agent/xyz.properties`: project URL + publishable/anon key
   (placeholders only in the repo sample; never commit the real file).

## Live acceptance checks still pending (Phase 1, not Phase 2)
With setup above authorized and complete:
1. Real login: `xyz login` completes the GitHub browser flow; `status`
   shows the provisioned identity + membership.
2. Session/event upload: clock in/out → `xyz upload` writes one
   `work_sessions` row + lifecycle `session_events` rows.
3. Telemetry upload: `telemetry_samples` rows with explicit units
   (cpu_pct 0–100, byte counts), nulls where unavailable.
4. Screenshot upload + authorized retrieval: `screenshots` metadata rows +
   `evidence/<uid>/<sid>/*.jpg` objects; `xyz fetch-shot <id>` returns
   sha256-verified bytes.
5. Retry without duplication: second `xyz upload` reports nothing pending;
   row/object counts unchanged (stable IDs/paths).
6. Cross-user access rejection: a second test identity gets 403/empty for
   the first user's rows and objects.

## Known defects / limits (carried, unchanged in scope)
- Collection needs a running `xyz collect` or open UI; nothing survives
  reboot or window close by itself (Phase 2).
- Token storage 0600-not-keyring; memory-only default (Phase 2: keyring).
- `shots-index.jsonl` append-only; evidence cap bounds bytes, not sample
  lines (upload clears per session).
- Linux x86_64 JavaFX only; heartbeat is hint-only.
- Telemetry associates via session join (by design, no per-row tenant columns).
