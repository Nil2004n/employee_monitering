# KeyRing Windows port: scope and plan (PLAN ONLY)

> **Update 2026-12-12:** this is the original scope document and is kept as written. A first experimental Windows implementation now exists (agent core, collectors including Windows Event Log monitoring, per-user setup, browser-host registration) and passes CI on GitHub Actions Windows runners, but it has **not been run on a real Windows desktop** and Windows is **not supported**. Current status and evidence: `docs/platforms/cross_platform_implementation_status.md` (section 10 onwards); how to try it: `docs/agent/installation.md` section 7.

**Status: not implemented, not supported, not advertised.** The release and the hosted pilot stay **Linux/X11 only**. macOS is out of this milestone. This document changes no code, no hosted Supabase object and no deployment. Windows is marked supported only after the acceptance tests below pass on a real Windows machine; compiling or unit tests are not evidence.

Written from a read of the current sources. Anything marked *(verify)* was not tested here (no Windows machine was available).

## 0. Ground rules

1. Linux behaviour must not change. Every Windows addition lives in a new class selected by the existing `os.name` switch; Linux branches stay byte-for-byte equivalent, and the Linux regression suite (`make test`, `run_local.sh`, `run_pg17.sh`, `web/dev/run_checks.sh`, `extension/test/journey.mjs`, `scripts/test-live-consent.sh`) must stay green at every step.
2. Per-user only. No administrator rights, no service, no machine-wide hook: only a process in the user's own desktop session can see that user's desktop.
3. All collectors off by default and per-collector consent, exactly as on Linux. A collector that cannot work on Windows reports **UNAVAILABLE with a reason**, never "working" and never silently empty.
4. No hosted change. The web portal and the database are OS independent. The only OS-dependent value sent is the free-text `os.name + os.version` device label (`Uploader.os()`); no migration references it *(verify against the hosted schema read-only before the pilot)*.
5. Windows has its own consent texts and consent versions (naming, e.g., executable names instead of window classes). They never reuse a Linux consent record.

## 1. What already exists, and what is reusable unchanged

| Area | Class(es) | Windows status |
|---|---|---|
| Session state machine, recovery, outbox, sync, batches, journal, live updates | `agent/*`, `sync/*` | OS independent. Reuse. Needs file-semantics tests only (see risks). |
| Encryption of queued evidence | `secure/DataProtector` (AES-256-GCM, profile key in the OS store) | Reuse; only the key store differs. |
| Key store | `secure/OsKeyVault` | **Has a Windows branch** (DPAPI CurrentUser via `powershell.exe`, blob in `keys/*.dpapi`). Never run on Windows. Unverified. |
| Login startup | `platform/Autostart` | **Has a Windows branch** (a `.cmd` in the Startup folder, no supervision). Unverified; see 2.3. |
| Detached start | `daemon/AgentLauncher` | Windows-aware (`javaw.exe`, `NUL`); `setsid` is skipped when absent. Detached-process flags unverified. |
| Local control socket | `daemon/AgentSocket` | Unix-domain socket; works on Windows 10 1803+ with JDK 16+. Path limit 100 bytes; `XDG_RUNTIME_DIR` fallback does not exist on Windows (short `KEYRING_HOME` instead). |
| Packaging | `scripts/Package.java`, `pom.xml` profile `javafx-windows` | Builds a jpackage app-image with `keyring.exe`. Never built or run on Windows. |
| File durability | `util/Durable`, `util/ProcessLock`, `agent/SessionStore` | POSIX permission calls are skipped on non-POSIX filesystems (so **no 0600 equivalent is applied**: see 2.1 risk). |
| Screenshot pixel work | `collect/Pixelate`, `RobotScreenshots`, `DisplayTarget` | AWT `Robot` is portable; primary-display detection via `GraphicsEnvironment` is portable. Behaviour on Windows unverified. |
| CPU/memory telemetry | `collect/JdkSensor` | JDK MXBeans portable; `/proc` reads return null. Network, GPU, process probes (`collect/probe/*`) read `/proc`/`/sys`: Linux only. |

Not reusable (Linux-only today): `AppSources` (xprop), `IdleSources` (xprintidle), `BrowserInstaller` (hard-gated to Linux, writes a `#!/bin/sh` host), `analysis/Journal*` + `LogSources` (journalctl), `Makefile` and every `scripts/*.sh`.

## 2. Milestone W1: core agent (no optional collectors)

Goal: a standard (non-admin) Windows user can install, sign in, clock in, break, resume, clock out, lose the network, crash or log off, and have everything recover and sync, with every optional collector shown as **unavailable on this platform**.

### 2.1 Affected modules
- `cli/Main`, `daemon/StatusReport`, `ui/MainApp`: show each collector's platform state (UNSUPPORTED / UNAVAILABLE + reason); `keyring <collector> on` on an unsupported collector refuses with the reason and records no consent.
- `secure/OsKeyVault`: verify or replace the DPAPI path (2.2).
- `platform/Autostart`, `daemon/AgentLauncher`: login startup and detached start (2.3).
- `util/Durable`, `agent/SessionStore`, `util/ProcessLock`: **add an explicit owner-only ACL on the profile directory** (`AclFileAttributeView`, Windows branch only) instead of relying on inheritance; file replace with bounded retry when a scanner or reader briefly holds the target (`ATOMIC_MOVE` can fail with access-denied on Windows); confirm the lock file does not block `keyring status` reads.
- `daemon/AgentSocket`: confirm the socket works under the profile path; refuse with a clear message when the path is too long.
- `scripts/Package.java`, new Windows install/uninstall scripts, `pom.xml` (already has the win profile).
- Tests: a platform-selection test proving the Linux paths are untouched, new Windows-branch unit tests (fake runners), and the on-machine acceptance suite below.

### 2.2 Credential storage
- Current design: random profile key protected with DPAPI (CurrentUser) through `powershell.exe -NoProfile`, blob under `%USERPROFILE%\.keyring-agent\keys`. DPAPI keeps other Windows accounts out; it does not hide the key from other processes of the same user (the same trust level as Secret Service on Linux). Say so in the docs.
- Risks *(verify)*: PowerShell blocked or in Constrained Language Mode (AppLocker/WDAC/GPO) on managed machines; startup latency per call; Windows PowerShell 5.1 vs 7 differences; stdin encoding.
- Preferred approach: keep PowerShell DPAPI as the first implementation only if it passes the tests; otherwise call `CryptProtectData`/`CryptUnprotectData` directly (JNA, section 3.3). Do **not** fall back to a plaintext or password-derived key. If DPAPI is unavailable the agent refuses to store credentials and says why (same fail-closed behaviour as a locked keyring on Linux).
- A lost key with encrypted data present must still be detected, never silently regenerated (existing `DataProtector` rule). A Windows password reset by an administrator can make DPAPI blobs unreadable: that case must surface as "sign in again; N queued records cannot be decrypted", never as silent loss.

### 2.3 Installer, startup, uninstall (all per-user)
- **Packaging:** jpackage (JDK 21) app-image with the bundled runtime, wrapped as a **per-user** installer (`--win-per-user-install`, installs under `%LOCALAPPDATA%`; no UAC prompt). Build host needs WiX Toolset 3.x for the installer wrapper *(verify for JDK 21)*; a zipped app-image plus `install.ps1` is the fallback.
- **Login start:** replace the `.cmd` in Startup (flashes a console window, no restart on failure) with a per-user **HKCU `Run` entry** or an **at-logon scheduled task for the current user with restart-on-failure** (neither needs admin). Decide after testing; the agent must run in the interactive session.
- **Command:** a `keyring.cmd`/`keyring.exe` on the user's PATH (HKCU environment), no system PATH change.
- **Uninstall:** removes program files, the startup entry, the PATH entry and any registry keys the installer added. **Profile data (`%USERPROFILE%\.keyring-agent`) is kept by default**; a separate explicit, confirmed "remove my local data" step deletes it, after warning about un-uploaded records. Uninstall while a session is running stops the agent without clocking the user out and leaves the unsent evidence on disk for the next install.
- **Reinstall/upgrade:** keeps profile, sign-in and queue; collector consents survive only if their consent versions are unchanged.
- **Signing:** an unsigned installer and an unsigned agent that tracks activity will trigger SmartScreen and likely Defender/EDR. A code-signing certificate (organisation-trusted) is required for any real pilot. This is a blocker for deployment, not for development.

### 2.4 Dependencies
JDK 21 + `jpackage`, JavaFX 21 `win` classifier (already in the pom), WiX 3.x (build host only), Windows 10 1803+ / Windows 11 (Unix sockets), no new runtime library for W1 except possibly JNA if PowerShell DPAPI fails.

### 2.5 Acceptance tests on a real Windows machine (W1)
Environment: see section 5. Use a synthetic Supabase account and workspace on a **non-hosted-pilot** target (local stack or a synthetic project); evidence synthetic.

1. **Standard user:** install and run everything as a non-admin account that has no UAC elevation available. No prompt for elevation appears at any step.
2. **Install / reinstall / uninstall:** fresh install; upgrade over an existing one (profile, sign-in, queue, consents preserved); uninstall (program, startup entry, PATH gone; profile data kept); uninstall with "remove local data" (profile gone only after confirmation); reinstall afterwards starts clean.
3. **Credentials:** sign in; restart agent; reboot; sign in persisted. Inspect `%USERPROFILE%\.keyring-agent` with `icacls`: only the user (and SYSTEM) have access; no token or key in plaintext anywhere on disk (search the profile for the token). A second Windows account cannot decrypt the blob. With PowerShell blocked by policy the agent refuses with a clear message.
4. **Session lifecycle:** clock in, break, resume, clock out; times in IST on the portal; session and state visible to a manager.
5. **Collectors unavailable:** `keyring status`, the window, and `keyring <collector> on` each say UNSUPPORTED/UNAVAILABLE with the reason for apps, idle, screenshots, domains, logs, network/GPU/process; no consent is recorded; **no evidence of any optional kind exists on disk or on the server** after a full session.
6. **Offline queue and recovery:** (a) disable the adapter mid-session, work 10 minutes, clock out offline, re-enable: everything uploads once, no duplicates; (b) end the agent from Task Manager mid-session; restart: the interruption is shown and needs acknowledgement; (c) log off and log on mid-session; (d) sleep/hibernate and resume; (e) forced power-off of a VM mid-write: no corrupt queue, no partially written file; (f) expired token while offline then online.
7. **File semantics:** run with Windows Defender real-time scanning on and with a second reader (Explorer/`type`) on the queue directory; no access-denied loss; retry then success.
8. **No capture outside a session / before opt-in:** with a user who never ran a consent command, run a whole session and inspect profile and server: zero optional evidence. Outside a session (agent running, not clocked in): nothing is sampled.
9. **Control socket:** only the owner can connect (second Windows account cannot); no TCP listener (`netstat -ano` shows none from the agent); long profile path refused with the message.
10. **Linux regression:** the full Linux suites above pass on the same commit.

## 3. Milestone W2: optional collectors

Each stays **off by default**, needs its **own consent** (text shown, "yes" typed), is **UNAVAILABLE with a stated reason** when it cannot work, never falls back to a broader or different method, never asks for administrator rights, and never captures outside a clocked-in session or before opt-in. Consent versions are Windows-specific.

### 3.1 Collector matrix

| Collector | Windows method | Consent | If denied or unavailable | Main risks |
|---|---|---|---|---|
| Foreground application (`apps`) | `GetForegroundWindow` → `GetWindowThreadProcessId` → `QueryFullProcessImageName`; executable file name only (lowercase, e.g. `chrome.exe`); **never a window title** | own consent; approved-list based as on Linux (unlisted = `OTHER`) | elevated or protected process, secure desktop, lock screen → that sample is "unavailable", not guessed; blocked by EDR → state UNAVAILABLE with reason | name namespace differs from Linux window classes (separate approved list/policy per OS); UWP apps appear as `ApplicationFrameHost.exe` |
| Idle time (`activity`) | `GetLastInputInfo` | own consent | API failure → UNAVAILABLE; the rating/idle numbers say "not measured" | RDP/disconnected sessions; fast user switching |
| Screenshots | AWT `Robot` of the primary display (auto) or one chosen display, same blur/interval/consent rules; auto re-detection each capture as on Linux | own consent + `live-screenshots` separate | no OS prompt exists on Windows; failures (locked screen, secure desktop/UAC, RDP disconnected, protected content) record "capture failed: reason", never a blank image presented as a screenshot | DPI scaling and multi-monitor coordinates; black frames from protected windows; the disclosure must describe Windows behaviour |
| Browser domains | native messaging host + the existing extension; manifest registered per user in **HKCU** (`Software\Google\Chrome\NativeMessagingHosts\<host>`, `Software\Chromium\...`, `Software\Mozilla\NativeMessagingHosts\<host>`; default value = manifest path); host launcher is a `.cmd`/`.exe`, not `/bin/sh`; same extension ids | own consent (apps must be on too, as today) | registry write blocked by policy, or browser policy blocks native messaging or the extension → UNAVAILABLE, shown by `keyring domains status`; the extension itself is still loaded by the user manually | binary stdio and CRLF handling in the host; Edge and others out of scope; extension still not force-installed |
| System logs (`monitor`) | Windows Event Log through a bounded `wevtutil`/`Get-WinEvent` read of an **allow-list of channels and event ids** (Application, System); **no message text stored**, only id, level, provider, time | own consent | Security channel needs admin: **not used**; channel unreadable → that source UNAVAILABLE | the Linux rules/parser are journal-specific; new parser and rule set required; this is the largest and least certain item. May be descoped to "UNSUPPORTED on Windows" for the first release |
| CPU/memory telemetry | JDK MXBeans (portable) | as on Linux (check its current consent path before enabling) | network, GPU, process probes: UNSUPPORTED on Windows | do not report Linux-only metrics as zero |
| Live updates / live evidence / live screenshots | unchanged; they only forward what the above produce | each separate, applies from next clock-in | unchanged | depend on W1 sync passing |

### 3.2 Affected modules
`activity/AppSources`, `activity/IdleSources`, `activity/BrowserInstaller`, `activity/NativeHost`, `analysis/LogSources` and a new Windows log source + `Rules`, `collect/RobotScreenshots`, `collect/probe/*`, `daemon/AgentDaemon` (source selection), `auth/SupabaseConfig` (per-OS defaults), consent texts and versions, rating policy starter, `docs/agent/installation.md` (only after support is real), extension manifests (host name unchanged).
New package `com.keyring.platform.windows` holding the Windows implementations, loaded only on Windows.

### 3.3 Dependencies
- **JNA** for `user32`, `kernel32`, `advapi32` (Windows-only Maven profile so the Linux build and jar are unchanged). Reason: the project is on Java 21, where the foreign-function API is still preview, and PowerShell `Add-Type` per sample is slow and commonly blocked by AppLocker/AMSI.
- `reg.exe` for HKCU native-messaging keys (or `java.util.prefs` is not suitable; use `reg add` with fixed arguments).
- No new hosted dependency.

### 3.4 Installer approach
Same per-user installer as W1; `make browser` equivalent is `keyring browser install` on Windows (HKCU keys + `%LOCALAPPDATA%\KeyRing\native-host\*.json`/`.cmd`); `keyring browser uninstall` removes those keys and files. No collector is enabled by installing.

### 3.5 Acceptance tests on a real Windows machine (W2)
Per collector, with a fresh standard-user profile and a synthetic account:
1. **Off by default:** after install and a full clocked-in session, no application, idle, screenshot, domain or log record exists locally or on the server.
2. **Opt-in boundary:** after the user types `yes` to one collector, only that collector produces records, only after the next sample, and only while clocked in; the others remain off. After `off`, sends and captures stop immediately.
3. **Outside a session:** the agent running and signed in but not clocked in (or on a break): zero records for every collector, including a captured screenshot count of zero and no domain event from the extension.
4. **Denied/unavailable paths**, each shown to the user with a reason and recording nothing misleading: PowerShell blocked (policy), AppLocker blocking the helper, elevated foreground window, locked workstation, RDP disconnected, registry key write denied, Chrome/Firefox policy blocking the extension or native messaging, event channel unreadable, EDR/Defender quarantining the helper.
5. **Screenshots:** primary display auto-detected after a monitor change (docked/undocked); chosen display strict; 125%/150% DPI; two monitors; images arrive blurred per the setting; first capture one interval after clock-in; private viewer shows them only to authorised Owners/Admins.
6. **Domains:** Chrome and Firefox (and Chromium if tested) report only the registrable domain, nothing in private windows, nothing outside a session; HKCU registration and removal work as a standard user; the extension id restriction holds (a different extension cannot connect).
7. **Logs:** only allow-listed event ids; no message text on disk or the server; no admin rights requested.
8. **Consent versioning:** changing an approved list or interval turns the collector off and asks again, exactly as on Linux.
9. **Linux regression:** unchanged suites green.

## 4. Order of work
1. W1 on a Windows VM: ACL + file-replace hardening, decide DPAPI mechanism, startup mechanism, per-user installer/uninstaller, UNAVAILABLE surfacing, tests 2.5.
2. W2a: foreground app, idle, screenshots (JNA + existing Robot).
3. W2b: browser domains registration.
4. W2c: logs (or formally descope).
5. Only then: pilot documentation, then a *separate* explicit decision to mark Windows supported. Windows is never added to `docs/agent/installation.md`'s supported list before steps 1-4 pass on hardware.

## 5. Windows test environment needed
- **Windows 11 (23H2 or later) and Windows 10 22H2**, physical or full VM (Hyper-V/VMware), each with:
  - a **standard user** account (no admin) as the test user, a second standard account (cross-user isolation), and a separate admin account for setup only;
  - Windows Defender real-time protection **on**, SmartScreen on; one managed-style profile with PowerShell Constrained Language/AppLocker policy to exercise the denied paths;
  - two displays (or two virtual displays) and a 125%/150% scaling setting; an RDP session for the disconnected-session case;
  - Google Chrome, Firefox, Chromium (for the extension journeys), system time zone not IST (to confirm IST display).
- Build host: JDK 21 with `jpackage`, Maven, Node 22, WiX 3.x; ability to sign with a test certificate.
- A synthetic Supabase project or the local stack reachable from the VM; **not** the hosted pilot project.
- Ability to cut the network (virtual adapter toggle), snapshot/revert, and hard power-off the VM.

## 6. Remaining blockers and open decisions
1. No Windows machine is available to this work: every Windows branch (DPAPI, Startup, launcher, packaging) is untested.
2. Code-signing certificate and SmartScreen/EDR reputation for any real deployment.
3. Decision: PowerShell DPAPI versus direct DPAPI through JNA (depends on test 3 of W1 under a managed policy).
4. Decision: HKCU `Run` versus a per-user scheduled task for login start.
5. Decision: log monitoring on Windows (new parser/rules, allow-list) versus leaving it UNSUPPORTED in the first Windows release.
6. Windows consent texts and the disclosure wording need the same review as the Linux ones, and a corrected notice, approved retention/deletion rules and verified hosted access boundaries remain the gate for any real employee rollout (unchanged from the Linux pilot).
7. Windows has no OS-level screen/idle permission prompt, so "permission denied" is mostly policy, AV/EDR or session state; what the organisation's endpoint tooling will block is unknown until tested on its machines.
8. Linux hosted pilot and its gates are unaffected and independent of this plan.
