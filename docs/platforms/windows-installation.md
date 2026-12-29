# Windows installation (experimental, not supported)

**Status:** this flow ran green on a GitHub Actions Windows runner (setup, replace safety, agent start and stop, browser-host registration), but it has **not** been run on a real Windows 11 desktop. The optional collectors (applications, idle time, screenshots, browser domains) have never captured real data on Windows. Use it for testing only. Not supported: Windows 10, Windows ARM, 32-bit Windows, macOS. Details and evidence: `docs/platforms/cross_platform_implementation_status.md` section 10.

Use **PowerShell** for every command below (not Git Bash), with a normal (non-admin) account on Windows 11 x64.

### Install Git and GNU make (once)
`make` must exist before `make install-win` can run. Open a new PowerShell afterwards so PATH updates, then check `git --version` and `make --version`.
```
winget --version                        # prints a version if winget exists
winget install --id Git.Git -e
winget install --id ezwinports.make -e
```
No `winget` (some Windows 10 builds): install **App Installer** from the Microsoft Store and run the two commands, or, from an **administrator** PowerShell with Chocolatey, `choco install git make -y`.
Windows 10 x64 is untested (the CI stand-in is Windows Server 2022, build 20348, which is **not** Windows 10); Windows ARM and 32-bit Windows are refused.

### Without make: `setup.exe` (double-click)
Double-click `setup.exe` in the KeyRing folder (next to `pom.xml`). A window opens and does everything the Makefile's Windows targets do, in this order:
**install tools** (`install-win`), **build and set up** (`setup-win`), **allow the experimental features to be offered** (`windows-collectors-on`, only if you keep the box ticked), **register browsers** (`browser`), **start the agent** (`start`), **the optional features**, **sign in**, **open the window** (`ui`).

* **Consents:** for each of application names, browser domains and screenshots, the window shows that feature's own disclosure text with **Allow** and **Cancel** buttons. Allow records the consent; Cancel records nothing. Cancel is the default: Enter, Escape or closing the dialog never means Allow. Each feature is asked separately.
* **Sign in:** type your email and password in the window. The password goes only to `keyring login --password-stdin` (hidden, never an argument, never saved or logged). Leave both empty to sign in later.
* **Failures:** each step shows its status in the list and the output in the log. A failed tool install or build stops the run; press **Run again** after fixing it. Other failed steps are reported and the rest continue.
* **Not signed:** `setup.exe` is not code-signed, so Windows SmartScreen may warn. It needs no administrator rights; installing the JDK through winget may show one Windows prompt.

`setup.exe` is a small Go program built from `installer\` with `installer\build.sh`; the window is a PowerShell/WinForms script it embeds (`installer\gui\setup-gui.ps1`). It calls the same `scripts\windows\keyring.ps1` as `make`, so the two cannot drift apart.

Terminal mode (any option switches to it; no make needed either):
```
.\setup.exe --dry-run                         # print what it would do and change nothing
.\setup.exe --skip-install --no-browser       # options remove steps
.\setup.exe --consents --login you@example.com --ui    # decide up front instead of being asked in the terminal
.\setup.exe --no-consents --no-login --no-ui  # only install, setup, browser, start
.\setup.exe --only status                     # one step: install, setup, collectors, browser, start, consents, login, ui, status, stop
```
In terminal mode a consent is answered by you at the keyring prompt; without a terminal nothing is asked and only install, setup, browser and start run.

**Evidence:** the wizard's sequence, Cancel-by-default and password handling are checked by a self-test against a stub folder (it runs on Linux with `pwsh` and on both Windows Server runners), and the Go unit tests run on Linux. The window itself has **not** been seen or clicked on a real Windows 10 or 11 desktop, so layout and behaviour of the buttons are unverified.

### Get the code, install the tools, build
```
cd $HOME
git clone https://github.com/Nil2004n/employee_monitering.git keyring
cd keyring
make install-win       # JDK 21 (Temurin), Maven and Firefox if missing; may show one administrator prompt for the JDK; changes nothing in your user environment
make setup-win         # builds dist\keyring-agent-<version>-windows-x86_64\, adds keyring and keyring-ui to your USER PATH (one entry, no duplicates), creates %USERPROFILE%\.keyring-agent locked to your account
```
Keep the clone under your user profile, not `Program Files`. `make setup-win` replaces an existing package safely: it keeps the old one until the new one is validated, refuses while an agent from it runs, and copes with a terminal or Explorer window sitting inside the old folder. Open a **new terminal** after `make setup-win`; closing only a tab is not always enough, because a new tab in an already-running Windows Terminal or VS Code inherits the old environment, so close every terminal window (or sign out and in) if `keyring` or `keyring-ui` says "not recognized". `make ui` starts the window by its full path and works either way; setup prints that path and tells you whether the current terminal already sees the commands. If an agent from this package is running, setup refuses and says so: run `make stop`, close `keyring-ui`, and run it again; a failed build leaves the previous package usable.

### Sign in and work
```
make login you@example.com        # prompts for your password
make start                        # starts the background agent (keyring-ui also starts it when it opens)
make status
make ui                           # opens the window (also: keyring-ui, once your terminal sees the new PATH)
                                  # in the window: Clock in starts the agent if it is not running; Clock out uploads (up to 60 s), then stops it
make clock-in WS=<workspace code> # also: make break MSG="reason", make resume, make clock-out
```

### Browser extension (domains)
The extension reports only the registrable domain of the active tab, never an address, title or content, never in private windows, and only while a session runs. Register the native host first (per user, no administrator rights, whichever of Chrome, Edge and Firefox are installed):
```
make browser
```
Then add the extension once in each browser (a browser rule, not ours):

| Browser | Steps |
|---|---|
| Chrome / Edge | `chrome://extensions` (Edge: `edge://extensions`) -> turn on **Developer mode** -> **Load unpacked** -> select the `extension\chromium` folder of your clone. The id shown must equal the one in `extension\chromium\DEV_EXTENSION_ID.txt`. The browser may show a developer-mode notice at start-up. |
| Firefox | `about:debugging#/runtime/this-firefox` -> **Load Temporary Add-on** -> select `dist\firefox-extension\manifest.json` (built by `make browser`). Temporary: repeat after every Firefox restart. A permanent install needs a signed build, which does not exist yet. |

### What the window's Clock in and Clock out do
Opening `keyring-ui` starts the background agent if it is not running (so sign-in and consents work). **Clock in** starts the agent first if it was stopped, then clocks in. **Clock out** clocks out, waits up to 60 seconds for that session's evidence to upload (only when you are signed in and the upload is going), and then **stops the agent**. Anything that has not uploaded (offline, signed out, a failure) stays on this computer and uploads the next time the agent runs; stopping never deletes it. The window says what happened, for example "Everything has been uploaded", "N session(s) are kept on this computer (not signed in)", or that the agent did not stop. Clock in again starts the agent again. The command-line `keyring clock-out` does **not** stop the agent.

### Collectors (optional; each is your own consent)
Nothing is collected until you agree to each item, one by one, at a real terminal (a piped answer is refused). While the Windows collectors are unverified they are also behind an extra switch:
```
make windows-collectors-on        # allows the unverified Windows collectors for your user (make targets see it at once)
make stop; make start             # restart so the agent sees it
make consents                     # shows each text; type yes only to what you accept
keyring activity on               # idle time
```
A `keyring ...` command typed directly in a terminal that was already open when you ran `make windows-collectors-on` still says "not available on Windows in this release": open a new terminal, or use the `make` targets. Click the **KeyRing key icon** in the browser toolbar (pin it from the puzzle-piece menu) to see the extension's status. Browser domains need `keyring apps on` and `keyring domains on` (each shows its own text) and are recorded only while the browser is the foreground application; check with `keyring domains status`. Turn off with `keyring <name> off` and `make windows-collectors-off`. **Log monitoring (experimental on Windows):** `keyring monitor on` reads the Windows **Application** event log (set `logs.sources=user,system` in `%USERPROFILE%\\.keyring-agent\\keyring.properties` to add the **System** log) through the built-in `wevtutil.exe`, with no administrator rights and never the Security log. It shows its own consent text first and, like the other collectors, needs the switch above and a real terminal. Per event only the time, id, provider, severity and (for crashes) the application file name are read, the message text is never kept, and an application is named only if it is in `logs.approved-apps` (a starter list is written by `make setup-win`). Connectivity events are not offered on Windows. Check with `keyring monitor status`.

### Windows troubleshooting
* **`make: command not found`:** reopen PowerShell, or run `winget install --id ezwinports.make -e` again.
* **`JDK 21 with jpackage not found`:** run `make install-win`, then open a new terminal.
* **Defender or SmartScreen blocks `keyring.exe`:** the build is unsigned; allow it for your own test.
* **`make setup-win` says "cannot move ... (files in use?)" or "Access to the path ... is denied":** something holds the old package folder. Setup first tries to move the folder, then just its contents (so a terminal or Explorer window sitting inside `dist\\...` no longer blocks it). If it still fails, close terminals whose current folder is inside `dist\\`, close Explorer windows showing it, run `make stop`, close `keyring-ui`, and run it again. Your old package is left intact.
* **Domains "not recording":** the extension is not loaded, `keyring apps on` or `keyring domains on` was not accepted, or no session is running. Firefox forgets a temporary add-on when it closes.
* **Report a problem with:** the exact command, `keyring status`, and `%USERPROFILE%\.keyring-agent\agent.log` with secrets removed.

### Remove it
```
keyring agent stop
keyring agent uninstall                     # only if you enabled start at login
keyring browser uninstall --browser firefox # also: google-chrome, edge
keyring data status                         # what is stored locally
keyring data delete                         # asks for a typed confirmation; does NOT delete server data
```
Then remove the extension in each browser, delete the clone, and delete the `...\keyring-agent-...\keyring` entry from your user PATH if you want. There is no one-click Windows uninstaller yet.
