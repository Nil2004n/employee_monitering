# Cross-platform implementation status (first slice)

Companion to `cross_platform_agent_plan.md`. **No Windows or macOS is supported. Nothing here is installed-platform verification on Windows or macOS.** The Linux/X11 pilot scope, `installation.md` and the README are unchanged. Nothing was committed, pushed, deployed or sent to a hosted project; no migration was touched.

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
