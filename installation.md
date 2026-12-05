# KeyRing installation

Linux (X11) is the only supported platform for the agent. Windows and macOS are not supported. Nothing here is verified against the hosted project unless it says so; see `status.md` and `supabase/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`.

Every collector is **off until you consent to it**, one by one, with a text you read. Nothing in this guide turns a collector on for you. Do not enable anything for another person.

## 1. Employee agent (Java)

### One step
```
make setup
```
It installs missing tools (asks for your sudo password), builds the package, adds the `keyring` command, creates the settings file in `~/.keyring-agent/`, registers the browser native host, and creates a starter rating policy. A running agent is stopped for the build and started again; nothing is clocked out.

Needs: JDK 21+ with `jpackage`, Maven, `secret-tool` (libsecret) with an unlocked desktop keyring, `xprop` (application usage) and `xprintidle` (idle time). `make deps-check` reports what is missing without changing anything; `make deps` installs it.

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
`screenshot.interval-sec=60` (default 300; the first screenshot comes one interval after clock-in, so a shorter session captures none), `activity.approved-apps` and `activity.approved-domains` (only listed names are recorded by name, everything else is `OTHER`), `collect.interval-sec`. `make setup` adds sensible starters if missing and never overwrites your edits.

### Rating
A rating is computed at clock-out only when: a policy applies (`~/.keyring-agent/policy.json`, a starter is created for you; edit it), apps (and optionally domains) are on, and at least 80% of observed active time is categorised by the policy. Otherwise the page says "insufficient data", which is not a score of zero. Applications are matched by their window class (`xprop WM_CLASS`, lowercase); add the ones you use to both the approved list and the policy.

## 2. Browser extension (domains)

The extension reports only the registrable domain of the active tab, never an address, title or content, never in private windows, and only while a session runs.

```
make browser
```
registers the native-messaging host for each installed browser (Chromium, Google Chrome, Firefox) in your own profile, no administrator rights. Browsers only load an extension you add yourself, once:

| Browser | Steps |
|---|---|
| Chromium / Google Chrome | `chrome://extensions` -> Developer mode -> **Load unpacked** -> `extension/chromium`. The id shown must be `ogjghiepggcibppmpjfoimgkfcflbepp`. |
| Firefox | `about:debugging#/runtime/this-firefox` -> **Load Temporary Add-on** -> `dist/firefox-extension/manifest.json`. Temporary: repeat after each Firefox restart. A permanent install needs a signed build; Firefox ESR / Developer Edition can keep an unsigned one only if you yourself set `xpinstall.signatures.required=false` (not recommended and never required by KeyRing). Snap/Flatpak Firefox is not handled. |

Then `keyring apps on && keyring domains on` and check `keyring domains status`. Remove with `keyring browser uninstall --browser chromium|google-chrome|firefox` and remove the extension in the browser.

Verification status: Chromium and Firefox ESR were exercised in throwaway profiles against a recording stub host (`node extension/test/journey.mjs`). Google Chrome is installed-path only (not verified on a real Chrome). The agent end of the chain is covered by the Java tests.

## 3. Web portal

Static ES modules, no build step, Node 22+. `web/supabase.public.js` holds the project URL and the **publishable** key only (never a secret or service-role key).
```
npm run dev            # frontend at http://127.0.0.1:8787/ talking to the hosted project
```
Restart it after pulling changes. All times are shown in **IST (UTC+05:30)** and labelled; stored times are UTC; the workspace timezone only decides which day or week a timesheet total belongs to.

Owners and Admins with monitoring access get Sessions & timesheets, a Live tab, minute batches, and the private screenshot viewer. Access is enforced by the database, not the page.

## 4. Database (Supabase) - for the project owner

Migrations are in `supabase/migrations/` and are applied only by a person, never by the agent or the web app. Applied to the hosted project so far include `20261214000000_live_evidence.sql` and `20261213000000_live_board.sql` (2026-12-05, owner-approved). A newer agent against an older schema reports "does not support minute batches" and keeps using the after-clock-out path. Rollout order, checksums and the synthetic pilot: `supabase/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`. Data contract: `supabase/LIVE_EVIDENCE_CONTRACT.md`.

## 5. Tests
```
make test                          # Java
sh supabase/tests/run_local.sh     # SQL on a throwaway PostgreSQL (also run_pg17.sh)
web/dev/run_checks.sh              # HTTP, Chromium, hosted-mode mocks (no hosted contact)
node extension/test/journey.mjs    # real Chromium/Firefox extension journeys (needs: mvn -q compile)
sh scripts/test-live-consent.sh    # consent prompts through a real terminal
```
Tests use synthetic accounts and data on a separate port (8795), never your profile or the hosted project.

## 6. Troubleshooting
* **"capture paused: selected display N is not present":** an old explicit selection (for example from the window's Display field) no longer exists. Run `keyring screenshots display auto` (the default: one display, the primary, detected at every capture) and accept the screenshot text again (`keyring screenshots on`).
* **No screenshot in a session:** the session ended before the first capture was due, screenshots are off or need renewed consent (`keyring screenshots status`), or images wait to upload after clock-out. The page says which.
* **Rating "insufficient data":** the apps you used are not on both the approved list and the policy (`OTHER` is not categorised).
* **Domains "not recording":** the extension is not loaded (re-check section 2), `keyring domains on` was not accepted, or no session is running.
* **Collectors turned off after a restart:** the approved lists or the screenshot interval changed, so consent is asked again: `make consents`.
* **Keyring locked / sign-in lost:** unlock the desktop keyring, `make keyring-check`, then `make login`.
* **`make` says "no rule to make target":** use `make login you@example.com` exactly (the Makefile treats the second word as the email).
* **Stop everything:** `make stop` (does not clock you out), `keyring <name> off` for any collector.
