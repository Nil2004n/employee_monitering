# Cross-platform implementation status (first slice)

Companion to `cross_platform_agent_plan.md`. **No Windows or macOS is supported. Nothing here is installed-platform verification on Windows or macOS.** The Linux/X11 pilot scope, `installation.md` and the README are unchanged. Nothing was committed, pushed, deployed or sent to a hosted project; no migration was touched.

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

## 10. CI evidence (GitHub Actions, 2026-12-08)
Source: workflow `.github/workflows/ci.yml`, no deployment, no secrets, no artifact upload, hosted Supabase not contacted. **Windows evidence is from the `windows-latest` runner** (Windows PowerShell 5.1.26100 and PowerShell 7.6 observed in the logs; the runner has no interactive desktop user). **Linux evidence is from `ubuntu-latest`.** The Windows job is still `continue-on-error` (informational) and the macOS job is manual-only (this private repository has no macOS-14 runner; see the workflow comment).

### 10.1 Current verified state (run 48010884417, commit `49942ab`, both jobs green)
| Check | Kind of evidence | Result |
|---|---|---|
| Linux unit tests | fakes + unit tests, ubuntu-latest | 377 run, 0 failures, 0 errors, 4 skipped (the real-Windows tests) |
| Linux package build, extracted-package smoke (`keyring help`, no native-access library), consent script | built artifact launched on the runner | passed; consent script 26 passed, 0 failed |
| Windows unit tests | fakes + unit tests + **real Windows calls** (PowerShell probe helper, DPAPI round trip, NTFS ACL read-back, per-user registry registration) | 377 run, 0 failures, 0 errors, 19 skipped (Linux-only classes) |
| Windows setup-script logic self-test (`scripts/windows/test-common.ps1`) | native shell, decision logic with fakes and temp folders | 49 passed, 0 failed under **PowerShell 7.6** and 49 passed, 0 failed under **native Windows PowerShell 5.1** |
| `make help`, missing `WS`/`MSG` (exit 2 with usage), foreign-OS refusal (exit 2) | native shell, real GNU make 4.4.1 (Chocolatey) | passed with bash as make's shell **and** with cmd.exe (sh/bash hidden from PATH) |
| `make setup-win` through GNU make and `powershell` (5.1) | native shell, installed-style from the **built image** | passed: package built, validated (`keyring.exe help`), one user PATH entry, owner-only profile, settings loaded, starter policy |
| Package exists, `KEYRING_EXE` resolves, zip produced, profile ACL grants nothing to Everyone/Users/Authenticated Users | built image on runner | passed |
| Repeat setup keeps exactly one KeyRing PATH entry; unrelated and look-alike entries preserved | built image, user registry on a disposable runner | passed |
| Setup refuses while an agent runs from the package; old executable and PATH unchanged | built image, real agent | passed |
| A failed build (injected through a missing `MVN`) leaves the previous package usable, PATH unchanged, no leftover folder | built image | passed (the `CreateProcess error=2` annotation on that run is this intended failure) |
| Agent start, status, stop | built image, real agent | passed |
| Optional collectors refused by default **with the stated reason**, no consent file written | built image | passed |
| Experimental switch lifts the refusal; consent text shown; a piped answer is refused with "no terminal to confirm in"; nothing recorded; switch restored afterwards | built image | passed |
| `make browser` registers the per-user native host (Firefox/Chrome/Edge on the runner); uninstall removes it | built image, per-user registry | passed |
| `keyring data status` | built image | passed |

### 10.2 What this does NOT establish
* Not a Windows 11 desktop session: no logged-in interactive user, so real **foreground-application, idle-time and screenshot capture** was not exercised. The Windows collectors remain implemented but unverified and are off by default.
* Not an MSI install, upgrade, uninstall or reinstall; not a signed artifact (R2 not run). The package is the unsigned app image and zip built by `scripts/Package.java`.
* Not the Firefox extension loaded in a browser; not the M1 acceptance suite from an installed package; not Defender/SmartScreen/AppLocker behaviour; not a managed-policy profile.
* Not macOS at all (F1, F3, R1 not run).
* A green job is a runner result. **No OS or collector is marked supported.**

### 10.3 What CI found, in order (all fixed; evidence is the run IDs)
| Run (commit) | Windows result | Linux result | Cause and fix |
|---|---|---|---|
| 47997769416 (`31f3ecf`) | `make setup-win` stopped at the x64 guard ("found x86") | passed | the PowerShell that make started reported `x86` (observed); the make executable's own architecture was not logged, so "32-bit make" is inferred. The guard read the process architecture, not the OS architecture. Fixed: OS architecture first (`scripts/windows/common.ps1`), WOW64 precedence in the fallback, ARM64/ambiguous/unknown refused; Java side checks the OS architecture too (`HostOs`) |
| 48004694077 (`70e0559`, audit fixes B1-B14) | self-test 45/45 on 7.6 and on 5.1; `make setup-win` stopped: JDK not found; forced `SHELL=cmd.exe` died ("empty variable name") | passed | `Refresh-Path` rebuilt PATH from the registry and dropped the Java on the process PATH. Fixed: merge instead of replace (`Merge-PathLists`), `JAVA_HOME` read-only; the cmd.exe variant now hides sh/bash from PATH instead of passing `SHELL=` (root cause of the make start-up error not determined) |
| 48005571134 (`365e2cf`) | `make setup-win` passed; the package check failed: `keyring help` exit 4 | passed | the Windows starter app list contained `notepad++`, rejected by the config loader. Fixed: entry removed, setup re-validates the written settings, `WindowsStarterConfigTest` loads the starter lists with the real loader |
| 48006779693 (`49dcef7`) | all installed-package checks passed except the experimental-switch step | failed: one time-of-day flake | the flake: `ActivityWorkerTest` seeded its fake clock from the real clock aligned to the next minute and crossed a real minute boundary mid-test (06:59:59.7-07:00:00.2); fixed by seeding 10 minutes ahead (reproduced deterministically by seeding behind). The CI step wrongly expected "not enabled"; the CLI correctly refuses piped consent: assertion corrected |
| 48010884417 (`49942ab`) | all 22 steps passed | all steps passed | none; this is the state in 10.1 |

### 10.4 Audit items B1-B14 (commit `70e0559`, then CI fixes above)
B1 (missing screenshot no longer blocks a session; terminal `unrecoverable` state), B3 (activity reads outside the lock; clock-out does not wait), B13, B4, B12, B5/B6, B7, B8/B10, B2/B14, B9 and B11 are implemented. Verified with unit tests with fakes (B1, B3, B4, B12 POSIX, B13, HostOs) on Linux and Windows runner; the PowerShell items (B5/B6, B8, B10, B2, B14) by the native self-test and the installed-package CI steps above; B7 by the make steps above. **Awaiting a real Windows 11 machine:** the Windows ACL branch of B12 on a real profile, and everything in 10.2. O1, O2, O3 and a full Windows uninstaller were not decided or built.

### 10.5 Matrix update (additions to section 4; Linux column unchanged)
| | Windows 11 x64: CI runner evidence | Still needed on a real machine |
|---|---|---|
| OS/arch decision | native 5.1 and 7 self-test; Java `HostOs` unit tests | run on a real x64 and, if available, ARM64 machine |
| Setup (`make setup-win`) from the built image | passed through GNU make + Windows PowerShell 5.1, bash and cmd.exe shells | same on a clean Windows 11 account, standard user |
| Replace safety, PATH idempotence, refusal while running | passed on the runner | same, plus Defender active |
| Agent start/status/stop, profile ACL, DPAPI, registry host | passed on the runner | same, with an interactive desktop |
| Collectors | refused by default (verified); experimental switch lifts refusal (verified); **capture not exercised** | F2: real foreground/idle/screenshot readings, probe cost at a 2 s rate |
| Installer | unsigned app image and zip only | per-user MSI (WiX), signing (R2), upgrade/uninstall/reinstall |
| Firefox extension | host registration only | load the temporary add-on and see a domain reach the agent |

### 10.6 Smallest next native verification
On a disposable Windows 11 x64 machine with a standard account, Defender on: install the tools (`make install-win`), run `make setup-win`, `make login <email>` against a test project, open `keyring-ui`, load the Firefox temporary add-on from `dist\firefox-extension\manifest.json`, then (only with explicit consent typed by the person) `make windows-collectors-on`, restart the agent, and exercise one collector at a time while recording CPU and the first-read latency. Until that has run, Windows is not supported and no collector is verified.
