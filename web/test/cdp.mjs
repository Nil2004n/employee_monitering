// Minimal Chrome DevTools Protocol helper shared by the browser tests (Node 22+ has a global WebSocket). No dependencies.
import { spawn } from "node:child_process";
import { rmSync } from "node:fs";

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// EVERY test browser is cut off from the internet: names other than localhost do not resolve, and anything else (an IP literal) is sent to a dead proxy. So no automated test can reach the
// hosted project, a third party or any external host, whatever the page tries; only 127.0.0.1 and localhost are reachable. There is deliberately no option to switch this off.
const OFFLINE = ["--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE localhost , EXCLUDE 127.0.0.1", "--proxy-server=http://127.0.0.1:9", "--proxy-bypass-list=127.0.0.1;localhost"];

export async function launchChrome({ port, profile, args = [] }) {
  const proc = spawn("chromium", ["--headless=new", ...OFFLINE, "--disable-gpu", "--no-first-run", "--no-default-browser-check", `--user-data-dir=${profile}`,
    `--remote-debugging-port=${port}`, "--window-size=1100,900", ...args, "about:blank"], { stdio: "ignore" });
  let wsUrl = null;
  for (let i = 0; i < 60 && !wsUrl; i++) { try { wsUrl = (await (await fetch(`http://127.0.0.1:${port}/json/version`)).json()).webSocketDebuggerUrl; } catch { await sleep(250); } }
  if (!wsUrl) throw new Error("chromium did not start");
  return { proc, wsUrl, port, async close() { proc.kill("SIGTERM"); await sleep(500); rmSync(profile, { recursive: true, force: true }); } };
}

export class Page {
  constructor(ws) {
    this.ws = ws; this.id = 0; this.pending = new Map(); this.handlers = new Map();
    ws.onmessage = (m) => {
      const d = JSON.parse(m.data);
      if (d.id && this.pending.has(d.id)) { this.pending.get(d.id)(d); this.pending.delete(d.id); }
      else if (d.method && this.handlers.has(d.method)) for (const fn of this.handlers.get(d.method)) fn(d.params);
    };
  }
  on(method, fn) { if (!this.handlers.has(method)) this.handlers.set(method, []); this.handlers.get(method).push(fn); }
  send(method, params = {}) { return new Promise((res, rej) => { const id = ++this.id; this.pending.set(id, (d) => d.error ? rej(new Error(JSON.stringify(d.error))) : res(d.result)); this.ws.send(JSON.stringify({ id, method, params })); }); }
  async eval(expr) { const r = await this.send("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true }); if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || "eval failed"); return r.result.value; }
  async waitFor(expr, ms = 8000) { const t = Date.now(); while (Date.now() - t < ms) { try { if (await this.eval(expr)) return true; } catch {} await sleep(100); } return false; }
  async shot(dir, name) { if (!dir) return; const { writeFileSync } = await import("node:fs"); const r = await this.send("Page.captureScreenshot", { format: "png" }); writeFileSync(`${dir}/${name}.png`, Buffer.from(r.data, "base64")); }
}

export async function newPage(chrome) {
  const bws = new WebSocket(chrome.wsUrl); await new Promise((r) => (bws.onopen = r));
  const created = await new Promise((res) => { bws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id === 1) res(d.result); }; bws.send(JSON.stringify({ id: 1, method: "Target.createTarget", params: { url: "about:blank" } })); });
  const info = await (await fetch(`http://127.0.0.1:${chrome.port}/json`)).json(); const t = info.find((x) => x.id === created.targetId);
  const ws = new WebSocket(t.webSocketDebuggerUrl); await new Promise((r) => (ws.onopen = r));
  const p = new Page(ws); await p.send("Page.enable"); await p.send("Runtime.enable"); return p;
}
