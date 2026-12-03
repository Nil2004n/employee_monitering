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

function connect() {
  if (port) return port;
  try {
    port = chrome.runtime.connectNative(HOST);
    port.onDisconnect.addListener(() => {
      port = null;
      if (timer) { clearInterval(timer); timer = null; }
      void chrome.runtime.lastError; // host missing or agent not registered: stay quiet, retry on the next event
    });
    port.onMessage.addListener(() => {}); // acknowledgements carry no data we need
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
