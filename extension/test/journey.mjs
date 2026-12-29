// REAL-BROWSER journeys for the browser-domain reporter: the installer writes the native-messaging manifest, the browser loads the extension, the extension connects to the registered host and sends
// {v,type,seq,focused,domain,reason} messages. The host here is a RECORDING STUB (not the agent), so this proves the browser <-> native-messaging leg, the manifest the installer writes (allowed_origins /
// allowed_extensions) and that no address, path or query ever leaves the browser. It does NOT prove the agent's side (covered by the Java tests) and it does not prove a registrable domain in a live
// browser: the test browsers are cut off from every name except localhost and 127.0.0.1 (as in every test here), where a domain does not exist by definition; domain reduction is unit-tested.
// Targets: Chromium (headless, --load-extension) and Firefox (geckodriver, temporary add-on). Anything not installed is reported UNVERIFIED, never passed. Google Chrome: not installed here => UNVERIFIED.
// Usage: node extension/test/journey.mjs   (needs target/classes: mvn -q compile)
import { spawnSync, spawn } from "node:child_process";
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, existsSync, cpSync, chmodSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { launchChrome, newPage, Page, sleep } from "../../web/test/cdp.mjs";
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const results = []; const rec = (target, name, status, detail = "") => { results.push({ target, name, status }); console.log(`${status.padEnd(10)} ${target}: ${name}${detail ? "  <- " + detail : ""}`); };
const have = (bin) => spawnSync("sh", ["-c", `command -v ${bin}`]).status === 0;
const T = mkdtempSync(path.join(tmpdir(), "kr-journey-"));
const server = createServer((req, res) => { res.setHeader("content-type", "text/html"); res.end("<title>SECRET-TITLE</title><p>SECRET-CONTENT</p>"); });
await new Promise((r) => server.listen(0, "127.0.0.1", r)); const PORT = server.address().port;
const SECRET_URL = `http://127.0.0.1:${PORT}/secret-path/page?token=abc123#frag`;

function stubHost(out) {
  const p = path.join(T, `host-${path.basename(out)}.py`);
  writeFileSync(p, `#!/usr/bin/env python3\nimport struct, sys\nopen(${JSON.stringify(out)} + '.started', 'a').write(' '.join(sys.argv) + '\\n')\nout = open(${JSON.stringify(out)}, 'ab', buffering=0)\nwhile True:\n    h = sys.stdin.buffer.read(4)\n    if len(h) < 4: break\n    n = struct.unpack('@I', h)[0]\n    out.write(sys.stdin.buffer.read(n) + b'\\n')\n`);
  chmodSync(p, 0o755); return p;
}
/** Registers the host with the REAL installer code, then points the manifest at the recording stub. */
function register(browser, manifestDir, stub, extraArgs = []) {
  const r = spawnSync("java", ["-cp", path.join(ROOT, "target/classes"), `-Dkeyring.home=${path.join(T, "kr-" + browser)}`, "com.keyring.cli.Main", "browser", "install", "--browser", browser, "--manifest-dir", manifestDir, ...extraArgs], { encoding: "utf8", env: { ...process.env, KEYRING_HOME: path.join(T, "kr-" + browser) } });
  const f = path.join(manifestDir, "com.keyring.domain.json");
  if (r.status !== 0 || !existsSync(f)) throw new Error("installer failed: " + (r.stderr || r.stdout));
  const m = JSON.parse(readFileSync(f, "utf8")); const original = { ...m }; m.path = stub; writeFileSync(f, JSON.stringify(m)); return { manifest: original, file: f };
}
const readMsgs = (f) => existsSync(f) ? readFileSync(f, "utf8").split("\n").filter(Boolean).map((l) => JSON.parse(l)) : [];
async function waitMsgs(f, n = 2, ms = 20000) { const t = Date.now(); while (Date.now() - t < ms) { if (readMsgs(f).length >= n) return readMsgs(f); await sleep(300); } return readMsgs(f); }
function judge(target, msgs, regInfo, idField, idValue) {
  rec(target, "the installer's manifest names exactly the one extension", regInfo.manifest[idField] && regInfo.manifest[idField].length === 1 && regInfo.manifest[idField][0].includes(idValue) && regInfo.manifest.type === "stdio" ? "PASS" : "FAIL", JSON.stringify(regInfo.manifest[idField]));
  rec(target, "the browser started the registered native host and the extension delivered messages", msgs.length >= 1 ? "PASS" : "FAIL", `${msgs.length} messages`);
  rec(target, "every message is {v:1,type:'state',seq,focused,domain,reason} and nothing else", msgs.length > 0 && msgs.every((m) => m.v === 1 && m.type === "state" && typeof m.seq === "number" && "focused" in m && "domain" in m && "reason" in m && Object.keys(m).length === 6) ? "PASS" : "FAIL", JSON.stringify(msgs[0]));
  const blob = JSON.stringify(msgs);
  rec(target, "no address, path, query, title or page content appears in any message", msgs.length > 0 && !/secret-path|token|abc123|SECRET|127\.0\.0\.1|frag/i.test(blob) ? "PASS" : "FAIL", blob.slice(0, 200));
  rec(target, "an IP-literal address yields no domain (not a registrable name)", msgs.some((m) => m.domain === null) && msgs.every((m) => m.domain === null) ? "PASS" : "FAIL", blob.slice(0, 200));
}

// ---------------------------------------------------------------- Chromium
if (process.env.ONLY && process.env.ONLY !== "chromium") rec("chromium", "journey", "UNVERIFIED", "skipped by ONLY");
else if (!have("chromium")) rec("chromium", "journey", "UNVERIFIED", "chromium is not installed");
else try {
  const profile = path.join(T, "chromium-profile"); const nm = path.join(profile, "NativeMessagingHosts"); mkdirSync(nm, { recursive: true });
  const out = path.join(T, "chromium.jsonl"); const reg = register("chromium", nm, stubHost(out), ["--extension-id", readFileSync(path.join(ROOT, "extension/chromium/DEV_EXTENSION_ID.txt"), "utf8").trim()]);
  const ext = path.join(ROOT, "extension/chromium");
  const chrome = await launchChrome({ port: 9361, profile, args: [`--load-extension=${ext}`, `--disable-extensions-except=${ext}`] });
  // navigate the browser's FIRST tab (the one that is active), so the secret address is what the extension sees
  const first = (await (await fetch(`http://127.0.0.1:9361/json`)).json()).find((x) => x.type === "page");
  const ws = new WebSocket(first.webSocketDebuggerUrl); await new Promise((r) => (ws.onopen = r)); const p = new Page(ws); await p.send("Page.navigate", { url: SECRET_URL }); await sleep(2500);
  await waitMsgs(out, 3); const t0 = Date.now(); while (Date.now() - t0 < 15000 && !readMsgs(out).some((m) => m.reason === "ip-address")) await sleep(500);
  const msgs = readMsgs(out);
  rec("chromium", "the extension saw the address page as the active tab (reason ip-address)", msgs.some((m) => m.reason === "ip-address") ? "PASS" : "FAIL", JSON.stringify(msgs.map((m) => m.reason)));
  judge("chromium", msgs, reg, "allowed_origins", readFileSync(path.join(ROOT, "extension/chromium/DEV_EXTENSION_ID.txt"), "utf8").trim());
  const before = readMsgs(out).length; await sleep(9000);
  rec("chromium", "it keeps reporting while the browser runs (heartbeat)", readMsgs(out).length > before ? "PASS" : "FAIL", `${before} -> ${readMsgs(out).length}`);
  // the toolbar popup renders real status text (opened as a tab so it can be read), and shows no address
  const extId = readFileSync(path.join(ROOT, "extension/chromium/DEV_EXTENSION_ID.txt"), "utf8").trim();
  const popup = await newPage(chrome); await popup.send("Page.navigate", { url: `chrome-extension://${extId}/popup.html` }); await sleep(4500);
  const shown = (await popup.send("Runtime.evaluate", { expression: "document.body.innerText", returnByValue: true })).result.value || "";
  rec("chromium", "the toolbar popup renders the KeyRing status rows", /KeyRing/.test(shown) && /Domain reporting/.test(shown) && /This tab|Private window/.test(shown) ? "PASS" : "FAIL", shown.replace(/\s+/g, " ").slice(0, 160));
  rec("chromium", "the popup shows no address, path or query", !/secret-path|token|abc123|127\.0\.0\.1|frag/i.test(shown) ? "PASS" : "FAIL");
  await chrome.close();
  // an extension id that the manifest does not name is refused by the browser: no message
  const nm2 = path.join(T, "other-profile", "NativeMessagingHosts"); mkdirSync(nm2, { recursive: true }); const out2 = path.join(T, "chromium-other.jsonl");
  register("chromium", nm2, stubHost(out2), ["--extension-id", "a".repeat(32)]);
  const chrome2 = await launchChrome({ port: 9362, profile: path.join(T, "other-profile"), args: [`--load-extension=${ext}`, `--disable-extensions-except=${ext}`] });
  const p2 = await newPage(chrome2); await p2.send("Page.navigate", { url: SECRET_URL }); await sleep(9000);
  rec("chromium", "a host registered for a DIFFERENT extension id receives nothing from this extension", readMsgs(out2).length === 0 ? "PASS" : "FAIL", `${readMsgs(out2).length} messages`);
  await chrome2.close();
} catch (e) { rec("chromium", "journey completed", "FAIL", String(e && e.stack || e).slice(0, 300)); }

// ---------------------------------------------------------------- Firefox
// Launched directly (not through geckodriver) so that HOME, and with it ~/.mozilla/native-messaging-hosts, is exactly the throwaway directory. The unsigned test build is auto-installed from the
// THROWAWAY profile's extensions folder with xpinstall.signatures.required=false: that preference exists ONLY in this test profile (Firefox ESR honours it) and is not an installation requirement.
// A user installs the unsigned build as a temporary add-on (about:debugging) or uses a signed build; the geckodriver temporary-install path was verified separately (see docs/history/status.md).
const ffBin = have("firefox-esr") ? "firefox-esr" : have("firefox") ? "firefox" : null;
if (process.env.ONLY && process.env.ONLY !== "firefox") rec("firefox", "journey", "UNVERIFIED", "skipped by ONLY");
else if (!ffBin) rec("firefox", "journey", "UNVERIFIED", "firefox is not installed");
else try {
  const home = path.join(T, "ffhome"); const nm = path.join(home, ".mozilla/native-messaging-hosts"); mkdirSync(nm, { recursive: true });
  const out = path.join(T, "firefox.jsonl"); const reg = register("firefox", nm, stubHost(out));
  const prof = path.join(T, "ffprofile"); const ext = path.join(prof, "extensions", "keyring-domain@keyring.local"); mkdirSync(ext, { recursive: true });
  for (const f of ["background.js", "domain.js", "psl-data.js", "status.js", "popup.html", "popup.css", "popup.js"]) cpSync(path.join(ROOT, "extension/chromium", f), path.join(ext, f));
  cpSync(path.join(ROOT, "extension/chromium/icons"), path.join(ext, "icons"), { recursive: true });
  cpSync(path.join(ROOT, "extension/firefox/manifest.json"), path.join(ext, "manifest.json"));
  writeFileSync(path.join(prof, "user.js"), ['xpinstall.signatures.required=false', 'extensions.autoDisableScopes=0', 'extensions.enabledScopes=15', 'network.proxy.type=1', 'network.proxy.http="127.0.0.1"', 'network.proxy.http_port=9',
    'network.proxy.no_proxies_on="localhost,127.0.0.1"', 'app.update.auto=false', 'datareporting.policy.dataSubmissionEnabled=false', 'browser.shell.checkDefaultBrowser=false'].map((l) => { const [k, ...v] = l.split("="); return `user_pref("${k}", ${v.join("=")});`; }).join("\n"));
  const ff = spawn(`/usr/bin/${ffBin}`, ["--headless", "--no-remote", "--profile", prof, SECRET_URL], { env: { ...process.env, HOME: home }, stdio: "ignore" });
  const msgs = await waitMsgs(out, 2, 30000); judge("firefox", msgs, reg, "allowed_extensions", "keyring-domain@keyring.local");
  const before = readMsgs(out).length; await sleep(9000);
  rec("firefox", "it keeps reporting while the browser runs (heartbeat)", readMsgs(out).length > before ? "PASS" : "FAIL", `${before} -> ${readMsgs(out).length}`);
  ff.kill("SIGTERM"); await sleep(1500);
} catch (e) { rec("firefox", "journey completed", "FAIL", String(e && e.stack || e).slice(0, 300)); }

rec("google-chrome", "journey", have("google-chrome") ? "UNVERIFIED" : "UNVERIFIED", have("google-chrome") ? "installed but not automated here" : "Google Chrome is not installed on this machine; only the installer unit tests cover it");
server.close(); rmSync(T, { recursive: true, force: true });
const fail = results.filter((r) => r.status === "FAIL").length, pass = results.filter((r) => r.status === "PASS").length, unv = results.filter((r) => r.status === "UNVERIFIED").length;
console.log(`\n${pass} passed, ${fail} failed, ${unv} unverified`); process.exit(fail ? 1 : 0);
