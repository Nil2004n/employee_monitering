# KeyRing browser domain reporter (Chromium)

Optional. Lets the KeyRing agent refine **browser application time** with the **registrable domain** of the active
tab (for example `example.com`). Off until you enable it; it does nothing outside a running work session.

## The toolbar button (new in 0.2.0)
The extension adds a **KeyRing key icon** to the browser toolbar (Chrome and Edge: open the puzzle-piece menu and pin it). Click it to see, in plain words:
whether the extension reaches the KeyRing agent (and, if not, whether the host is not registered or the agent is not running, with the command to fix it), whether domain reporting is **on or off**
(with the exact commands to turn it on), and what **this tab** would report: only its registrable domain, or why nothing is reported (private window, browser page, file, IP address).
The popup is text only, makes no network request, stores nothing, and adds **no new permission**. It never shows an address, title or page content.
Regenerate the icons with `python3 extension/chromium/build-icons.py` (needs Pillow).

## What it sends, and what it never does
- Inside the browser, the active tab's address is reduced to its registrable domain with the bundled Public Suffix
  List (`psl-data.js`, ICANN section; version in the file header). Only `{focused, domain, reason}` leaves the extension.
- It never sends or stores a full URL, title, path, query string, page content or history, and it is **not allowed in
  private (incognito) windows** (`"incognito": "not_allowed"`). Non-web pages (`chrome://`, `file://`, extensions),
  IP addresses and single-label hosts produce no domain.
- It talks only to the local agent, through Chromium native messaging to the host `com.keyring.domain`, which
  forwards over the agent's private socket. No port is opened and no network request is made.
- The `tabs` permission is needed to read the active tab's address; Chromium describes it as "Read your browsing
  history". The extension reduces it as above and keeps nothing.

## Firefox (new, NOT yet verified in a real Firefox)
`make browser` builds `dist/firefox-extension` from these files plus `extension/firefox/manifest.json` (gecko id `keyring-domain@keyring.local`, event-page background) and registers the host
in `~/.mozilla/native-messaging-hosts` (`allowed_extensions` names only that id). Firefox only accepts an unsigned add-on temporarily: about:debugging -> This Firefox -> Load Temporary Add-on ->
`dist/firefox-extension/manifest.json` (repeat after each restart), or use Firefox ESR / Developer Edition with `xpinstall.signatures.required=false`. Snap/Flatpak Firefox uses other paths and is not handled.
Google Chrome uses the same extension as Chromium (`keyring browser install --browser google-chrome`); Chrome 137+ ignores the `--load-extension` flag, so Load unpacked is the way.

## Install (Linux, Chromium or Google Chrome)
1. `chrome://extensions` → Developer mode → **Load unpacked** → select this folder. Copy the extension id shown
   (the development build in this repository has the stable id in `DEV_EXTENSION_ID.txt`; a store build has its own).
2. `keyring browser install --extension-id <ID> [--browser chromium|google-chrome]` registers the native-messaging
   host for **exactly that id** (a manifest in your own profile; no administrator rights).
3. `keyring apps on` and `keyring domains on` (each shows its own disclosure; domains need application monitoring).

## Disable and uninstall
- Stop recording: `keyring domains off` (immediate; the agent discards anything the extension said).
- Remove the registration: `keyring browser uninstall [--browser ...]`, then remove the extension in `chrome://extensions`.

## Limits
- Verified with real Chromium 149 and Firefox ESR on Linux/X11 against synthetic browsing (`node extension/test/journey.mjs`), including the popup. Windows: the per-user registry
  registration (Chrome, Edge, Firefox) and the `.cmd` host launcher are tested on a CI Windows runner, but the extension has **not** been loaded in a real Chrome, Edge or Firefox on Windows.
  Google Chrome, Edge, Brave and macOS are not verified in a real browser.
- The extension id of an unpacked build depends on its key; always register the id you actually loaded.
- Domains are named only if listed in `activity.approved-domains` (default); otherwise recorded as `OTHER`.

## Tests
`node --test extension/chromium/test/domain.test.mjs` (domain reduction). `node extension/chromium/build-psl.mjs <list.dat>`
regenerates `psl-data.js` from a downloaded Public Suffix List.
