import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { describe, describeAgent, describeReporting, describeTab } from "../status.js";

const ok = { ok: true, accepted: true, error: null, message: "accepted" };

test("a healthy agent connection is green and says reporting is on", () => {
  assert.equal(describeAgent({ error: null }, ok).level, "ok");
  const r = describeReporting({ error: null }, ok);
  assert.equal(r.level, "ok");
  assert.match(r.detail, /clocked in/);
});

test("domain monitoring off is explained with the exact commands, never shown as zero or as broken", () => {
  const off = { ok: true, accepted: false, error: null, message: "ignored: browser domain monitoring is off" };
  const r = describeReporting({ error: null }, off);
  assert.equal(r.level, "off");
  assert.match(r.title, /OFF/);
  assert.match(r.detail, /keyring apps on/);
  assert.match(r.detail, /keyring domains on/);
  assert.equal(describeAgent({ error: null }, off).level, "ok", "the connection itself is fine");
});

test("a refusal reason from the agent is passed through, without the prefix", () => {
  const r = describeReporting({ error: null }, { ok: true, accepted: false, error: null, message: "refused: not a bare domain" });
  assert.match(r.detail, /not a bare domain/);
  assert.doesNotMatch(r.detail, /refused:/);
});

test("the agent not running is a clear problem with the command to start it", () => {
  const a = describeAgent({ error: null }, { ok: false, accepted: null, error: "agent-not-running", message: null });
  assert.equal(a.level, "bad");
  assert.match(a.detail, /make start/);
});

test("a missing host says to run make browser; another failure shows its text", () => {
  assert.match(describeAgent({ error: "Specified native messaging host not found." }, null).detail, /make browser/);
  assert.match(describeAgent({ error: "the host closed the connection" }, null).detail, /closed the connection/);
});

test("before any answer it says it is connecting, and reporting is unknown, not off", () => {
  assert.equal(describeAgent(null, null).level, "wait");
  assert.equal(describeReporting(null, null).level, "wait");
  assert.match(describeReporting(null, null).title, /unknown/);
});

test("the tab row shows only the registrable domain, never the address", () => {
  const r = describeTab({ url: "https://user:pw@www.bank.example.com:8443/accounts/123/statement.pdf?token=abc#frag", incognito: false });
  assert.equal(r.title, "This tab: example.com");
  assert.doesNotMatch(JSON.stringify(r), /user|pw|bank|8443|accounts|123|statement|token|abc|frag/);
});

test("private windows, browser pages, files and IP addresses report nothing, with a reason", () => {
  assert.match(describeTab({ url: "https://example.com", incognito: true }).title, /Private/);
  for (const url of ["chrome://settings", "chrome-extension://x/popup.html", "file:///home/u/x.pdf", "about:blank"]) {
    const r = describeTab({ url, incognito: false });
    assert.equal(r.level, "off", url);
    assert.match(r.detail, /nothing is reported/, url);
  }
  assert.match(describeTab({ url: "http://127.0.0.1:8080/x", incognito: false }).detail, /IP address/);
  assert.match(describeTab(null).detail, /No active tab/);
});

test("describe returns the three rows in order", () => {
  assert.deepEqual(describe({ host: { error: null }, ack: ok, tab: null }).map((r) => r.level), ["ok", "ok", "off"]);
});

test("the popup page is text-only: no inline script, no remote resource, no innerHTML, and every file it names exists", () => {
  const dir = new URL("../", import.meta.url);
  const html = readFileSync(new URL("popup.html", dir), "utf8");
  const js = readFileSync(new URL("popup.js", dir), "utf8") + readFileSync(new URL("status.js", dir), "utf8");
  assert.doesNotMatch(html, /<script(?![^>]*\bsrc=)/i, "no inline script");
  assert.doesNotMatch(html, /https?:\/\//i, "no remote resource");
  assert.doesNotMatch(js, /innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(|new Function|fetch\(|XMLHttpRequest|WebSocket/);
  for (const f of ["popup.css", "popup.js", "status.js", "icons/icon48.png"]) assert.ok(existsSync(new URL(f, dir)), f);
});
