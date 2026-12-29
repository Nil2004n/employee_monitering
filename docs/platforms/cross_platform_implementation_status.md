# Cross-platform implementation status (first slice)

Companion to `docs/platforms/cross_platform_agent_plan.md`. **No Windows or macOS is supported. Nothing here is installed-platform verification on Windows or macOS.** The Linux/X11 pilot scope, `docs/agent/installation.md` and the README are unchanged. Nothing was committed, pushed, deployed or sent to a hosted project; no migration was touched.

**Update 2026-12-08:** sections 1-9 record the first slice and are partly historical. Where they say "never run on Windows", section 10 supersedes them for **GitHub Actions `windows-latest` runner** evidence only. That is not a Windows 11 desktop, not an installed MSI and not a release check; Windows and macOS remain **unsupported**.

Status words: **implemented-locally-tested** (code + unit tests with fakes, run on Linux), **installed-verified** (run from an installed package on that OS), **not verified on target**, **blocked / not implemented**.

## 1. Environment actually available
| Item | Result |
|---|---|
| Host | Linux x86_64 (Kali, kernel 6.19), JDK 21, Maven wrapper, Node 24 |
| Windows 11 x64 | **not available** (no machine, no VM image; `pwsh` for Linux cannot exercise DPAPI/ACL) |
| Apple Silicon Mac | **not available** |
| Signing credentials (Authenticode, Developer ID, notarization) | **not available** |
| Managed-policy Windows (AppLocker/Constrained Language) | **not available** |
| Hosted project | not contacted |

So **F1, F2, F3a/F3b, R1, R2 were not run.** Native decisions that depend on them (D1 DPAPI mechanism, D2 Windows startup method, D4 ACL policy, D6 macOS Keychain approach) remain **provisional/open**; nothing was finalised.

## 2. Baseline (before any change)
`mvn -o test`: **319 tests, 0 failures, 0 errors** (Linux). No pre-existing failures observed.

## 3. Changes by stage

### Stage 1: shared boundaries and core agent
* `platform/HostOs` (new): one OS and architecture detection; declared targets Linux x86_64, Windows x64, macOS aarch64; every other combination fails clearly (`keyring agent run|start|install` refuses; developer override `KEYRING_ALLOW_UNSUPPORTED_PLATFORM=1`). Rewired `OsKeyVault.forCurrentOs`, `Autostart.currentOs`, `collect/probe/Platform.current`, `AgentLauncher` to it with identical results on Linux.
* `platform/ProfileAccess` (new): POSIX 0700 (unchanged behaviour) and an NTFS owner-only inheritable ACL that is **read back; fails closed** before secrets are written. Wired into `SessionStore.ensureDir` (every entry point) and `AgentDaemon`. It replaces the earlier daemon-only ACL code, which was never applied by the CLI path.
* `util/Durable.replace` (new logic): **Windows-only** bounded retry (5 extra tries, about 0.6 s) for file-sharing violations on the atomic rename; access-denied and every other error are thrown at once; the atomic move and its non-atomic fallback are unchanged.
* `platform/PlatformCapabilities` + `CollectorState` (new): on Windows and macOS **no optional collector is offered in the core profile**. An enable attempt is refused **before any disclosure or consent** in the CLI (`monitor`, `activity`, `apps`, `domains`, `screenshots`, `live-evidence`, `live-screenshots`) and in the daemon for every client (`*-set` with `enabled=true`, so the window too); no consent is recorded and nothing is collected. Linux is never refused. One state vocabulary (off, unsupported, permission denied, permission withdrawn, not measured, active) with mappings from the three existing state enums; none of the gap states is zero activity. `live` (lifecycle updates) is shared sync logic and is not refused.
* `platform/LocalData`, `KeyVault.delete`, `keyring data [status|delete]` (new): explicit local deletion. Separate from uninstall; refuses while the agent runs or a session is open; typed confirmation (or `--confirm`); deletes only KeyRing-recognised names and the profile key-store entry; never follows or removes symbolic links; refuses a root, the user's home, relative paths; states that records already uploaded are not deleted and that unsent records will be lost.
* Not done in Stage 1: per-OS split of `OsKeyVault`/`Autostart` into classes; replacing the Windows `.cmd` startup; macOS `bootstrap/bootout` in `Autostart.uninstall`; a native-access library; control-channel peer check on Windows (the code still relies on the owner-only directory there). These wait on F1/F2.

### Stage 2: packaging
* `scripts/package-windows.ps1` (per-user MSI via `jpackage`, separate `-Release` signing path using `KEYRING_WIN_CERT_THUMBPRINT` from the build machine) and `scripts/package-macos.sh` (ad-hoc test build; `--release` does Developer ID signing, `notarytool`, `stapler`, `spctl`, using `KEYRING_MAC_SIGN_IDENTITY` and `KEYRING_NOTARY_PROFILE`). Syntax-checked only (`sh -n`, PowerShell parser). **Never run; unverified.** No credential is in the repository.
* `.github/workflows/ci.yml`: non-deploying `mvn test` on Linux, Windows and macOS-14 runners plus an image-build check; Windows/macOS jobs are informational (`continue-on-error`). Never run (not pushed). A green job would be a CI unit-test result, not installed verification.
* Linux package path unchanged. Built in a scratch copy (the user's agent runs from `dist/`, which was not touched): `java scripts/Package.java` produced `keyring-agent-0.2.0-phase2-linux-x86_64`(.tar.gz); extracted by the standard user into a temporary folder; `keyring help` ran; the jar contains the new classes; **no JNA or other Windows/macOS library is in the Linux package**. This is a **build-and-launch smoke on one machine, not the M1 installed-artifact suite.**
* **Not done:** the M1 installed-artifact suite on any OS (needs a local test stack wired to the installed package; on Linux it was not attempted in this pass), upgrade/uninstall/reinstall runs, Windows per-user installer and macOS `.app`/`.dmg` builds.

### Stage 3: collectors
**Not implemented on Windows or macOS** (no native adapter written): foreground app, idle, screenshots, browser domains, system logs. Reason: each needs a target machine to verify, and unverified adapters are not to enter a release path. They are held off by `PlatformCapabilities`; enabling one later is a deliberate, per-collector change. System logs on Windows/macOS stay unsupported pending decision D3.
**Open data decisions (not decided here):** O1 (already queued records after withdrawal), O2 (automatic resume), O3 (uploaded evidence). Current Linux behaviour for evidence queued before an `off` has **not yet been characterised** and no Linux behaviour was changed.

## 4. Matrix
| | Linux x86_64 / X11 | Windows 11 x64 | macOS Apple Silicon |
|---|---|---|---|
| OS/arch detection, unsupported combinations fail clearly | implemented-locally-tested | implemented-locally-tested (strings only) | implemented-locally-tested (strings only) |
| Profile protection | existing POSIX verified; unchanged | ACL implemented-locally-tested with a fake view; **not verified on target** | POSIX path unchanged code; **not verified on target** |
| Credential storage | existing, verified (Secret Service) | DPAPI code exists; **not verified on target**; D1 open | `security` code exists; **not verified on target**; D6 open |
| Windows file-replace retry | n/a | implemented-locally-tested (fake mover); **not verified on target** | n/a |
| Login startup | existing, verified | `.cmd` exists, **not verified**; D2 open | LaunchAgent exists, **not verified** |
| Collectors refused with a reason, no consent recorded | n/a (Linux unchanged) | implemented-locally-tested (selection logic); **not verified on target** | same |
| Local data deletion (`keyring data`) | implemented-locally-tested | implemented-locally-tested; **not verified on target** | same |
| Installer | tar.gz image built and launched once (smoke) | script written, **never run** | script written, **never run** |
| Foreground app / idle / screenshots / domains | existing, verified (Linux) | blocked (needs Windows machine) | blocked (needs Mac; screenshots also F3) |
| System logs | existing, verified | unsupported (D3) | unsupported (D3) |
| Core M1 suite on installed artifact | **not run** | **not run** | **not run** |

## 5. Tests run
| Command | Result |
|---|---|
| `mvn -o test` (baseline, before changes) | 319 tests, 0 failures |
| `mvn -o test` (final tree) | **345 tests, 0 failures, 0 errors, 0 skipped** (26 new: `HostOsTest` 4, `PlatformCapabilitiesTest` 5, `LinuxSelectionTest` 5, `ProfileAccessTest` 4, `DurableRetryTest` 4, `LocalDataTest` 4) |
| `sh scripts/test-live-consent.sh` | all passed |
| `sh scripts/test-screenshot-renewal.sh` | 14 passed, 0 failed |
| `java scripts/Package.java` in a scratch copy, extract, `keyring help` | built and launched (smoke) |
| `sh -n scripts/package-macos.sh`; PowerShell parser on `package-windows.ps1`; YAML parse of `ci.yml` | syntax OK only |
Not re-run (unaffected by these changes: no web, SQL or extension file was touched): `web/dev/run_checks.sh`, `supabase/tests/run_local.sh`, `run_pg17.sh`, `extension/test/journey.mjs`. The final-tree Linux regression gate is therefore **partial**; run those four before any release candidate.

## 6. Still needed
* **Windows 11 x64 machine** (standard + second standard + admin account; Defender on; one managed-policy profile): F2 (DPAPI mechanism, ACL with `icacls`, startup method, rename vs scanner, packaged launch, local-control isolation), then the M1 suite on the installed MSI.
* **Apple Silicon Mac** (standard + second standard user): F1 (Keychain from the packaged runtime and a LaunchAgent, socket path, LaunchAgent restart), F3a (Screen Recording behaviour), then the M1 suite.
* **Signing credentials:** Authenticode certificate (R2), Apple Developer ID + notarization profile (R1, F3b).
* **Approvals/decisions:** D1, D2, D3, D4, D6, O1-O3; WiX 3.x versus the JDK in use.
* Smallest next native action: on the Windows machine run F2 steps 1-3 (build the zip image, install per user, DPAPI round trip with `icacls` of the profile); on the Mac run F1 steps 1-3 (build the image, launch as a standard user, Keychain round trip).

## 7. One Makefile, per-OS task files (added after the first slice)
* `Makefile` detects the OS (`$(OS)=Windows_NT`, else `uname -s`) and includes only `mk/linux.mk` (the previous Makefile, unchanged apart from its header and a `setup-linux` alias) or `mk/windows.mk`. `make setup` runs the detected OS; `make setup-linux` / `make setup-windows` work on the matching OS and refuse with a message elsewhere. macOS has no task file yet.
* Evidence: `make -n <target>` output for 16 Linux targets (setup, deps, build, test, package, start, stop, login, clock-in, break, browser, install, ...) is byte-identical to the previous Makefile. **Not run for real on Linux in this step** (dry runs and `make help`/`deps-check` only).
* `mk/windows.mk` + `scripts/windows/keyring.ps1` (build, per-user PATH, owner-only profile through `icacls`, settings file from the public config, start/stop/login/clock-in...): **PowerShell parse check only; never run on Windows**; needs GNU make on Windows. `make browser` on Windows prints that it is not available (no registry-based native-host registration exists yet; collectors are unsupported there).

## 8. Windows collectors and browser host (implemented, UNVERIFIED on Windows)
* `activity/WindowsProbe`: one long-lived PowerShell helper (Win32 `GetLastInputInfo`, foreground process name only; no title or command line) behind the existing idle and foreground-app seams. Selected for `os.name` Windows in `IdleSources`/`AppSources`. Screenshots reuse the existing AWT `RobotScreenshots` (no Wayland rule applies).
* `platform/PlatformCapabilities`: `activity`, `apps`, `domains`, `screenshots` on Windows stay **refused** unless `KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS=1` (`make windows-collectors-on`). System logs are never offered on Windows; macOS unchanged (all refused).
* Consent is per OS: the consent version gets `+windows-1` on Windows only; Linux versions are byte-identical.
* `BrowserInstaller` Windows branch: per-user `HKCU` native-messaging keys (Chrome, Chromium, Edge, Firefox), a `.cmd` launcher using `java.exe` (not `javaw.exe`, which has no stdio).
* `make setup` on Windows also writes a starter policy and approved names using Windows executable names; `make browser`, `make consents`, `make windows-collectors-on|off`.
* Tests: `mvn -o test` 353 tests, 0 failures (fakes only). Also run on Linux: `test-live-consent.sh` (26 passed), `test-screenshot-renewal.sh` (14 passed), `extension/test/journey.mjs` (14 passed, Chrome unverified), `web/dev/run_checks.sh` (69/69). SQL suites not run (no SQL touched).
* **Nothing above has run on Windows.** Open measurements for the first Windows test: PowerShell start-up and CPU at a 2 s sample rate, Defender/AppLocker/Constrained Language behaviour, a locked desktop or elevated foreground window (reads as a gap), `reg.exe` and the `.cmd` host in Chrome/Edge/Firefox.

## 9. Windows flow: install-win, setup-win (written on Linux, never run on Windows)
`make install-win` (JDK 21 Temurin via winget, Maven via winget or a SHA-512-checked Apache archive, Firefox if missing), `make setup-win` (= `make setup`: build, user PATH for `keyring` and `keyring-ui`, owner-only profile, settings, starter policy), `make login <email>`, `keyring-ui`, `make browser`. PowerShell parse check and `make -n` dry runs only. The Windows winget ids and the Temurin PATH behaviour are unverified assumptions.

## 10. CI evidence (GitHub Actions, refreshed 2026-12-12)
Source: workflow `.github/workflows/ci.yml`; no deployment, no secrets, no artifact upload, hosted Supabase not contacted. **Windows evidence is from GitHub-hosted runners**: `windows-latest` (Windows Server 2025 Datacenter) and `windows-2022` (Windows Server 2022 Datacenter, the closest hosted stand-in for a Windows 10-era machine and **not Windows 10**), with Windows PowerShell 5.1 and PowerShell 7.6 observed in the logs; the runners have no interactive desktop user. **Linux evidence is from `ubuntu-latest`.** The Windows job is informational (`continue-on-error`) and the macOS job is manual-only (this private repository has no macOS runner of the type the workflow asks for).

### 10.1 Current verified state (run 48048070059, commit `507a6e9`; Linux, windows-latest and windows-2022 all green)
| Check | Kind of evidence | Result |
|---|---|---|
| Linux unit tests | fakes + unit tests, ubuntu-latest | 392 run, 0 failures, 0 errors, 5 skipped (the real-Windows tests) |
| Linux package build, extracted-package smoke (`keyring help`, no native-access library), consent script | built artifact launched on the runner | passed; consent script 26 passed, 0 failed |
| Windows unit tests (both runners) | fakes + unit tests + **real Windows calls** (PowerShell probe helper, DPAPI round trip, NTFS ACL read-back, per-user registry, **the real `wevtutil` Application log read plus one `eventcreate` error event seen once with no message text**) | 392 run, 0 failures, 0 errors, 19 skipped (Linux-only classes); `WindowsNativeTest` 5 of 5 ran, none skipped |
| Windows setup-script logic self-test (`scripts/windows/test-common.ps1`) | native shell, decision logic with fakes and temp folders | 61 passed, 0 failed under **PowerShell 7.6** and 61 passed, 0 failed under **native Windows PowerShell 5.1**, on both runners |
| `make help`, missing `WS`/`MSG` (exit 2 with usage), foreign-OS refusal (exit 2) | native shell, real GNU make 4.4.1 (Chocolatey) | passed with bash as make's shell **and** with cmd.exe (sh/bash hidden from PATH) |
| `make setup-win` through GNU make and `powershell` (5.1) | native shell, built image | passed: package built, validated (`keyring.exe help`), one user PATH entry, owner-only profile, settings loaded by the real loader, starter policy; the output states whether the terminal sees the new PATH |
| Package exists, `KEYRING_EXE` resolves, zip produced, profile ACL grants nothing to Everyone/Users/Authenticated Users | built image on runner | passed |
| Repeat setup keeps exactly one KeyRing PATH entry; unrelated and look-alike entries preserved | built image, user registry on a disposable runner | passed |
| **Setup replaces the package while a terminal (`cmd.exe`) sits inside the old package folder** | built image, a real held folder | passed; the log shows the fallback ran ("its contents were moved aside") |
| Setup refuses while an agent runs from the package; old executable and PATH unchanged | built image, real agent | passed |
| A failed build (injected through a missing `MVN`) leaves the previous package usable, PATH unchanged, no leftover folder | built image | passed (the `CreateProcess error=2` annotation is this intended failure) |
| Agent start, status, stop | built image, real agent | passed |
| Optional collectors (apps, domains, screenshots, **log monitoring**) refused by default **with the stated reason**, no consent file written | built image | passed |
| Experimental switch lifts the refusal for `make` targets even from a stale environment; a piped answer is refused with "no terminal to confirm in"; nothing recorded; switch restored afterwards | built image | passed (includes `keyring monitor on`: the Windows Event Log consent text is shown) |
| `make browser` registers the per-user native host (Firefox/Chrome/Edge on the runner); uninstall removes it | built image, per-user registry | passed |
| `keyring data status` | built image | passed |

### 10.2 What this does NOT establish
* Not a Windows 11 or Windows 10 desktop session: no logged-in interactive user, so real **foreground-application, idle-time and screenshot capture** was not exercised. The Windows collectors remain implemented but unverified and are off by default. The Event Log test shows a real event is read once on a server image; it does not show what a normal user's log contains.
* Not an MSI install, upgrade, uninstall or reinstall; not a signed artifact (R2 not run). The package is the unsigned app image and zip built by `scripts/Package.java`.
* Not the browser extension (or its toolbar popup) loaded in a real Chrome, Edge or Firefox on Windows; not the M1 acceptance suite from an installed package; not Defender/SmartScreen/AppLocker behaviour; not a managed-policy profile.
* Not macOS at all (F1, F3, R1 not run).
* A green job is a runner result. **No OS or collector is marked supported.**

### 10.3 What CI found, in order (all fixed; evidence is the run IDs)
| Run (commit) | Windows result | Linux result | Cause and fix |
|---|---|---|---|
| 47997769416 (`31f3ecf`) | `make setup-win` stopped at the x64 guard ("found x86") | passed | the PowerShell that make started reported `x86` (observed); the make executable's own architecture was not logged, so "32-bit make" is inferred. The guard read the process architecture, not the OS architecture. Fixed: OS architecture first (`scripts/windows/common.ps1`), WOW64 precedence in the fallback, ARM64/ambiguous/unknown refused; Java side checks the OS architecture too (`HostOs`) |
| 48004694077 (`70e0559`, audit fixes B1-B14) | `make setup-win` stopped: JDK not found; forced `SHELL=cmd.exe` died ("empty variable name") | passed | `Refresh-Path` rebuilt PATH from the registry and dropped the Java on the process PATH. Fixed: merge instead of replace (`Merge-PathLists`), `JAVA_HOME` read-only; the cmd.exe variant now hides sh/bash from PATH instead of passing `SHELL=` (root cause of the make start-up error not determined) |
| 48005571134 (`365e2cf`) | `make setup-win` passed; the package check failed: `keyring help` exit 4 | passed | the Windows starter app list contained `notepad++`, rejected by the config loader. Fixed: entry removed, setup re-validates the written settings, `WindowsStarterConfigTest` loads the starter lists with the real loader |
| 48006779693 (`49dcef7`) | all installed-package checks passed except the experimental-switch step | failed: one time-of-day flake | `ActivityWorkerTest` crossed a real minute boundary mid-test (06:59:59.7-07:00:00.2); fixed by seeding its fake clock 10 minutes ahead (reproduced by seeding behind). The CI step wrongly expected "not enabled"; the CLI correctly refuses piped consent: assertion corrected |
| 48010884417 (`49942ab`) | all 22 steps passed | all steps passed | none |
| 48020037534 (`91025f8`), 48048070059 (`507a6e9`) | all steps passed on both Windows runners (the second adds the held-folder step) | passed | none; see 10.1 |

### 10.4 Audit items B1-B14 (commit `70e0559`, then the CI fixes above)
B1 (missing screenshot no longer blocks a session; terminal `unrecoverable` state), B3 (activity reads outside the lock; clock-out does not wait), B13, B4, B12, B5/B6, B7, B8/B10, B2/B14, B9 and B11 are implemented. Verified with unit tests with fakes (B1, B3, B4, B12 POSIX, B13, HostOs) on Linux and the Windows runners; the PowerShell items (B5/B6, B8, B10, B2, B14) by the native self-test and the installed-package CI steps; B7 by the make steps. **Awaiting a real Windows machine:** the Windows ACL branch of B12 on a real profile, and everything in 10.2. O1, O2, O3 and a full Windows uninstaller were not decided or built.

### 10.5 Matrix update (additions to section 4; Linux column unchanged)
| | Windows: CI runner evidence | Still needed on a real machine |
|---|---|---|
| OS/arch decision | native 5.1 and 7 self-test; Java `HostOs` unit tests | run on a real x64 and, if available, ARM64 machine |
| Setup (`make setup-win`) from the built image | passed through GNU make + Windows PowerShell 5.1, bash and cmd.exe shells, including a held old-package folder | same on a clean Windows 10 and Windows 11 account, standard user, Defender on |
| Replace safety, PATH idempotence, refusal while running | passed on the runners | same, with real Explorer windows and real terminals |
| Agent start/status/stop, profile ACL, DPAPI, registry host | passed on the runners | same, with an interactive desktop |
| Collectors: foreground app, idle, screenshots, domains | refused by default (verified); experimental switch lifts the refusal (verified); **capture not exercised** | F2: real foreground/idle/screenshot readings, probe cost at a 2 s rate |
| Log monitoring (Windows Event Log) | real `wevtutil` read plus one written error event seen once without message text, on both runners; 13 fake-wevtutil tests | what a real user's Application/System log produces; the event ids and data layout (taken from Windows documentation knowledge, not seen on a user machine) |
| Installer | unsigned app image and zip only | per-user MSI (WiX), signing (R2), upgrade/uninstall/reinstall |
| Browser extension | host registration and the `.cmd` launcher only | load the extension (Chrome, Edge, Firefox temporary add-on), see the popup and a domain reach the agent |

### 10.6 Smallest next native verification
On a disposable Windows 10 x64 or Windows 11 x64 machine with a standard account, Defender on: `make install-win`, `make setup-win`, `make login <email>` against a test project, open `keyring-ui`, load the extension in Chrome or Edge from `extension\chromium` and in Firefox as a temporary add-on, then (only with explicit consent typed by the person) `make windows-collectors-on`, restart the agent, and exercise one collector at a time while recording CPU and first-read latency. Until that has run, Windows is not supported and no collector is verified.

## 11. First contact with a real Windows machine (user-reported; recorded, not CI)
A tester ran the flow on a real Windows machine (version not recorded). What they hit, and what was done; **none of these fixes has been confirmed on that machine yet**.
| Report | Cause | Status |
|---|---|---|
| `keyring-ui` "not recognized" right after `make setup-win` | the terminal was opened before the user-PATH change (stale environment); confirmed solved by the tester ("the terminal was stale") | explained; `make setup-win` now prints the window's full path and whether the current terminal sees the new PATH; `make ui` starts the window by full path |
| `make consents` refused ("not available on Windows in this release") right after `make windows-collectors-on` | the switch is a user-level variable that an already-open terminal, and an agent started from it, never receives | fixed: every `make` target reads the user-level switch itself (`Update-CollectorSwitch`); a direct `keyring ...` command in an already-open terminal still needs a new terminal; CI-checked |
| `make setup-win`: "cannot move ...\dist\keyring-agent-... Access to the path is denied" | the old package folder itself was held (a terminal or Explorer window inside it); the folder cannot be renamed but its contents can | fixed in `507a6e9`: contents are moved aside instead (CI reproduced it with a real `cmd.exe` in the folder); not yet confirmed on the tester's machine |
| Chrome/Edge "cannot read manifest.json" | **cause not confirmed.** The repository manifest is valid JSON and loads in real Chromium; `make setup-win` does not create any extension file; the likely cause is the wrong folder selected in Load unpacked (it must be `extension\chromium`, not `dist` or the clone root) | open: diagnostics were given; the exact error text and path are still needed |

## 12. Windows log monitoring (experimental; decision D3 taken on request)
`analysis/WindowsEventLogSource` reads the Windows **Application** log (config `logs.sources` value `user`) and, when configured, the **System** log (`system`) with the built-in `wevtutil.exe`: no administrator rights, never the Security log, nothing done to gain access. The position is the `EventRecordID` plus a baseline time (nothing older than "now", no repeats); only errors/criticals and a few power/resource events are selected; event XML is parsed with DOCTYPE and entities refused; no message text is kept; an application is named only if it is in `logs.approved-apps` (a starter list is written by `make setup-win`); permission denied is reported as such (never zero events); a cleared log resets to "now". Categories: application crash (Application Error, .NET Runtime), hang, service failure, sleep/resume, resource pressure, other error; connectivity is not offered on Windows. It sits behind the same experimental switch, with its own Windows consent text and a per-OS consent version (`log-monitoring/1+windows-1`; Linux unchanged). Evidence: 13 fake-`wevtutil` tests, a starter-settings test with the real config loader, the real-`wevtutil` test on both Windows runners (10.1), and CI checks that `keyring monitor on` is refused by default and that, with the switch, the Windows text is shown and a piped answer is refused. **Unverified:** the Windows event ids, provider names and data layout were taken from knowledge of Windows, and what a real user's logs contain.

## 13. Browser extension 0.2.0 and the toolbar popup
The extension gained a toolbar button (key icon) and a text-only status popup: agent connection (with the fix command if not connected), domain reporting on/off (with the commands), and what the current tab would report (the registrable domain only, or why nothing). No new permission, no network request, nothing stored, no address/title/content shown; the native host now also forwards the agent's own short message so the popup can say why reporting is off. Evidence: 19 extension unit tests, a `NativeHostTest`, and the Chromium + Firefox ESR journeys on Linux (16 passed, 1 unverified: Google Chrome not installed; the Chromium journey opens the popup and reads its text). Not verified on Windows in a real browser. `make browser` and the Windows `browser` step copy the popup files and icons into the Firefox build.

## 14. Window: Clock in starts the agent, Clock out stops it (added 2026-12-12; Linux-tested, not yet run on Windows)
`ui/AgentLifecycle` (plain Java, no JavaFX) now drives the window's buttons. **Clock in** starts the agent first if it is not running, then clocks in (nothing is clocked in if the agent cannot start). **Clock out** clocks out, waits (up to 60 s) for that session's evidence to upload, then asks the agent to shut down and waits for it to be gone. It never waits when nothing can upload (signed out, or the last upload failed), never claims uploads it cannot see, never stops the agent if the clock-out itself was refused, and stopping never deletes anything: unsent records stay on disk for the next run. The window also shows the clocked-out state and a final elapsed time at once instead of a stale "ongoing". Opening the window still starts the agent (existing behaviour, needed for sign-in and consents); the command-line `keyring clock-out` does not stop it.
Evidence: 10 unit tests with a fake agent and fake clock (start order, refused clock-out, failed/stuck/absent uploads, an agent that will not stop, an unreadable status), and a real click-through of the actual JavaFX window under a virtual display with a throwaway profile on Linux: Clock in gave a RUNNING session, Clock out gave CLOCKED_OUT with 0 agent processes left, Clock in again started a new agent and a new session. Not run on Windows, and not run signed in against a server (the upload wait is covered by the fake-agent tests only).

## 15. Work not done
* Windows/macOS installers (MSI, `.dmg`), signing, a Windows uninstaller, macOS collectors and logs, O1-O3, any real-Windows or real-Mac verification, and the Chrome/Edge manifest report in section 11 (cause unconfirmed).
