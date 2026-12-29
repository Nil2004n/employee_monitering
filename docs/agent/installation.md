# KeyRing installation

Linux (X11) is the only supported platform for the agent. Windows and macOS are not supported (section 7 describes an **experimental** Windows setup for testing: it runs green on GitHub Actions Windows runners but has not been run on a real Windows desktop). Nothing here is verified against the hosted project unless it says so; see `docs/history/status.md` and `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`.

Every collector is **off until you consent to it**, one by one, with a text you read. Nothing in this guide turns a collector on for you. Do not enable anything for another person.

## 1. Employee agent (Java)

### One step
```
make setup
```
It installs missing tools (asks for your sudo password), builds the package, adds the `keyring` command, creates the settings file in `~/.keyring-agent/`, registers the browser native host, and creates a starter rating policy. A running agent is stopped for the build and started again; nothing is clocked out.

Needs: JDK 21+ with `jpackage`, Maven, `secret-tool` (libsecret) with an unlocked desktop keyring, `xprop` (application usage) and `xprintidle` (idle time). `make deps-check` reports what is missing without changing anything; `make deps` installs it.

### Update an existing install
```
git pull
make stop               # setup refuses while an agent from this package runs
make setup-win          # rebuilds; your settings, sign-in and records are kept
make start
```

### Sign in and work
```
make login you@example.com        # or: make login EMAIL=you@example.com
make start                        # if the agent is not running
make clock-in WS=<workspace code>
make break / make resume / make clock-out
make status
```
Evidence uploads after clock-out as one batch and is deleted from the computer once the server confirms.

### Consents (each shows its own text; type `yes` to accept)
```
make consents                     # applications, domains, screenshots, one after another
keyring monitor on                # system-log monitoring
keyring activity on               # idle time
keyring apps on                   # which application is in the foreground
keyring domains on                # browser domains (needs the extension, section 2)
keyring screenshots on            # the primary display, detected automatically; the first capture is one interval after clock-in
keyring screenshots display auto|N  # auto (default) = primary display; N = one display you choose (then capture pauses if it disappears)
```
Changing the approved lists or the screenshot interval changes what you consent to, so the agent asks again (`make consents`). Check any of them with `keyring status` or `keyring <name> status`; turn off with `keyring <name> off`.

### Optional: send evidence during the session (all off by default)
```
keyring live on                   # start, break, resume, finish sent while the session runs (no break reasons)
keyring live-evidence on          # the evidence you already enabled, in one-minute batches while the session runs
keyring live-screenshots on       # also screenshots during the session (needs screenshots on and live-evidence on)
```
Each is a separate consent, applies from your **next** clock-in, and `off` stops further sends at once (nothing already received is retracted). Everything is still sent after clock-out too.

### Settings worth knowing (`~/.keyring-agent/keyring.properties`)
`screenshot.interval-sec=1800` (default 1800, one screenshot per 30 minutes of running time; the first comes one interval after clock-in, so a shorter session captures none), `activity.approved-apps` and `activity.approved-domains` (only listed names are recorded by name, everything else is `OTHER`), `collect.interval-sec`. `make setup` adds sensible starters if missing and never overwrites your edits.

### Rating
A rating is computed at clock-out only when: a policy applies (`~/.keyring-agent/policy.json`, a starter is created for you; edit it), apps (and optionally domains) are on, and at least 80% of observed active time is categorised by the policy. Otherwise the page says "insufficient data", which is not a score of zero. Applications are matched by their window class (`xprop WM_CLASS`, lowercase); add the ones you use to both the approved list and the policy.

### Assigned tasks in the window
Signed in, the window's **My tasks** list shows the tasks assigned to you. Click one to read everything about it (instructions, deadline, state, your earlier hand-ins and the reviewer's feedback) and press **Start task**: if you are not clocked in yet, that clocks you in first, in the task's workspace, and starts a timer for the task alongside your normal session. Only one task can be on at a time; **Stop task** (here or in the green banner) ends it, and a break or the clock-out stops it for you. The time is recorded as two session events, so nothing extra is uploaded. The window also shows **Tracked: Today / This week** (work time, breaks excluded; Monday to Sunday; on this computer and in its time zone, counted from the first clock-out after this version was installed; the server's timesheet remains the record). Tasks show their priority, estimate and board status (On hold, In review, Completed and tasks of an archived workspace cannot be started), and a task shared by several people lists them all. In the portal, Tasks has a List and a Board view; Owners and Admins move cards between columns. Needs the tasks and task-time database migrations to be applied on your project (`docs/supabase/contracts/TASKS_CONTRACT.md`); until then the list is empty.

## Troubleshooting
* **"capture paused: selected display N is not present":** an old explicit selection (for example from the window's Display field) no longer exists. Run `keyring screenshots display auto` (the default: one display, the primary, detected at every capture) and accept the screenshot text again (`keyring screenshots on`).
* **No screenshot in a session:** the session ended before the first capture was due, screenshots are off or need renewed consent (`keyring screenshots status`), or images wait to upload after clock-out. The page says which.
* **Rating "insufficient data":** the apps you used are not on both the approved list and the policy (`OTHER` is not categorised).
* **Domains "not recording":** the extension is not loaded (re-check section 2), `keyring domains on` was not accepted, or no session is running.
* **Collectors turned off after a restart:** the approved lists or the screenshot interval changed, so consent is asked again: `make consents`.
* **Keyring locked / sign-in lost:** unlock the desktop keyring, `make keyring-check`, then `make login`.
* **`make` says "no rule to make target":** use `make login you@example.com` exactly (the Makefile treats the second word as the email).
* **Stop everything:** `make stop` (does not clock you out), `keyring <name> off` for any collector.
