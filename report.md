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
