# xyz employee agent — Phase 1 (Milestone D: runnable dev prototype)

Minimal working Java employee application: shared agent logic, JavaFX UI, CLI,
local session persistence, real Supabase Auth sign-in, authenticated
session upload, CPU/RAM collection, and screenshot evidence.

## 1. Supported environment (tested)

- OS: Linux x86_64 (Kali, XFCE; X11 for the UI and screenshots)
- Runtime to run: Java 21+ JRE (`java -version` must report 21 or newer)
- Runtime to build: full JDK 21 (needs `javac`; on this box
  `/usr/lib/jvm/java-21-openjdk-amd64`, so set `JAVA_HOME`)
- Build: Maven 3.10 via wrapper cache
  (`~/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn`)
- Network to Maven Central on first build (JavaFX 21.0.8 Linux jars; cached after)
- Other OSes / macOS / Windows: NOT tested (Phase 2)

## 2. Setup checklist (do in order)

1. **Build:** `export JAVA_HOME=...` (see above), then
   `mvn test` (76 tests) and `mvn package`.
   Or build the runnable tree: `sh scripts/dist.sh` → `dist/xyz-agent-<v>-linux-x86_64/`
   with `bin/xyz`, `bin/xyz-ui`, `lib/`, `conf/`, `README.txt`.
2. **Configure (only needed for Supabase):** copy
   `config/xyz.sample.properties` (or `dist/.../conf/xyz.sample.properties`)
   to `~/.xyz-agent/xyz.properties` (override with `XYZ_HOME` or `-Dxyz.config`),
   fill `supabase.url` + `supabase.anon.key` (publishable key only — never secrets,
   never commit the file). Without it the app runs in local mode.
3. **Supabase human setup (needs project access; NOT done by scripts):**
   1. Authentication > Providers: enable ONE provider (GitHub tested path;
      email stays pending) with your OAuth app credentials.
   2. Authentication > URL Configuration: add redirect URL
      `http://127.0.0.1:43721/callback` (must match `auth.redirect-port`).
   3. SQL editor (or authorized migration run): apply
      `supabase/migrations/0001_*.sql`, then `0002_*.sql`, then `0003_*.sql`
      **in order**. (`0002` = session/event RLS; `0003` = telemetry/screenshot
      RLS, screenshot binding columns, private `evidence` bucket + storage
      policies. `0001` alone is not enough: uploads will be denied.)
   4. Sign the test user up/in (Supabase Auth), copy their Auth user UUID.
   5. Insert test rows using that UUID: one `tenants` row, one `workspaces`
      row (`code='TEST-WS'`), one `employees` row (`auth_user_id` = UUID),
      one `workspace_members` row linking them. RLS ties every later
      read/write to this UUID.
   6. On this box: fill `~/.xyz-agent/xyz.properties` (step 2).
4. **Sign in:** `xyz login` (browser PKCE flow; loopback callback only).
   Tokens are memory-only per process by default; `auth.persist-tokens=true`
   writes `auth.json` (mode 0600) so sign-in survives restarts — dev-only,
   OS keyring integration is Phase 2 work.
5. **Work:** `xyz clock-in --workspace TEST-WS` (must be a provisioned
   membership when signed in) → `xyz collect` (foreground; Ctrl-C stops) or
   keep the UI open (it hosts a collector unless one already runs) →
   `xyz break -m "Lunch"` / `xyz resume` → `xyz clock-out` → `xyz upload`.
6. **Verify:** `xyz status` (session, collector, evidence, upload state),
   `xyz shots` (local evidence), `xyz fetch-shot <id>` (authorized,
   sha256-verified bytes). Table editor should show `work_sessions`,
   `session_events`, `telemetry_samples`, `screenshots`; Storage should show
   `evidence/<authUid>/<sessionId>/*.jpg`. Retry `xyz upload` → no duplicates.
   A second test identity must get 403/empty for the same rows/objects
   (proves RLS; mocked client tests are NOT this proof).

## 3. Commands

```sh
scripts/run-cli.sh status                 # or dist/.../bin/xyz status
scripts/run-cli.sh login [--timeout-minutes N]
scripts/run-cli.sh logout
scripts/run-cli.sh --clock-in --workspace TEST-WS
scripts/run-cli.sh break -m "Lunch"
scripts/run-cli.sh resume
scripts/run-cli.sh --clock-out            # local closure; never waits for upload
scripts/run-cli.sh upload [session-id]    # retry pending uploads
scripts/run-cli.sh recover                # acknowledge an interrupted session
scripts/run-cli.sh collect [--interval N] [--shot M] [--display D]
scripts/run-cli.sh shots                  # local evidence + displays
scripts/run-cli.sh fetch-shot <id> [--out path]
scripts/run-ui.sh                         # same session as the CLI
```

Exit codes: 0 ok · 2 usage/config-value · 3 session/collector state conflict
(already clocked in, bad resume, second collector, unknown shot) ·
4 config/auth (not configured, not signed in, denied) · 1 storage/upload error
(pending kept for retry).

## 4. How it behaves (no surprises)

- **Processes:** there is no background daemon. `xyz collect` runs a
  foreground collector holding `collector.lock` (a second one refuses).
  The UI hosts its own collector while open, or observes when locked.
  Every tick re-reads `session.json`, so UI/CLI stay in sync with no restart.
- **Closing the UI:** with no open session, closes silently. With an open
  session: if this window collects, closing STOPS collection (Cancel keeps it
  running); if a separate collector (pid shown) runs, it continues; if none
  runs, the dialog warns the gap keeps growing. Closing never clocks you out.
- **Restart:** an unfinished session keeps its real start, never an invented
  end. Collection does NOT auto-resume: the engine/CLI/UI shows the
  interruption (`xyz recover` or the UI button acknowledges it; the gap is
  explicitly not coverage). Clocking out clears the marker.
- **Pending vs confirmed:** `session.json` = local truth. `outbox/pending/` =
  waiting. `upload state: ok` + `confirmed by server` only after the server
  confirms session + events + telemetry + objects + metadata; anything less
  stays pending with `last failure` + `next action`. Retries reuse stable IDs
  and object paths, so they never duplicate.
- **Collection rules:** RUNNING + bound (signed in, provisioned workspace)
  only; break pauses and restarts the screenshot clock; clock-out stops;
  pre-login sessions are never collected or uploaded.
- **State on disk** (`~/.xyz-agent/`, override `XYZ_HOME`/`-Dxyz.home`,
  mode 0700/0600, never /tmp): `session.json`, `agent.lock`,
  `outbox/{pending,uploaded}/`, `telemetry/`, `screenshots/`,
  `collector.json` (liveness hint only, never proof), `collector.lock`,
  `upload.lock`, `recovery.json`, `xyz.properties`, `auth.json` (opt-in),
  `device.json`, `membership.json`, display target.
- **Screenshots:** Robot capture of the selected display, JPEG ~0.7 + sha256,
  300s default of RUNNING time; headless/denied/out-of-range produce explicit
  states, never blank images. Only synthetic test desktops were captured;
  never point this at a personal desktop without explicit initiation.

## 5. Troubleshooting

| Symptom | Next action |
|---|---|
| `no xyz.properties found` / `not configured` | step 2 above |
| `not signed in` | `xyz login` (browser flow), then retry |
| `sign-in expired` / `refresh was rejected` | `xyz login` again |
| `no workspace membership` | human setup step 5 (invitation/seed rows) |
| `provider ... is not enabled` | human setup step 3.1 (enable GitHub provider) |
| `server denied (HTTP 401/403)` | sign in as the provisioned test user; check RLS/policies |
| `already running` (upload/collect) | wait for the other run, then retry |
| `outbox snapshot corrupt` | kept for inspection under `outbox/pending`; do not delete evidence; report the file |
| `recovered session ... xyz recover` | run `xyz recover` (or UI button), or clock out |
| `evidence limit reached` | `xyz upload` to free space |
| `local evidence ... could not be read` | check `~/.xyz-agent` permissions/disk |

## 6. What works (A–D)

Clock in/out, break/resume, status (CLI + JavaFX, one `AgentService`);
stable IDs; idempotent clock-out; restart-safe open sessions (no invented end).
GitHub PKCE login; membership validation; pre-login sessions stay local-only.
Outbox + explicit `upload` with per-part idempotent upserts; failure records
with next actions; overlapping runs refused. CPU/RAM + screenshots for bound
RUNNING sessions with honest boundaries; recovery acknowledgement before
collection restarts; close dialogs that match reality; runnable `dist/` tree.

## 7. Explicitly NOT done

- Live verification (blocked: migrations unapplied, provider disabled, no
  test rows — see `status.md`). Mocked tests are not that proof.
- Independent background agent, auto-reconnect sync, reboot/service
  persistence, encrypted offline queue, other-OS packaging, signing/updates,
  manager dashboards, ML, billing (all Phase 2+).
