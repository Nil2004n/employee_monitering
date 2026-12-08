// The toolbar popup. Text only (textContent, never HTML injection); no network; it asks the background worker for the connection state and reads the
// active tab itself, reducing the address to its registrable domain inside status.js. Nothing is stored.
import { describe, PRIVACY_NOTE } from "./status.js";

const rowsEl = document.getElementById("rows");
const render = (rows) => {
  rowsEl.textContent = "";
  for (const r of rows) {
    const row = document.createElement("div");
    row.className = "row " + r.level;
    const dot = document.createElement("span"); dot.className = "dot"; dot.setAttribute("aria-hidden", "true");
    const body = document.createElement("div");
    const title = document.createElement("div"); title.className = "title"; title.textContent = r.title;
    const detail = document.createElement("div"); detail.className = "detail"; detail.textContent = r.detail;
    body.append(title, detail); row.append(dot, body); rowsEl.append(row);
  }
};

async function activeTab() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    return tab ? { url: tab.url || "", incognito: !!tab.incognito } : null;
  } catch { return null; }
}

async function ask() {
  try {
    return await Promise.race([
      chrome.runtime.sendMessage({ type: "popup-status" }),
      new Promise((resolve) => setTimeout(() => resolve(null), 3000)),
    ]);
  } catch { return null; }
}

document.getElementById("privacy").textContent = PRIVACY_NOTE;
const tab = await activeTab();
render(describe({ host: null, ack: null, tab }));          // something useful at once
const s = await ask();
render(describe({ host: s && s.host, ack: s && s.ack, tab }));
const v = chrome.runtime.getManifest().version;
document.getElementById("meta").textContent = "Extension " + v + (s && s.ack && s.ack.at ? " · agent answered " + new Date(s.ack.at).toLocaleTimeString() : "");
