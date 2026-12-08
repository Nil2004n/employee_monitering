// KeyRing browser-domain reporter (Chromium, Manifest V3).
// Sends ONLY {focused, domain, reason} about the active tab of the focused, non-private window, to the local
// KeyRing agent through native messaging. It never sends or stores a full URL, title, path, query string,
// page content or history, and it does nothing in private (incognito) windows.
import { domainOf } from "./domain.js";

const HOST = "com.keyring.domain";
const HEARTBEAT_MS = 4000;
let port = null;
let seq = 0;
let timer = null;
// What the popup may show: whether the host answered, and the agent's last acknowledgement (fixed fields only). No page data is kept here.
let hostError = null;
let lastAck = null;

function connect() {
  if (port) return port;
  try {
    port = chrome.runtime.connectNative(HOST);
    port.onDisconnect.addListener(() => {
      port = null;
      if (timer) { clearInterval(timer); timer = null; }
      const err = chrome.runtime.lastError; // host missing or agent not registered: stay quiet, retry on the next event; the popup can say why
      hostError = err && err.message ? String(err.message).slice(0, 200) : "the host closed the connection";
    });
    port.onMessage.addListener((m) => {
      hostError = null;
      lastAck = {
        ok: !!(m && m.ok === true),
        accepted: m && typeof m.accepted === "boolean" ? m.accepted : null,
        error: m && typeof m.error === "string" ? m.error.slice(0, 64) : null,
        message: m && typeof m.message === "string" ? m.message.slice(0, 160) : null,
        at: Date.now(),
      };
    });
    timer = setInterval(() => { void report(); }, HEARTBEAT_MS);
  } catch {
    port = null;
  }
  return port;
}

/** What the browser can truthfully say right now. Never includes the address. */
export async function currentState() {
  let win;
  try {
    win = await chrome.windows.getLastFocused();
  } catch {
    return { focused: false, domain: null, reason: "no-window" };
  }
  if (!win || !win.focused) return { focused: false, domain: null, reason: "browser-not-focused" };
  if (win.incognito) return { focused: true, domain: null, reason: "private" };
  if (win.type !== "normal") return { focused: true, domain: null, reason: "non-normal-window" };
  const [tab] = await chrome.tabs.query({ active: true, windowId: win.id });
  if (!tab) return { focused: true, domain: null, reason: "no-tab" };
  if (tab.incognito) return { focused: true, domain: null, reason: "private" };
  const { domain, reason } = domainOf(tab.url || "");
  return { focused: true, domain, reason };
}

async function report() {
  const p = connect();
  if (!p) return;
  const s = await currentState();
  try {
    p.postMessage({ v: 1, type: "state", seq: ++seq, focused: s.focused, domain: s.domain, reason: s.reason });
  } catch {
    port = null;
  }
}

chrome.tabs.onActivated.addListener(() => { void report(); });
chrome.tabs.onUpdated.addListener((_id, change) => { if (change.url || change.status === "complete") void report(); });
chrome.windows.onFocusChanged.addListener(() => { void report(); });
chrome.runtime.onStartup.addListener(() => { void report(); });
chrome.runtime.onInstalled.addListener(() => { void report(); });
void report();

// The toolbar popup asks for the connection state. Only this extension's own pages may ask.
chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (sender.id !== chrome.runtime.id || !msg || msg.type !== "popup-status") return false;
  (async () => {
    await report();                                           // a fresh answer from the agent
    await new Promise((r) => setTimeout(r, 400));
    sendResponse({ host: { error: hostError, connected: !!port }, ack: lastAck });
  })();
  return true;                                                // answered asynchronously
});
