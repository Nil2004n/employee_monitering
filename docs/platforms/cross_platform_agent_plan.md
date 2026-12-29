# KeyRing cross-platform desktop agent plan (Linux, Windows, macOS)

> **Update 2026-12-12:** the body below is the plan as written. Implementation status is in `docs/platforms/cross_platform_implementation_status.md`. Decision D3 (system logs on Windows) was taken on request: an **experimental** Windows Event Log reader (Application and System logs through `wevtutil.exe`, no message text, Security log never read) now exists behind the experimental switch; macOS logs remain unsupported. Windows and macOS are still **not supported**; nothing is verified on a real Windows 11 or Mac machine.

**Status: PLAN ONLY.** Nothing in this document is implemented. The current agent and the hosted pilot are **Linux/X11 only**. Windows and macOS are *targets*, not supported platforms, and nothing here may be copied into user-facing docs (`docs/agent/installation.md`, README) until the evidence in section 11.4 exists.

It generalises `docs/platforms/windows_port_plan.md` (commit `709f5d9`, preserved unchanged) to three operating systems; that plan's Windows findings and open decisions are carried over in sections 6 and 12.

Sources read: `docs/platforms/windows_port_plan.md`, `docs/agent/installation.md`, `docs/history/status.md`, `docs/history/handover.md`, `Makefile`, `pom.xml`, `scripts/Package.java`, and under `src/main/java/com/keyring/`: `secure/{OsKeyVault,DataProtector}`, `platform/Autostart`, `daemon/{AgentLauncher,AgentSocket,AgentDaemon}`, `util/{Durable,ProcessLock}`, `agent/SessionStore`, `activity/{AppSources,IdleSources,IdleSource,BrowserInstaller,ActivityWorker}`, `analysis/{LogSources,JournalSource,SourceHealth}`, `collect/{CollectorEngine,RobotScreenshots,ScreenshotProvider,DisplayTarget}`, `collect/probe/{Platform,NetworkProbe}`, `collect/JdkSensor`, `sync/Uploader`; the test tree; `supabase/migrations/20261205000000_monitoring_sessions.sql` (session segments and totals); `web/{time,telemetry,evidence}.js`.

## 0. Labels used

| Label | Meaning |
|---|---|
| **EXISTING-VERIFIED** | Present and exercised by real runs on the Linux/X11 development machine (one Debian-family host) as well as tests. Hosted behaviour is **not** part of this label (see section 11.5). |
| **EXISTING-UNTESTED** | Code exists but has only compiled and/or run against mocks or fakes. **Not evidence that an installed agent works** on that OS. |
| **PROPOSED** | Does not exist. |
| **OPEN** | A decision that is not made; the document gives options only. |

"Verified on Linux" currently means **one machine**. Other distributions, desktop environments and Google Chrome are unverified; section 7 treats them as separate support decisions.

## 1. Shared code, OS boundaries, and how an OS is chosen

### 1.1 Design position
**One shared agent codebase with platform-specific packages and dependencies**, one web portal and backend, and **native installers per OS**. The shared code is built per OS: each target gets its own JavaFX native classifier (already in `pom.xml`), its own bundled runtime, and, where needed, its own native-access dependency (for example a Windows/macOS-only library in a Maven profile that the Linux build does not include). There is therefore no single artifact for all OSes. No rewrite is proposed; I looked for a concrete blocker the design cannot handle and found none. What could still force an interface change are unknowns needing hardware (macOS Keychain and permission behaviour of a packaged app; Windows managed-policy behaviour), covered by the feasibility checks in section 5.2.

### 1.2 What is shared and OS independent
| Concern | Classes | Label |
|---|---|---|
| Session state machine, events, recovery | `agent/{AgentService,Session,SessionStore,SessionEvent,SessionState}`, `sync/Recovery` | EXISTING-VERIFIED (Linux). Not run on Windows/macOS. |
| Sync, retry, outbox, uploads, minute-batch journal, live updates | `sync/{Uploader,Outbox,SyncWorker,LiveSync,LiveEvidence,Retrieval,UploadLock}` | EXISTING-VERIFIED (Linux, local stack/fakes) |
| Queued-evidence and credential-blob encryption (AES-256-GCM, profile key in the OS store, fingerprint check, fail-closed on lost key) | `secure/DataProtector` | EXISTING-VERIFIED (Linux) |
| Consent and settings (versioned texts, off by default) | `auth/SupabaseConfig`, `activity/ActivitySettings`, `analysis/MonitoringSettings`, consent flow in `cli/Main`, `daemon/AgentDaemon`, `collect/CollectorEngine`, `ui/MainApp` | EXISTING-VERIFIED (Linux; real-terminal test `scripts/test-live-consent.sh`) |
| CPU/memory telemetry | `collect/JdkSensor` (MXBeans; `/proc` parts return null elsewhere) | Portable part EXISTING-UNTESTED off Linux |
| Screenshot pixel work and display choice | `collect/{Pixelate,RobotScreenshots,DisplayTarget}` | Linux EXISTING-VERIFIED; AWT `Robot`/`GraphicsEnvironment` are portable APIs, other OSes UNTESTED |
| Control socket | `daemon/AgentSocket` (Unix-domain socket, no network listener) | Linux VERIFIED; Windows 10 1803+/macOS rely on JDK/OS support, UNTESTED |
| Portal and backend | `web/`, `supabase/` | OS independent; only an informational device label `os.name + os.version` (`Uploader.os()`) differs (no migration references it; confirm read-only before any pilot) |

### 1.3 OS-specific boundaries today, and the proposed interfaces
Three separate private `Os` enums exist (`OsKeyVault.Os`, `Autostart.Os`, `collect/probe/Platform.Os`) plus ad-hoc `os.name` string checks in `AgentLauncher`, `BrowserInstaller`, `AppSources`, `IdleSources`, `LogSources`, `RobotScreenshots`, `AgentDaemon`. Unifying them is the main structural cleanup.

| Boundary | Today | Proposed shape (additive; Linux branch untouched) | Label |
|---|---|---|---|
| **OS detection** | Duplicated enums and string checks | One `HostOs` (`LINUX`, `WINDOWS`, `MACOS`, `OTHER`) used by every factory. Linux callers get identical results. | PROPOSED |
| **Credential storage** | `secure/KeyVault` interface (**exists**), implemented by `OsKeyVault` with a per-OS switch: Linux `secret-tool` (VERIFIED); macOS `security` over stdin (EXISTING-UNTESTED; `OsKeyVaultTest` uses a fake runner); Windows DPAPI via `powershell.exe`, blob in `keys/*.dpapi` (EXISTING-UNTESTED; the test only checks a blob file is written through a fake runner) | Keep `KeyVault`. Split `OsKeyVault` into `LinuxSecretServiceVault`, `MacKeychainVault`, `WindowsDpapiVault` behind `KeyVaults.forHost()`. The Linux class is the current code moved verbatim with its tests unchanged. A direct-API alternative (JNA) is chosen only after the feasibility checks (5.2). | PROPOSED refactor |
| **Local file permissions** | `util/Durable.restrict`, `agent/SessionStore.ensureDir/restrictFile`, `util/ProcessLock`: POSIX 0600/0700, **silently skipped on non-POSIX filesystems** (Windows relies on the inherited ACL) | One `ProfileAccess` (`secureDirectory`, `secureFile`, `verify`): POSIX implementation (current behaviour; Linux and macOS) and an NTFS ACL implementation (`AclFileAttributeView`, owner only). `verify` is surfaced in `keyring status`. | PROPOSED |
| **File replace / durability** | `Durable.write`: temp, fsync, atomic rename, directory fsync (directory fsync ignored on Windows) | Windows-only bounded retry when a scanner/reader holds the target (access-denied/sharing violation only). | PROPOSED |
| **Login startup** | `platform/Autostart`: Linux systemd user unit + XDG entry (VERIFIED); macOS LaunchAgent plist (EXISTING-UNTESTED; text tests only; `uninstall` uses the older `launchctl unload`); Windows `.cmd` in Startup folder, unsupervised (EXISTING-UNTESTED) | Keep `Autostart` as the facade, one class per OS. Windows: decision D2. macOS: LaunchAgent with restart on failure, `bootstrap`/`bootout`. | PROPOSED refactor + decision |
| **Detached start** | `daemon/AgentLauncher` (Windows: `javaw.exe`, `NUL`; macOS: `-Dapple.awt.UIElement=true`; Linux: `setsid`) | Keep; verify on hardware; add Windows detached-process flags if needed. | UNTESTED off Linux |
| **Packaging** | `scripts/Package.java` builds a **jpackage app-image** (bundled runtime, `keyring` and `keyring-ui` launchers) for the build host's OS and writes a tar.gz (Linux/macOS) or zip (Windows). "No installer, signing or notarization." `pom.xml` picks the JavaFX classifier by build host (`linux`, `linux-aarch64`, `mac`, `mac-aarch64`, `win`). | Keep `Package.java` as the shared image step; add per-OS installer wrappers (section 5.1). | Linux image VERIFIED (built and run here); Windows/macOS images never built |
| **Foreground app** | `activity/AppSource` interface (**exists**); `AppSources.detect(os, env, runner)` returns `unsupported(...)` unless Linux/X11 | `WindowsForegroundSource`, `MacForegroundSource` behind the same interface and `detect`. | PROPOSED |
| **Idle time** | `activity/IdleSource` (exists; `OK/UNSUPPORTED/DENIED/FAILED`), `IdleSources.detect` (xprintidle; Wayland unsupported) | Per-OS sources behind the same interface. | PROPOSED |
| **Screenshots** | `collect/ScreenshotProvider` (exists; `OK/DENIED/UNSUPPORTED/FAILED`), `RobotScreenshots` | Keep `Robot`; per-OS `sessionProblem` checks (macOS permission preflight; Windows locked/secure-desktop detection). | PROPOSED |
| **Browser native messaging** | `activity/BrowserInstaller` is **hard-gated to Linux**, writes a `#!/bin/sh` host; `NativeHost` (stdio protocol) is OS independent | `NativeHostRegistrar` interface: Linux (current), Windows (HKCU registry + `.cmd`/`.exe` host), macOS (`~/Library/Application Support/<Browser>/NativeMessagingHosts`). | PROPOSED |
| **System logs** | `analysis/LogSource` (exists); `LogSources` returns journal sources on Linux only; `JournalSource` shells out to `journalctl`; `Rules` is journal-shaped | Sources behind `LogSource` for Windows Event Log / macOS unified log, each with an allow-listed parser and rules. | PROPOSED; D3 |
| **Other probes** | `collect/probe/*` read `/proc`, `/sys` | Linux only; other OSes report UNSUPPORTED per probe, never zero. | PROPOSED behaviour check |
| **Build/run tooling** | `Makefile`, `scripts/*.sh` (POSIX shell) | Windows: PowerShell equivalents or the `keyring` command only. macOS: Makefile usable with `make`, but its dependency installer assumes Linux package managers. | PROPOSED |

### 1.4 Selecting an OS without changing Linux behaviour
1. One `HostOs.current()`; each factory (`KeyVaults.forHost`, `AppSources.detect`, `IdleSources.detect`, `LogSources`, `NativeHostRegistrar` factory, `Autostart.currentOs`) switches on it. Linux returns exactly today's objects.
2. New OS code lives in new classes (`...platform.windows`, `...platform.macos`), loaded only on that OS. Native-access libraries (if JNA is chosen) sit in a Windows/macOS-only Maven profile so the Linux build and its package are unchanged. Java 21's foreign-function API is still preview (final in 22), which is why JNA or a small signed helper is proposed.
3. **Characterization tests first**: before any refactor, pin the Linux selections (which vault, source, startup files, unsupported messages), and run the whole existing Linux regression suite (11.1). A refactor that changes any Linux output fails the gate.
4. Any other OS, an unsupported architecture, and Wayland select `UNSUPPORTED` implementations that say why (existing behaviour for Wayland).

## 2. Milestone 1 (M1): core agent on three targets

**Targets**: Linux/X11 (existing), **Windows 11 x64**, **Apple Silicon macOS**. **Separate support decisions** (not in M1): Wayland, Windows 10, Intel Macs, Windows ARM, Linux aarch64, other Linux distributions and desktops (section 7).
All optional collectors stay **inactive** on Windows and macOS in M1 and are shown as unavailable (3.2); on Linux they keep working as today and are outside the M1 acceptance (section 8).

### 2.1 Scope
Standard-user install, sign-in, clock in / break / resume / clock out, offline queueing, restart recovery, reconnect and sync, upgrade, uninstall, reinstall. The agent runs in the user's own session; no service, no administrator rights, no machine-wide hooks.

### 2.2 Per-OS notes
| | Linux/X11 | Windows 11 x64 | macOS (Apple Silicon) |
|---|---|---|---|
| Credential store | Secret Service via `secret-tool`; needs an unlocked desktop keyring (VERIFIED) | DPAPI CurrentUser (EXISTING-UNTESTED); decision D1 | Login Keychain via `security` (EXISTING-UNTESTED); check F1 |
| Profile directory | `~/.keyring-agent`, 0700/0600 (VERIFIED) | `%USERPROFILE%\.keyring-agent` with explicit owner-only ACL (PROPOSED; today nothing is enforced) | `~/.keyring-agent`, 0700/0600 as Linux (POSIX paths apply; UNTESTED). Moving it to `~/Library/Application Support/KeyRing` is a packaging decision. |
| Login start | systemd user unit + XDG entry (VERIFIED) | decision D2 | LaunchAgent (GUI session); PROPOSED to harden |
| Control socket | Unix socket in the profile (VERIFIED); 100-byte path limit | Unix socket (Windows 10 1803+; UNTESTED); no `XDG_RUNTIME_DIR` fallback, so a short path is required | Unix socket; 104-byte limit (UNTESTED); a temp-dir fallback is not allowed |
| Installer artifact | tar.gz of the app-image, see 5.3 | per-user MSI or zip (5.1) | `.app` in a `.dmg` or a `.pkg` (5.1) |

### 2.3 Install, upgrade, uninstall, reinstall
* **Install**: per user, no elevation (`%LOCALAPPDATA%`, `~/Applications`, or a directory in the user's home on Linux). Installing enables no collector. First run creates the profile and the settings file with every collector off.
* **Upgrade**: stops the agent without clocking the user out, replaces the program, restarts it. Sign-in, queue, local sessions and valid consents are preserved. A consent whose version changed becomes **off and asks again** (existing rule), and the upgrade says so.
* **Uninstall (default) preserves** all profile data (settings, sign-in and keys, local sessions, **un-uploaded evidence**) and the OS credential entry. It removes only program files, the startup entry, the command shortcut and browser native-host registrations, and stops the agent without clocking out. It tells the user if un-uploaded evidence remains.
* **Explicit deletion**: a separate action only (`keyring data delete`, offered by an uninstaller as an unticked, confirmed option). It lists what will be deleted (settings, sign-in, keys, un-uploaded records), requires a typed confirmation phrase, refuses to run while a session is running, and states that **un-uploaded evidence will be lost and data already uploaded stays on the server** (server-side deletion is governed by the retention and deletion rules, not by this command). Afterwards a reinstall starts as a new device.
* **Reinstall**: after a default uninstall it finds the profile and offers to continue the previous sign-in and queue; after explicit deletion it starts clean. A queue encrypted with a lost key is reported, never silently discarded (existing `DataProtector` behaviour).

### 2.4 Affected modules
Interfaces from 1.3 for credentials, permissions, startup, launcher, packaging; `cli/Main` (`agent install/uninstall`, new `data delete`), `daemon/StatusReport` and `ui/MainApp` (collector platform state, 3.2), `docs/agent/installation.md` (only later, once supported).

### 2.5 Exit criteria
The M1 acceptance suite (section 8) passes on the installed package on each declared target and the Linux regression gate (11.1) is green.

## 3. Milestone 2 (M2): optional collectors

Common rules, all OSes: every collector is **off by default**; each needs its **own explicit consent** with its own text (typed `yes`, existing mechanism); changing an approved list or interval re-asks; collection happens only **while clocked in and not on a break**; **no fallback to broader collection** (if the narrow method fails the collector reports it and stops; it never switches to a method that sees more); no administrator rights are requested; Windows and macOS have **their own consent texts and versions**, never reusing a Linux consent record. Each collector is built, tested and labelled **one at a time** (section 9).

### 3.1 Implementation and permission matrix (PROPOSED unless noted)

| Collector | Linux/X11 | Windows 11 | macOS (Apple Silicon) |
|---|---|---|---|
| **Foreground app** (name only, never window titles) | `xprop` (EXISTING-VERIFIED); Wayland unsupported | `GetForegroundWindow` -> process image name. No prompt. Elevated/protected windows cannot be queried: that sample is "not measured". UWP appears as `ApplicationFrameHost.exe`. | `NSWorkspace.frontmostApplication` name/bundle id. No prompt for the app name. Window **titles** need Screen Recording and are **not used**. |
| **Idle time** (one number only) | `xprintidle` (VERIFIED); Wayland unsupported | `GetLastInputInfo`. No prompt. RDP/disconnected sessions: not measured. | `CGEventSourceSecondsSinceLastEventType` (no prompt expected; *verify*) |
| **Screenshots** (blurred, interval, primary display auto or chosen) | `Robot` (VERIFIED, X11 only) | `Robot`; no OS prompt. Locked screen, secure desktop (UAC) or protected content may give black/failed frames: record "capture failed", never present a blank image as a screenshot. | `Robot` needs **Screen Recording** (TCC). Without it macOS may return an image with only the wallpaper and the app's own windows instead of an error, so the agent must preflight (`CGPreflightScreenCaptureAccess`, macOS 11+) and refuse rather than upload a misleading image. The permission is tied to the signed app identity. Withdrawal may need an app restart to take effect. (All *verify*, check F3.) |
| **Browser domains** (registrable domain only, never in private windows) | Native host JSON under `~/.config/<browser>/NativeMessagingHosts` / `~/.mozilla/...` (VERIFIED for Chromium and a throwaway ESR profile; Google Chrome unverified) | HKCU registry value -> manifest; host is a `.cmd`/`.exe`, not `/bin/sh` | `~/Library/Application Support/{Google/Chrome,Chromium,Mozilla}/NativeMessagingHosts/<host>.json` (*verify paths*); host script executable and allowed as part of the app |
| **System logs** (event-level findings, no raw message text) | `journalctl` (EXISTING-VERIFIED) | Event Log (`wevtutil`/`Get-WinEvent`) on an allow-listed set of channels/ids; **Security channel not used (needs admin)**; D3 | Unified log (`log show`) with an allow-listed predicate; a standard user may see little and many fields are redacted `<private>`; may be UNSUPPORTED (D3) |
| **Network/GPU/process probes** | `/proc`, `/sys` (VERIFIED) | UNSUPPORTED (shown, not zero) | UNSUPPORTED (shown, not zero) |
| **CPU/memory telemetry** | VERIFIED | JDK MXBeans, portable (UNTESTED) | same (UNTESTED) |
| Live updates / live evidence / live screenshots | VERIFIED (local stack) | unchanged; depend on M1 sync | unchanged; depend on M1 sync |

### 3.2 States and how the user and manager see them
The code already has three near-identical state sets: `IdleSource.State {OK, UNSUPPORTED, DENIED, FAILED}`, `ScreenshotProvider.Outcome {OK, DENIED, UNSUPPORTED, FAILED}`, `analysis/SourceHealth.State {OK, UNAVAILABLE, PERMISSION_DENIED, DEGRADED}`. The activity windows already keep `unknownMs` apart from idle and active time (`AgentActivityTest`), and `web/telemetry.js` shows missing values as "unavailable". A single vocabulary is **PROPOSED**; the end-to-end display in the agent window, `keyring status` and the manager portal has **not been audited**.

| State | Meaning | Shown as | Counts as zero activity? |
|---|---|---|---|
| OFF | not consented, consent withdrawn, or consent outdated | "Off" | no |
| UNSUPPORTED | this OS or session type cannot do it | "Not available on this system: <reason>" | **no** |
| PERMISSION_DENIED | the OS refused, or the user never granted it | "Permission denied: <what to do>" | **no** |
| PERMISSION_WITHDRAWN | was granted, now revoked at the OS | "Permission was withdrawn: collection stopped at <time>" | **no** |
| NOT_MEASURED | a sample or window failed | "Not measured" for that period | **no** |
| ACTIVE | working | "On" | n/a |

* **Absence of measurement is never reported as zero.** The portal shows "not measured" or the state label, never `0 min`, and never fills a gap with an estimate.
* **Timesheet totals are independent of collectors.** Verified by reading `mon_session_segments` and `mon_session_totals`: totals are computed from `session_events` only (clock in/out, break, resume, recovery acknowledgements); no evidence table is read. Collector availability, failure and late uploads therefore cannot change work/break totals. This is a **design property to preserve**; the proof on the installed package belongs to M2 (9.3), because it requires a working collector.
* **A failed measurement** is NOT_MEASURED for that window and does not affect other collectors. A collector problem never clocks the user out or blocks sync.

### 3.3 Affected modules
`activity/*`, `analysis/*`, `collect/*`, `daemon/AgentDaemon` (source selection), `daemon/StatusReport`, `ui/MainApp`, `auth/SupabaseConfig` (per-OS defaults), consent texts and versions, rating-policy starter (names differ per OS: executable name vs window class vs bundle id, so each OS needs its own approved list and policy), `web/{telemetry,evidence,time}.js` (state labels).

## 4. Withdrawal: OS permission versus KeyRing consent

Two different things, with different detection speed and different handling. They must never be conflated in the UI or in the data.

| | **KeyRing consent withdrawal** (user runs `keyring <collector> off`, uses the window, or a consent version changes) | **OS permission withdrawal** (for example macOS Screen Recording revoked; a policy now blocks a helper or the extension) |
|---|---|---|
| Who acts | The user, inside KeyRing | The user or an administrator, in the OS or policy; KeyRing is not told |
| How fast it can be detected | **Immediately**: the agent itself changes the setting. New samples stop at the next scheduler tick; an in-flight screenshot is **discarded, never stored** (EXISTING-VERIFIED on Linux: `CollectorEngine` discards a capture on stop). Live sends stop at once ("off stops sends at once"). | **Not immediate and not guaranteed.** Usually only noticed when the next sample or capture fails or when a preflight check runs: so up to **one collection interval** (screenshots default 300 s; activity sampling shorter), longer if the OS keeps serving the old grant to a running process until restart (macOS, *verify in F3*). Some failures can look like success (macOS wallpaper-only frame) unless a preflight or content check is made before each capture. |
| New captures | None after withdrawal | None after detection. A capture taken **between** the withdrawal and its detection is possible and must be validated (preflight, content check) before it is stored; an invalid one is discarded and the state becomes PERMISSION_WITHDRAWN (PROPOSED). |
| State shown | OFF | PERMISSION_WITHDRAWN (or PERMISSION_DENIED if never granted); a state-change record explains the gap |
| Consent record | Withdrawn; re-enabling asks again with the consent text | KeyRing consent **stays on**; collection is stopped by the OS, not by the user. Whether collection resumes automatically after the OS permission is restored, or only after the user re-enables it in KeyRing, is **OPEN (O2)**. |
| Records already **queued** on the device (collected before withdrawal) | **OPEN (O1)**: options are (a) upload them because they were collected under valid consent; (b) delete them locally; (c) ask the user at the moment of withdrawal. Current behaviour of the Linux agent for evidence queued before an `off` is **not established by this document and must be confirmed from code and tests before O1 is decided.** | Same options as O1; records captured before the withdrawal was detected were collected under valid consent and permission, with the exception of any invalid frame discarded above. **OPEN (O1).** |
| Records **already uploaded** | Stay on the server. Withdrawal is not retroactive for the server; removal follows the retention/deletion rules (existing gate), not an agent action. Whether the agent offers a "request deletion of uploaded evidence" path is **OPEN (O3)** and would need a separate, approved hosted function, which this plan does not propose. | Same |
| Timesheet totals | Unchanged (events only) | Unchanged |
| Live evidence | Stops at once; nothing received is retracted | Stops with the collector |

Other rules: withdrawal at either level never clocks the user out, never raises a prompt for administrator rights, and never switches the collector to a broader method. If the user withdraws consent while a send is in flight, the in-flight request completes (it cannot be recalled) and nothing further is sent. Withdrawal while offline applies locally at once; what was queued is governed by O1.

**Open data-handling decisions**: O1 (queued records on withdrawal), O2 (automatic resume after an OS permission is restored), O3 (user-initiated removal of already uploaded evidence). All three need a decision together with the retention/deletion rules, which remain an existing rollout gate (11.5), before any rollout.

## 5. Packaging, build environments, feasibility and release checks

### 5.1 Per-OS build environments and installers (PROPOSED; toolchain facts are *unverified assumptions*)
| | Linux | Windows 11 x64 | macOS Apple Silicon |
|---|---|---|---|
| Build host | Linux x86_64, JDK 21 + `jpackage`, Maven, Node 22 | Windows 11 x64 host/VM, JDK 21 + `jpackage`, Maven, Node 22, WiX Toolset **3.x** for `.msi` (*verify for JDK 21*) | **Apple Silicon** Mac (native `aarch64` JDK 21, matching the JavaFX `mac-aarch64` classifier), Xcode command-line tools, Maven, Node 22 |
| Runtime bundling | jpackage jlink runtime (existing, VERIFIED) | same (UNTESTED) | same (UNTESTED); self-contained bundle |
| Installer format | the tar.gz app-image today (5.3); no `.deb`/`.rpm` is proposed here | per-user `.msi` (`--win-per-user-install`, no UAC); zip + `install.ps1` fallback | `.dmg` with `KeyRing.app` (drag to `~/Applications`), or `.pkg` if a per-user path can be forced (*verify*) |
| Signing | none for the dev package; checksums | **Authenticode code-signing certificate** (organisation-trusted) for installer and binaries, timestamped. Without it SmartScreen and EDR will flag an agent that records activity. | **Apple Developer ID Application** certificate, hardened runtime, **notarization** (`notarytool`) and stapling, entitlements for the JVM and JavaFX libraries (*verify minimum set*). Ad-hoc or unsigned builds reset TCC permissions on each rebuild. |
| Architectures | x86_64 (target); aarch64 separate (D7) | x64 (target); ARM64 separate (D7) | arm64 (target); Intel x86_64 separate (D7); the pom already has a `mac` x64 profile |

### 5.2 Checks, split by what they need

Checks are separated so that nothing waits for signing credentials unless it truly depends on them.

| ID | Name | Machine | Needs signing credentials? | Milestone it informs |
|---|---|---|---|---|
| **L1** | Linux standard-user install of the existing tar.gz | the existing X11 Linux machine | No | M1 |
| **F1** | macOS **core feasibility**, standard user | Apple Silicon Mac | **No** (unsigned or ad-hoc signed builds) | M1 |
| **F2** | Windows **core feasibility**, standard user | Windows 11 x64 | **No** (unsigned) | M1 |
| **R1** | macOS **signed-artifact release checks** | Apple Silicon Mac | **Yes** (Developer ID, notarization) | M1 release |
| **R2** | Windows **signed-artifact release checks** | Windows 11 x64 | **Yes** (code-signing certificate) | M1 release |
| **F3** | macOS **Screen Recording** feasibility (separate, M2) | Apple Silicon Mac | F3a: No (ad-hoc). F3b: **Yes** (permission persistence across a stable signed identity) | M2 (screenshots) |

Gate: the interfaces in 1.3 are finalised only after **F1 and F2** results are reviewed; M2 interfaces for screenshots after **F3**. If F1 shows `security` cannot work reliably from the packaged runtime, the macOS vault moves to Keychain Services (JNA) before M1 implementation starts.

**F1 (macOS core, unsigned/ad-hoc, standard user, no collectors).** Time-boxed; no repository change beyond throwaway scripts outside the repo or a written manual procedure.
1. Build the app-image on the Mac (`java scripts/Package.java`); record toolchain and `jpackage` errors.
2. Install it to `~/Applications` (or the chosen user path) as the standard user; launch `keyring agent run`; record socket path length, socket permissions, and profile permissions.
3. Keychain via the existing `security add-generic-password -U ... -w` (interactive stdin) and `find-generic-password -w` from the packaged runtime: record whether a dialog appears, whether access works from a LaunchAgent with no UI at login, whether a locked keychain fails closed, whether the secret appears in any process listing, and what happens after replacing the app with a rebuilt (differently ad-hoc-signed) copy.
4. LaunchAgent: `bootstrap`/`bootout`, restart on crash, start at login, behaviour after fast user switching, leftover state after uninstall.
5. Core lifecycle against a local stack: sign in, clock in/break/resume/clock out, offline, kill and restart.
6. Compare against a direct Keychain Services call as the alternative.
7. Record every macOS version tried; only versions actually tried are ever listed.

**F2 (Windows core, unsigned, standard user, no collectors).**
1. Build the zip image on Windows (`java scripts\Package.java`); record toolchain and errors; try the WiX 3.x `.msi` wrapper.
2. Install per user as the standard user with no elevation; record socket path and profile ACL (`icacls`).
3. DPAPI through `powershell.exe -NoProfile` (existing): record latency, behaviour on a profile with Constrained Language/AppLocker policy, and that a second standard account cannot decrypt the blob; compare with `CryptProtectData` through a native call.
4. Startup: compare the Startup-folder `.cmd` (console window, no restart), HKCU `Run`, and a per-user scheduled task with restart-on-failure.
5. File semantics: rename-over-open-file and Defender scanning during queue writes; ACL inheritance.
6. Core lifecycle against a local stack: sign in, clock in/break/resume/clock out, offline, kill and restart.

**R1 / R2 (signed-artifact release checks; cannot run without credentials).**
* **R1 macOS:** sign with Developer ID and notarize; download the installer artifact so it carries the quarantine attribute; Gatekeeper first launch as a standard user; the stapled ticket verifies offline; Keychain item access survives an upgrade to a newly signed build (or the loss is reported and recoverable); LaunchAgent works with the signed bundle; entitlements are minimal and documented.
* **R2 Windows:** sign the installer and binaries; SmartScreen reputation behaviour on a clean machine; the per-user `.msi` installs, upgrades and uninstalls without elevation; the signature survives zip/`msi` packaging; Defender/EDR does not quarantine the signed artifact (record the product tested).
* Both: the M1 suite (section 8) is re-run **from the signed installer artifact**.

**F3 (macOS Screen Recording, M2, kept separate).**
* **F3a, no credentials (ad-hoc):** with the permission absent, what does `Robot` return (an error or a wallpaper-only image)? Does `CGPreflightScreenCaptureAccess` report correctly? What attaches to TCC (the app or the Java runtime)? What happens on revoke while running (how long until the next capture fails, whether a restart is needed)? What does a rebuild do to a previously granted permission?
* **F3b, needs credentials:** does the permission persist across upgrades signed with the same Developer ID? Does the grant survive notarization and a quarantined download?
* Result feeds the withdrawal behaviour in section 4 and the screenshot collector design.

### 5.3 Linux artifact for the standard-user install test (no new distro claim)
The artifact tested is the **existing tar.gz app-image** that `scripts/Package.java` produces (`dist/keyring-agent-<version>-linux-x86_64.tar.gz`, bundled runtime), extracted by a standard user into their own home and started with `keyring agent install` / `agent start`. This is the per-user path; `make install` is **not** the artifact for this test because it installs system-wide with sudo. The system tools the package does not bundle (`libsecret-tools`/`secret-tool` and an unlocked desktop keyring, `xprop`, `xprintidle`) are prerequisites, as in `docs/agent/installation.md`. The test is run on the **same single X11 machine already used**; passing it adds no claim for any other distribution, desktop, Wayland session or architecture. Adding any of those is a separate support decision (D7) with its own run.

### 5.4 Release record
Each release candidate per OS is built on that OS's build host, signed/notarized there, then installed on a clean test machine and run through section 8 from the **installer artifact itself**, not the build tree. Record checksums, signing identity, JDK/JavaFX versions and OS build numbers next to the packet format used in `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`.

## 6. Open decisions

Carried over from the Windows plan (still open) plus new ones.

| # | Decision | State |
|---|---|---|
| D1 | Windows DPAPI: PowerShell (existing, UNTESTED) vs a direct `CryptProtectData` call. Depends on managed-policy behaviour and per-call latency. Never fall back to a plaintext or password-derived key. | Open; informed by F2 |
| D2 | Windows login start: Startup-folder `.cmd` (existing; console flash, no restart) vs HKCU `Run` vs per-user scheduled task with restart-on-failure. | Open; informed by F2 |
| D3 | System logs on Windows and macOS: build an allow-listed parser and rule set, or declare UNSUPPORTED in the first release of that OS. The Linux rules are journal-shaped. | Open; default recommendation: UNSUPPORTED in the first release, revisit |
| D4 | Windows file protection: explicit owner-only ACL (proposed) and whether Administrators/SYSTEM access is acceptable. | Open; informed by F2 |
| D5 | Windows code-signing certificate and SmartScreen/EDR reputation. | Blocker for any real deployment; R2 |
| D6 | macOS: Keychain via `security` vs Keychain Services; profile location; installer type; entitlement set; macOS versions; Apple Developer account. | Open; informed by F1, R1 |
| D7 | Windows 10, Intel Macs, Windows ARM, Linux aarch64, Wayland, other Linux distributions/desktops: each is a **separate** support decision with its own evidence (11.4). | Not in M1 |
| O1 | Queued, un-uploaded records when consent or permission is withdrawn: upload, delete, or ask (section 4). | **Open data-handling decision** |
| O2 | Automatic resume after an OS permission is restored vs explicit re-enable (section 4). | **Open data-handling decision** |
| O3 | Whether users can request removal of already uploaded evidence from the agent (section 4). | **Open data-handling decision**; needs separate hosted approval, not proposed here |

## 7. Declared targets and non-targets
Declared for M1/M2: **Linux X11** (existing), **Windows 11 x64**, **macOS on Apple Silicon**. Everything in D7 is unsupported until a separate decision and evidence. Linux is verified on one distribution today; naming further distributions (for example an Ubuntu LTS or Fedora X11 session) is a Linux-side expansion needing its own runs and is not implied by this plan.

## 8. M1 acceptance suite (core agent; optional collectors inactive)

Run **on the installed package** (from the installer artifact, never the build tree; the Linux artifact is the one in 5.3) on every declared target, using **synthetic accounts and synthetic data** against a **local Supabase stack or a separately approved test project; never the hosted pilot project**. All optional collectors are **off and not exercised**; M1 must prove they stay silent. Tests whose automation exists on Linux today are noted, but the installed-package form is PROPOSED on all three OSes.

1. **Standard-user install:** a non-admin account with no elevation available; no elevation prompt at any step; install touches only the user's own locations; no collector enabled afterwards.
2. **Sign-in and session lifecycle:** sign in; clock in, break, resume, clock out; the session and its events appear for an authorised manager on the portal; times show in IST.
3. **Protected data and a second account:** the profile, tokens, keys and queue cannot be read or decrypted by a **second standard account on the same machine** (permission check plus an attempted read); no token or key in plaintext anywhere in the profile (search it); the control socket serves only the owner; no TCP listener (list listening ports).
4. **Offline queueing:** cut the network mid-session; keep working; clock out while offline; restore; everything uploads.
5. **Restart recovery:** kill the agent mid-session (OS task kill), also log off/log on, sleep/resume, and hard power-off of a VM mid-write; restart: the interruption is shown and needs acknowledgement; the queue is intact and readable; resume works; nothing is lost.
6. **Idempotent sync (retry without duplicates):** repeat an upload after an injected server error or timeout, and after an agent restart between "records uploaded" and "batch row written"; the server holds each event once (stable ids), checked by comparing ids on the server.
7. **Matching portal totals:** work, break and interruption totals on the portal equal an independent calculation from the local event log, to the second, after the offline and restart scenarios of tests 4-6 as well as an uninterrupted session.
8. **No optional evidence, ever, in M1:** for a user who never consented to anything, run a whole session, then repeat with the agent signed in but **not clocked in**, then **on a break**: inspect the local profile and the server and show **zero** optional evidence of any kind (no screenshots, application, idle, domain, log, network/GPU/process records). On Windows and macOS, `keyring <collector> on` refuses with the platform reason and records no consent.
9. **Upgrade, uninstall, reinstall, deletion:** upgrade over an existing install (profile, sign-in, queue, valid consents kept; changed-version consents off and re-asked); default uninstall preserves profile data and un-uploaded evidence and removes program, startup and native-host entries; reinstall continues; `keyring data delete` removes the profile only after the confirmation, refuses during a session, and a following reinstall starts clean.
10. **Linux regression gate** (11.1) green on the same commit.

M1 contains **no** collector-on, collector-denied, collector-failed or late-evidence comparisons; those are M2 (section 9).

## 9. M2 acceptance suite (collectors, one supported collector at a time)

Run on the installed package, synthetic accounts, local stack or separately approved test project, **one collector per run** (a run enables only that collector; all others stay off). A collector enters this suite only after M1 passes on that OS. For each supported collector on each OS:

### 9.1 Per-collector tests
(a) **Off by default**: after install and a full session, no records of this collector.
(b) **Opt-in boundary**: only after its own consent, only while clocked in; nothing outside a session or on a break; others stay off.
(c) **Consent withdrawal** (`off`): new captures stop at once; an in-flight capture is discarded; live sends stop; queued records are handled according to the decision recorded for O1; uploaded records remain; totals unchanged.
(d) **Unsupported**: state shown with reason, no consent recorded, nothing captured.
(e) **Permission denied from the start**: state PERMISSION_DENIED, nothing captured, no fallback to a broader method, no elevation request.
(f) **Permission withdrawn while running**: measure the **actual detection delay** (time from revocation to the first failed or refused sample); the collector stops at detection, state PERMISSION_WITHDRAWN with a state-change record, the user stays clocked in, any invalid frame is discarded not uploaded; behaviour after the permission is restored follows O2.
(g) **Measurement failure**: NOT_MEASURED for that window, never zero; the other collectors and sync continue.
(h) **Manager view**: the portal shows the same state label, never a zero, and never counts the gap as active or idle time.

### 9.2 Platform-specific checks (only for collectors supported on that OS)
* **Linux:** X11 only; a Wayland session reports unsupported; Chromium and Firefox extension journeys; Google Chrome only if it is added to scope.
* **Windows:** PowerShell blocked by policy; AppLocker blocking a helper; elevated foreground window; locked workstation; RDP disconnected; registry write denied; browser policy blocking the extension or native messaging; Defender real-time scanning during file writes; 125%/150% DPI and two monitors for screenshots.
* **macOS:** Screen Recording absent/granted/revoked (a wallpaper-only image must be rejected, not uploaded); Keychain locked; app re-signed or upgraded (permission and Keychain access retained, or the loss reported); Gatekeeper first launch of a quarantined download; fast user switching.

### 9.3 Totals comparison (one collector per run)
For each supported collector separately, run the same scripted session in four variants and compare the portal's work, break and interruption totals: (1) **collector off**, (2) **collector on and working**, (3) **collector denied/failed** (permission denied, withdrawn mid-session, and an injected measurement failure), (4) **evidence uploaded late** (after clock-out, and after an offline period). **The totals must be identical in all four.** Records and states may differ; totals may not. This is the proof of the design property in 3.2.

### 9.4 Exit criteria
A collector is supported on an OS only when 9.1-9.3 pass for it on the installed package and the evidence in 11.4 is attached.

## 10. Machines and environments still needed
* **Windows 11 x64** (23H2 or later), physical or full VM (Hyper-V/VMware): a standard test user, a second standard user, an admin used only for setup; Defender and SmartScreen on; a second machine or profile under a managed policy (Constrained Language, AppLocker); two displays and 125%/150% scaling; an RDP session; Chrome, Firefox, Chromium; system time zone not IST. Plus a Windows build host with WiX 3.x. **Signing credentials (Authenticode certificate) are needed only for R2.**
* **Apple Silicon Mac** (macOS version fixed by F1; a physical machine is preferred over a VM for Keychain and TCC fidelity, *verify*): a standard user, a second standard user; Chrome, Firefox, Chromium. **An Apple Developer Program account (Developer ID certificate, notarization) is needed only for R1 and F3b.**
* **Linux:** the existing X11 machine (L1 and the Linux regression gate); further distributions only after a D7 decision.
* A local Supabase stack, or a separately approved test project, reachable from each machine; the ability to cut the network and snapshot/revert VMs.

## 11. Support matrix, staged rollout, evidence required

### 11.1 Release gate that never changes
The existing Linux regression suite must be green on the same commit before any release candidate of any OS: `make test`, `sh supabase/tests/run_local.sh` and `run_pg17.sh`, `web/dev/run_checks.sh`, `node extension/test/journey.mjs`, `sh scripts/test-live-consent.sh`, and the Linux packaged-image run.

### 11.2 Matrix (today vs target)
| Area | Linux X11 | Windows 11 x64 | macOS Apple Silicon |
|---|---|---|---|
| Core agent (M1) | **Works today** (one machine; local/mock plus live local runs; hosted behavioural checks not done) | Code exists (credential store, startup, launcher); **never run on Windows** | Code exists (Keychain, LaunchAgent, launcher); **never run on macOS** |
| Foreground app | Works | M2, proposed | M2, proposed |
| Idle time | Works | M2, proposed | M2, proposed |
| Screenshots | Works (X11) | M2, proposed (failure handling, no OS prompt) | M2, proposed (**TCC permission, preflight required, F3**) |
| Browser domains | Works (Chromium; Firefox ESR in a throwaway profile; Chrome unverified) | M2, proposed (HKCU) | M2, proposed (Library paths) |
| System logs | Works (journal) | D3 | D3 |
| Installer | tar.gz image only | proposed | proposed |
| Signing / notarization | n/a | needs certificate | needs Developer ID + notarization |
| **Supported label** | Linux/X11 pilot only; **not production-ready** | **NO** | **NO** |

### 11.3 Stages
0. **Today:** Linux/X11 pilot gates apply (11.5). Nothing for Windows/macOS is claimed.
1. **Feasibility without credentials:** L1, F1, F2, F3a; decide D1, D2, D4, D6 interface questions; finalise 1.3.
2. **Refactor with no Linux change:** `HostOs`, `KeyVaults`, `ProfileAccess`, selectors, characterization tests; Linux gate green.
3. **M1 on Windows 11 and macOS** (internal unsigned builds): section 8 on hardware.
4. **Signed/notarized installers:** R1, R2, F3b, and section 8 re-run from the signed artifacts.
5. **M2 collectors one at a time** (section 9), lowest permission risk first: foreground app, idle, domains, screenshots, then logs (or descope per D3); O1-O3 decided before any collector that stores evidence.
6. **Per-OS "supported for a synthetic pilot"** decision, only with the evidence in 11.4.

### 11.4 Evidence required before a label
**An OS may be labelled "supported (core)"** only when all hold, attached to a release record: a signed (macOS: notarized) installer artifact built on that OS's build host with recorded checksums; R1/R2 passed; the full M1 suite (section 8) passing on the declared version(s) and architecture(s) from the installer artifact on real hardware or a full VM, with a standard user and a second account, logs and screenshots kept; the Linux gate (11.1) green on the same commit; and `docs/agent/installation.md` updated **last**, naming exactly the versions and architectures tested.
**A collector may be labelled supported on an OS** only in addition when: its consent text and version are reviewed; the M2 suite (section 9) passes for it on the installed package including permission denied, permission withdrawn (with the measured detection delay recorded) and the totals comparison 9.3; the UI shows unsupported / permission denied / not measured distinct from zero; and O1-O3 are decided.
**Compilation, unit tests, mocked runners and fake vaults are never sufficient** for either label.

### 11.5 Separate tracks (unchanged and independent)
* **Hosted pilot verification** (Linux/X11): the two applied migrations (`live_board`, `live_evidence`) have had schema checks only; a behavioural hosted verification with synthetic accounts, under separate explicit approval, is still outstanding. This plan neither depends on it nor proposes hosted changes.
* **Production readiness** is a different decision from "OS supported" and from "pilot verified". Existing rollout gates apply to **any** real-employee rollout: corrected notice and consent text, approved retention and deletion rules, verified hosted access boundaries (Owner/Admin monitoring access, storage policies), and the platform support declared in section 7.

## 12. Windows findings carried over, checked against the repository
| Finding in `docs/platforms/windows_port_plan.md` | Check | Label |
|---|---|---|
| `OsKeyVault` has a DPAPI branch via PowerShell, blob in `keys/*.dpapi` | Confirmed; `OsKeyVaultTest` only writes a blob via a fake runner | EXISTING-UNTESTED |
| `Autostart` Windows branch writes a `.cmd` in Startup, unsupervised | Confirmed (`startupScript()`); the code notes no restart on crash | EXISTING-UNTESTED |
| `AgentLauncher` is Windows-aware (`javaw.exe`, `NUL`) | Confirmed; no detached-process flags | EXISTING-UNTESTED |
| POSIX permissions silently skipped, nothing replaces them | Confirmed in `Durable.restrict`, `SessionStore`, `ProcessLock` | Gap; fix PROPOSED |
| `Package.java` builds a Windows image; JavaFX `win` profile exists | Confirmed (`--win-console`, zip; `pom.xml`); never built on Windows | EXISTING-UNTESTED |
| `BrowserInstaller` Linux-only, writes `/bin/sh` host | Confirmed (`os.name` gate, `keyring-native-host.sh`) | Linux VERIFIED; others PROPOSED |
| Foreground app, idle, logs, probes Linux-only | Confirmed (`AppSources`, `IdleSources`, `LogSources`, `/proc`) | Linux VERIFIED; others PROPOSED |
| Unix socket works on Windows 10 1803+ | A JDK/OS capability; not tested here | UNTESTED |
| JNA needed because FFM is preview in Java 21 | Project is Java 21 (`pom.xml`); FFM final in 22 | Design assumption |
| Windows 10 and 11 environments | Narrowed: Windows 11 x64 is the target; Windows 10 is D7 | Revised |
| Code signing, WiX 3.x, SmartScreen/EDR | Not checkable here | Unverified assumption (section 13) |

New since that plan: macOS code already exists in `OsKeyVault`, `Autostart` and `AgentLauncher` (fake-runner tests only); macOS `uninstall` uses the older `launchctl unload`; `Autostart`'s macOS note tells the user to grant Screen Recording to "the Java runtime", which F1/F3 must confirm or correct.

## 13. Unverified assumptions to follow up (not facts)
This list was re-checked for completeness; items added in this revision are marked (new).
* **Toolchain:** WiX 3.x with JDK 21 `jpackage`; the `jpackage` macOS signing and notarization flow; minimum entitlements for a JVM and JavaFX; availability of a native-access library for Windows and for Apple Silicon; per-user `.msi` and `.pkg` installs without elevation; `jpackage` runtime-image size and start-up time on all three (new).
* **Policy:** PowerShell, AppLocker, Constrained Language and EDR behaviour on managed machines; Chrome and Firefox native-messaging policy; Windows ACL inheritance and whether Administrators can read the profile (new).
* **OS versions:** Windows 11 23H2 or later; the macOS versions to be fixed by F1; `CGPreflightScreenCaptureAccess` and TCC behaviour, including revoke timing (new: also how long a running process keeps the old grant); macOS unified-log readability for a standard user; macOS native-messaging paths; Keychain behaviour from a LaunchAgent and after re-signing (new).
* **Architecture:** Apple Silicon only (Intel excluded); x64 Windows only; Linux x86_64 only.
* **Linux (new):** nothing beyond the one X11 machine is verified (distribution, desktop, other X11 window managers, a locked or absent keyring); `xprop`/`xprintidle`/`secret-tool` availability is a prerequisite not bundled; Google Chrome and a permanent Firefox install were never exercised.
* **Process and data (new):** the current Linux behaviour for evidence queued when a collector is turned off (decides O1); how the portal and agent window display unsupported, denied and not-measured today (not audited); suspend/hibernate clock behaviour on all three; whether the device label `os.name + os.version` is accepted unchanged by the hosted schema for Windows and macOS (no reference found in migrations; confirm read-only); the hosted behaviour of both applied migrations beyond schema checks.

## 14. F1/F2 checklist (core feasibility, standard user, no signing credentials)

Short form for the people running the checks. Full steps are in section 5.2. Nothing here requires a certificate; R1/R2/F3b do and are separate. Do not use the hosted pilot project.

| | **F1: macOS (Apple Silicon)** | **F2: Windows 11 x64** |
|---|---|---|
| **Test machine** | Physical Apple Silicon Mac (a VM only as a second pass); macOS version recorded; one **standard** user, one **second standard** user | Windows 11 x64 (23H2+), physical or full VM with snapshots; one **standard** user, one **second standard** user, one admin for setup only; Defender on; a second profile/machine with Constrained Language/AppLocker |
| **Build host** | the same Mac: JDK 21 (aarch64) + `jpackage`, Maven, Node 22 | the same machine or a build VM: JDK 21 + `jpackage`, Maven, Node 22, WiX 3.x |
| **Synthetic setup** | Local Supabase stack (or separately approved test project) reachable from the Mac; synthetic workspace, a synthetic employee account and a synthetic manager account; a throwaway profile directory; no real names, no hosted pilot project | Same; plus a network adapter that can be disabled |
| **Evidence to record** | Toolchain versions and `jpackage` output; app-image layout; socket path length and permissions; profile permissions (`ls -le`); Keychain call transcripts (dialogs, exit codes, locked keychain, LaunchAgent at login, after rebuild); process listing showing no secret; LaunchAgent bootstrap/bootout/crash restart; lifecycle and offline/kill recovery results; server ids for duplicate check; macOS versions tried | Toolchain versions and `jpackage`/WiX output; image layout; socket path; `icacls` of the profile; DPAPI call latency and policy behaviour; second-account decrypt attempt; startup variants compared (Startup `.cmd`, HKCU `Run`, scheduled task); rename/Defender results; lifecycle and offline/kill recovery results; server ids for duplicate check; Windows build numbers tried |
| **Pass** | Standard user installs and launches with no elevation; the credential is stored and read back via Keychain from the packaged runtime and from the login LaunchAgent; a locked keychain fails closed with a clear message; no secret in a process listing; second standard user cannot read the profile or credential; the agent restarts after kill and recovery is shown; offline sync completes with each event once on the server; portal totals equal local events | Standard user installs and launches with no elevation; the credential is protected by the chosen mechanism and read back after restart; a second standard account cannot decrypt it; no plaintext secret in the profile; ACL is owner-only (or the gap is recorded for D4); at least one startup method restarts after a kill or is rejected with reasons; agent restarts after kill with recovery shown; offline sync completes with each event once on the server; portal totals equal local events |
| **Fail** | Any elevation needed; Keychain unusable from the packaged runtime or the LaunchAgent; secret visible; second user can read data; duplicates, loss or totals mismatch; dialog that blocks unattended use (record it; it is a design input, not necessarily a stop) | Any elevation needed; DPAPI unusable under the target policy with no direct-call alternative; plaintext secret; second account can read data; duplicates, loss or totals mismatch; no workable startup method |
| **Output** | A dated results note per machine; decisions D6 and the vault/startup interfaces updated from it; nothing marked supported | A dated results note per machine; decisions D1, D2, D4 updated from it; nothing marked supported |

A failed check records the reason and changes the plan; it does not block the Linux pilot. Passing F1/F2 only lets implementation proceed; it supports **no** supported-platform claim (11.4).
