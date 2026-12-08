// The Firefox manifest must request nothing the Chromium one does not, keep private windows out, and match the id the agent registers.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
const rd = (p) => JSON.parse(readFileSync(new URL(p, import.meta.url), "utf8"));
const cr = rd("../manifest.json"), ff = rd("../../firefox/manifest.json");
test("same permissions, no private windows, MV3", () => {
  assert.deepEqual(ff.permissions, cr.permissions);
  assert.equal(ff.incognito, "not_allowed"); assert.equal(cr.incognito, "not_allowed");
  assert.equal(ff.manifest_version, 3); assert.equal(ff.version, cr.version);
  assert.ok(!ff.host_permissions && !ff.content_scripts && !cr.host_permissions && !cr.content_scripts, "no page access");
});
test("firefox background is an event page that loads the same script", () => {
  assert.deepEqual(ff.background.scripts, ["background.js"]); assert.equal(cr.background.service_worker, "background.js");
});
test("the gecko id is the one the agent registers by default", () => {
  assert.equal(ff.browser_specific_settings.gecko.id, "keyring-domain@keyring.local");
  const java = readFileSync(new URL("../../../src/main/java/com/keyring/activity/BrowserInstaller.java", import.meta.url), "utf8");
  assert.ok(java.includes('FIREFOX_ID = "keyring-domain@keyring.local"'));
});

test("the toolbar popup and icons exist, and adding them requested no new permission", () => {
  for (const m of [cr, ff]) {
    assert.equal(m.action.default_popup, "popup.html");
    assert.ok(m.icons["16"] && m.icons["32"] && m.icons["48"] && m.icons["128"], "all four icon sizes");
    assert.deepEqual(m.permissions, ["tabs", "nativeMessaging"], "no permission was added for the popup");
  }
  assert.deepEqual(ff.action, cr.action, "the same toolbar button in both browsers");
  for (const f of ["icons/icon16.png", "icons/icon32.png", "icons/icon48.png", "icons/icon128.png", "popup.html"]) {
    assert.ok(existsSync(new URL("../" + f, import.meta.url)), f);
  }
});

