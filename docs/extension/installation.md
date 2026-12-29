# Browser extension: installation


The extension reports only the registrable domain of the active tab, never an address, title or content, never in private windows, and only while a session runs.

```
make browser
```
registers the native-messaging host for each installed browser (Chromium, Google Chrome, Firefox) in your own profile, no administrator rights. Browsers only load an extension you add yourself, once:

| Browser | Steps |
|---|---|
| Chromium / Google Chrome | `chrome://extensions` -> Developer mode -> **Load unpacked** -> `extension/chromium`. The id shown must be `ogjghiepggcibppmpjfoimgkfcflbepp`. |
| Firefox | `about:debugging#/runtime/this-firefox` -> **Load Temporary Add-on** -> `dist/firefox-extension/manifest.json`. Temporary: repeat after each Firefox restart. A permanent install needs a signed build; Firefox ESR / Developer Edition can keep an unsigned one only if you yourself set `xpinstall.signatures.required=false` (not recommended and never required by KeyRing). Snap/Flatpak Firefox is not handled. |

Then `keyring apps on && keyring domains on` and check `keyring domains status`. Click the **KeyRing key icon** in the browser toolbar (pin it from the puzzle-piece menu) to see whether the extension reaches the agent, whether domain reporting is on, and what the current tab would report. Remove with `keyring browser uninstall --browser chromium|google-chrome|firefox` and remove the extension in the browser.

Verification status: Chromium and Firefox ESR were exercised in throwaway profiles against a recording stub host (`node extension/test/journey.mjs`). Google Chrome is installed-path only (not verified on a real Chrome). The agent end of the chain is covered by the Java tests.
