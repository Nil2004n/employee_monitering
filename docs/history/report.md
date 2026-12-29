# KeyRing CI report

Generated 2026-12-12 from the GitHub Actions history of `Nil2004n/employee_monitering`, branch `main`.

## Summary

- 20 runs on `main`, all triggered by a push, from 2026-12-08 05:16 UTC to 2026-12-12 07:30 UTC.
- 17 passed, 2 failed, 1 was cancelled.
- The latest run, `48947282457` on `16b34f6`, passed.
- Every failure was fixed by a later commit. No failure is open.

## What the jobs are

| Job | Runner | Role |
|---|---|---|
| Linux x64 build and test | ubuntu | The supported platform. Builds and runs the unit tests. |
| Windows x64 build, PowerShell flow and checks | `windows-latest` (Server 2025) | Informational. Runs the PowerShell self-test and the setup and monitoring flows. |
| Windows x64 build, PowerShell flow and checks | `windows-2022` (Server 2022) | Informational. The closest hosted stand-in for Windows 10. It is not Windows 10. |
| macOS arm64 build and test | macOS | Manual only. Skipped on push. |

## Latest run (`48947282457`, `16b34f6`)

| Job | Result |
|---|---|
| Linux x64 build and test | success |
| Windows `windows-latest` | success |
| Windows `windows-2022` | success |
| macOS arm64 (manual only) | skipped |

## Run history (newest first)

| Run | Date (UTC) | Commit | Result | Change |
|---|---|---|---|---|
| 48947282457 | 12-12 07:30 | 16b34f6 | success | UI: Clock in starts the agent, Clock out stops it |
| 48939175909 | 12-12 06:00 | 6347cea | success | Docs: all status documents brought up to date |
| 48048070059 | 12-08 11:16 | 507a6e9 | success | Windows setup: replace the package even when its folder is held |
| 48027738274 | 12-08 09:16 | 3d185cd | success | Browser extension 0.2.0: toolbar icon and status popup |
| 48023267228 | 12-08 08:49 | e559705 | success | Windows log monitoring (experimental) through `wevtutil` |
| 48020037534 | 12-08 08:29 | 91025f8 | success | Windows make targets honour the user-level collectors switch |
| 48015739018 | 12-08 08:01 | 4bba9f6 | success | Windows `make ui`; setup says whether the terminal sees the new PATH |
| 48013500446 | 12-08 07:46 | a80e02d | success | CI runs Windows on `windows-latest` and `windows-2022` |
| 48012263790 | 12-08 07:37 | 8a3a6d7 | success | Status docs: verified CI results recorded |
| 48010884417 | 12-08 07:28 | 49942ab | success | Fix a time-of-day flaky test and the experimental-switch assertion |
| 48006779693 | 12-08 06:59 | 49dcef7 | **failure** | Windows starter settings: drop `notepad++` |
| 48005571134 | 12-08 06:50 | 365e2cf | success | Windows setup: merge the process PATH instead of replacing it |
| 48004694077 | 12-08 06:44 | 70e0559 | success | Audit findings B1–B14: evidence upload, activity locking, Windows |
| 47997769416 | 12-08 05:53 | 31f3ecf | success | Static leak in `BrowserInstaller`; complete local data deletion |
| 47996691172 | 12-08 05:45 | 9c57aad | success | CI: set `KEYRING_HOME` in a step |
| 47996446410 | 12-08 05:43 | 86103ad | **failure** | Windows fixes and a real PowerShell/Windows flow in CI |
| 47994696735 | 12-08 05:29 | 7e799db | success | CI: read the exit code before trimming output |
| 47993990215 | 12-08 05:24 | be1cacd | success | CI fixes from the first Windows run |
| 47993002710 | 12-08 05:16 | 6159ea2 | cancelled | Cross-platform agent: shared boundaries, Windows tasks |

## Failures and cancellations

1. **`6159ea2`, cancelled.** This was the first run with a Windows job. Linux passed. The Windows unit tests failed, with errors in `BrowserInstallerTest`. The macOS job was cancelled. Fixed by `be1cacd` ("CI fixes from the first Windows run") and `7e799db`.
2. **`86103ad`, failed.** This run added the real PowerShell/Windows flow. The failure log was empty, so I can't state the cause from the log. The next commit, `9c57aad`, changed the workflow to set `KEYRING_HOME` in a step because the runner context is not allowed in that place. That is the likely cause, but I haven't confirmed it.
3. **`49dcef7`, failed on both Linux and Windows.**
   - Windows: the step "The experimental switch lifts the refusal, still needs consent, and is restored afterwards" failed. The assertion expected "not enabled", but the real output was "no terminal to confirm in".
   - Linux: `ActivityWorkerTest` is time-of-day dependent. It failed when a run crossed 07:00:00. The test seeded its fake clock too close to that boundary.
   - Both were fixed by `49942ab`. The test's fake clock is now seeded 10 minutes ahead. I reproduced the flake deterministically before the fix.

## What a green run does and does not prove

Green proves:
- The code builds and the Java unit tests pass on Linux x64. The local count is 402 tests, 0 failures, 5 skipped.
- The PowerShell self-test, setup, package replacement (including a held old-package folder), and the consent and collector-switch logic work on the two Windows Server runners.
- `wevtutil` reading of the Application log works on a runner. The test writes a real event with `eventcreate`.

Green does not prove:
- Anything on a Windows 10 or Windows 11 desktop. The runners are Server images with no interactive desktop.
- Any click-through of the JavaFX window on Windows. Clock in and Clock out were verified under Xvfb on Linux only.
- That the Windows Event Log ids and data layout match a real user machine.
- macOS behaviour. The macOS job is manual and was not run for these commits.
- Anything against a hosted Supabase project or a signed-in upload. Those use fakes in tests.

## Open items outside CI

- Chrome/Edge "can't read manifest.json" is still open. I need the exact error text and the folder path that was selected. It should be `extension\chromium`.
- The held-folder fix and the collector-switch fix passed on both Windows runners. Neither is confirmed on the reporting user's own machine.
- Windows remains experimental. Linux/X11 is the only supported platform.

---

# Detailed evidence

This section was added after the first version. It comes from the saved logs in `docs/history/ci-logs/`.

## Saved logs

GitHub Actions logs, with colour codes removed and split by job. Each line is `[step name] timestamp message`. Secrets are masked by GitHub (`token: ***`). I searched the files for secrets and found none.

| File | Run | Job |
|---|---|---|
| `docs/history/ci-logs/48947282457-linux-x64.log` | latest, passed | Linux x64 |
| `docs/history/ci-logs/48947282457-windows-latest.log` | latest, passed | Windows Server 2025 |
| `docs/history/ci-logs/48947282457-windows-2022.log` | latest, passed | Windows Server 2022 |
| `docs/history/ci-logs/48006779693-linux-x64.log` | `49dcef7`, failed | Linux x64 |
| `docs/history/ci-logs/48006779693-windows-latest.log` | `49dcef7`, failed | Windows (first Windows runner) |

GitHub no longer serves the logs of runs `47993002710` and `47996446410` ("log not found"). Their causes below come from commit titles and what I saw when they happened, not from saved logs. The `windows-2022` log has no step names (GitHub labels every line "UNKNOWN STEP"), so its steps can't be told apart there. It is the same workflow as `windows-latest`.

## Latest run (`48947282457`), runner details

| | Linux | Windows `windows-latest` | Windows `windows-2022` |
|---|---|---|---|
| OS | ubuntu runner | Windows Server 2025 Datacenter, 10.0.26100 | Windows Server 2022 Datacenter, 10.0.20348 |
| Architecture | x64 | 64-bit | 64-bit |
| Java | Temurin 21.0.13 | Temurin 21.0.13 | Temurin 21.0.13 |
| Windows PowerShell / PowerShell 7 | n/a | 5.1.26100.33822 / 7.6.10 | 5.1.20348.5773 / 7.6.10 |
| Runner version | 2.338.2 | 2.338.2 | 2.338.2 |
| Job time | 07:30:26 to 07:33:18 (2 min 52 s) | 07:30:27 to 07:34:29 (4 min 2 s) | 07:30:26 to 07:33:29 (3 min 3 s) |

## Unit tests

| Job | Tests run | Failures | Errors | Skipped |
|---|---|---|---|---|
| Linux | 402 | 0 | 0 | 5 |
| Windows 2025 | 402 | 0 | 0 | 19 |
| Windows 2022 | 402 | 0 | 0 | 19 |

The Windows jobs skip 19 tests because those tests only apply on Linux. The Windows jobs also run the Windows-only tests: the PowerShell probe, DPAPI, NTFS ACLs, the per-user registry, and the Event Log probe (`wevtutil` plus `eventcreate`).

## Linux job, step by step

| Step | Time |
|---|---|
| Set up job, checkout, setup-java | about 3 s |
| Scripts parse | under 1 s |
| Unit tests | 80.7 s |
| Build the Linux package | 20.0 s |
| Smoke the extracted package as a standard user | 1.4 s |
| Consent prompts through a real terminal | 63.2 s |

The smoke step extracts the tarball, runs `keyring help`, and checks that the jar contains no native-access library (`com/sun/jna`).

## Windows job (`windows-latest`), step by step

| Step | Time | What it checks |
|---|---|---|
| Throwaway profile folder | 0.1 s | Saves the user settings the job may change, so cleanup can restore them |
| Record exactly which Windows this runner is | 2.3 s | OS caption, build, architecture, PowerShell versions |
| PowerShell scripts parse | 0.4 s | Syntax only |
| Setup-script self-test, PowerShell 7 | 2.5 s | Architecture, Java detection, PATH entries, safe replacement |
| Same self-test, Windows PowerShell 5.1 | 2.0 s | The shell GNU make starts |
| Unit tests | 55.6 s | 402 tests, including the real-Windows ones |
| Install GNU make | 6.4 s | The entry point a Windows user runs |
| make help, argument validation, OS dispatch | 9.1 s | Default shell, then `cmd.exe` |
| make setup-win | 38.0 s | Build, validate, user PATH, owner-only profile, settings, starter policy |
| Package exists and `KEYRING_EXE` resolves to it | 0.7 s | |
| Repeat setup keeps one PATH entry | 49.0 s | Unrelated and look-alike PATH entries are preserved |
| Setup replaces the package while a terminal sits inside its folder | 27.8 s | A real `cmd.exe` holds the old folder. The log says `fallback used (folder was held): True` |
| Setup refuses while an agent runs from the package | 8.7 s | The old executable is untouched |
| A failed build leaves the previous package usable | 2.4 s | Uses a deliberately missing `mvn.cmd`. The Java stack trace in the log is expected |
| The agent starts, answers status and stops | 7.4 s | |
| Collectors stay refused by default | 1.0 s | The stated reason is shown and no consent is recorded |
| The experimental switch lifts the refusal | 4.2 s | It still needs a terminal consent, and the switch is restored afterwards |
| make browser registers the per-user native host | 2.0 s | Uninstall removes it |
| Local data status | 0.6 s | |
| Cleanup | under 1 s | Restores only the state the job changed |

The log has 122 `PASS` lines from the PowerShell self-tests and no `FAIL` line.

## The held-folder fix, on both runners

The log line `fallback used (folder was held): True` appears in both Windows logs. This means the new fallback ran on a real held folder and setup still succeeded. It does not prove the same on the user's own machine, which hit "Access to the path is denied" before this fix.

## Failed run `48006779693` (`49dcef7`), in the logs

Two jobs failed.

**Linux: `ActivityWorkerTest.anUnsupportedAppSourceIsReportedAndNeverGuessed`**
- Log: `expected: <unsupported> but was: <none>`, at line 358 of the test.
- Time of the failure: 07:00:00.17 UTC, 0.2 s after the clock reached 07:00:00.
- Totals: 377 tests, 1 failure, 4 skipped.
- Cause: the test depended on the time of day. Fixed in `49942ab`.

**Windows: the experimental-switch step**
- Log: `ASSERTION FAILED: declining the consent did not say so`.
- Cause: the step expected the text "not enabled", but the program printed "no terminal to confirm in". The program was right and the assertion was wrong. Fixed in `49942ab`.
- Other stack traces in the same log are expected output from negative tests, for example the missing `mvn.cmd` and the refusal while an agent is running. They are not failures.

## Earlier failed or cancelled runs (logs unavailable)

- **`6159ea2`, cancelled:** the first run with a Windows job. The Windows unit tests failed, with errors in `BrowserInstallerTest` (a static leak in `BrowserInstaller`, fixed in `31f3ecf`). The macOS job was cancelled. Linux passed.
- **`86103ad`, failed:** the first real PowerShell flow. The cause is not confirmed. The next commit, `9c57aad`, moved the `KEYRING_HOME` setting into a step because the runner context is not allowed in that place of the workflow.

## Timeline of what CI found

1. First Windows run: `BrowserInstallerTest` errors, so Windows was not clean.
2. The PowerShell flow had exit-code and trimming mistakes, fixed in `7e799db`.
3. The workflow had a context error, fixed in `9c57aad`.
4. Setup replaced the PATH instead of merging it, fixed in `365e2cf`.
5. The starter settings listed `notepad++`, which the config loader rejects, fixed in `49dcef7`. CI then exposed a wrong assertion and a time-of-day flake, fixed in `49942ab`.
6. The Windows job was moved to two runners, and the later changes (held folder, log monitoring, popup, UI lifecycle) all passed.
