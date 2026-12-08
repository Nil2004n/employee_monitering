// What the toolbar popup says. Pure functions (no browser API), so they are unit-tested in node.
// Inputs are only: the host/agent connection state kept by background.js, the agent's last acknowledgement, and the active tab's address
// reduced here to its registrable domain. Nothing else about the tab is ever read or shown.
import { domainOf } from "./domain.js";

/** @returns {{level:"ok"|"wait"|"off"|"bad", title:string, detail:string}} */
export function describeAgent(host, ack) {
  if (host && host.error) {
    const missing = /not found|forbidden|not allowed|access to the specified native messaging host/i.test(host.error);
    return missing
      ? { level: "bad", title: "KeyRing is not connected", detail: "This browser cannot find the KeyRing host. Run: make browser (then reload this extension)." }
      : { level: "bad", title: "KeyRing is not connected", detail: "The connection to the KeyRing host failed: " + host.error };
  }
  if (ack && ack.error === "agent-not-running") {
    return { level: "bad", title: "The KeyRing agent is not running", detail: "Start it: make start (or open keyring-ui)." };
  }
  if (ack && ack.ok === true) {
    return { level: "ok", title: "Connected to the KeyRing agent", detail: "The extension can reach the agent on this computer." };
  }
  return { level: "wait", title: "Connecting to KeyRing ...", detail: "Waiting for the agent to answer." };
}

export function describeReporting(host, ack) {
  if ((host && host.error) || !ack || ack.ok !== true) {
    return { level: "wait", title: "Domain reporting: unknown", detail: "It becomes known once the agent answers." };
  }
  if (ack.accepted === true) {
    return { level: "ok", title: "Domain reporting is ON", detail: "The agent is receiving the registrable domain of your active tab. It records only while you are clocked in and not on a break." };
  }
  const msg = String(ack.message || "");
  if (/monitoring is off/i.test(msg)) {
    return { level: "off", title: "Domain reporting is OFF", detail: "Nothing is recorded. To turn it on, run: keyring apps on, then keyring domains on (each shows its own consent text)." };
  }
  return { level: "off", title: "The agent did not take this tab", detail: msg ? "Reason from the agent: " + msg.replace(/^refused:\s*/i, "") : "No reason was given." };
}

const TAB_REASONS = {
  "non-web": "This is not a website (a browser page, file or extension page): nothing is reported.",
  "ip-address": "This is an IP address: nothing is reported.",
  "no-registrable-domain": "This address has no registrable domain: nothing is reported.",
};

/** @param tab {{url?: string, incognito?: boolean} | null} the active tab; only its address is used, and only to take the domain. */
export function describeTab(tab) {
  if (!tab) return { level: "off", title: "This tab", detail: "No active tab." };
  if (tab.incognito) return { level: "off", title: "Private window", detail: "Nothing is ever reported from a private window." };
  const r = domainOf(tab.url || "");
  if (r.domain) return { level: "ok", title: "This tab: " + r.domain, detail: "Only this domain would be reported: never the full address, title or page content." };
  return { level: "off", title: "This tab", detail: TAB_REASONS[r.reason] || "Nothing is reported." };
}

export function describe({ host, ack, tab }) {
  return [describeAgent(host, ack), describeReporting(host, ack), describeTab(tab)];
}

export const PRIVACY_NOTE = "KeyRing never sees full addresses, page titles, content or history, and the extension does nothing in private windows. Turn recording off any time with: keyring domains off";
