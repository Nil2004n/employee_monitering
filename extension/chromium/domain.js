// Reduces a tab address to its registrable domain (eTLD+1) using the bundled Public Suffix List.
// Runs INSIDE the browser extension: nothing but the resulting domain is ever sent to the KeyRing agent.
import { PSL_RULES } from "./psl-data.js";

const rules = new Set();
const wildcards = new Set();
const exceptions = new Set();
for (const r of PSL_RULES) {
  if (r.startsWith("!")) exceptions.add(r.slice(1));
  else if (r.startsWith("*.")) wildcards.add(r.slice(2));
  else rules.add(r);
}

/** Number of labels in the public suffix of a host (labels are lowercase ASCII/punycode). */
function suffixLabelCount(labels) {
  const n = labels.length;
  for (let i = 0; i < n; i++) {
    if (exceptions.has(labels.slice(i).join("."))) return n - i - 1; // an exception drops its leftmost label
  }
  for (let i = 0; i < n; i++) {
    if (rules.has(labels.slice(i).join("."))) return n - i;
    if (i + 1 < n && wildcards.has(labels.slice(i + 1).join("."))) return n - i;
  }
  return 1; // the implicit "*" rule
}

/** "a.b.example.co.uk" -> "example.co.uk"; null for a bare suffix or a single label. */
export function registrableDomain(host) {
  const labels = String(host).toLowerCase().replace(/\.$/, "").split(".");
  if (labels.length < 2 || labels.some((l) => l === "")) return null;
  const s = suffixLabelCount(labels);
  if (labels.length <= s) return null;
  return labels.slice(labels.length - s - 1).join(".");
}

/**
 * @returns {{domain: string|null, reason: string}}  Only web pages (http/https) with a registrable domain
 * produce a domain. Everything else is reported with a fixed reason and no detail.
 */
export function domainOf(url) {
  let u;
  try {
    u = new URL(url);
  } catch {
    return { domain: null, reason: "non-web" };
  }
  if (u.protocol !== "http:" && u.protocol !== "https:") return { domain: null, reason: "non-web" };
  const host = u.hostname;
  if (!host) return { domain: null, reason: "non-web" };
  if (host.includes(":") || /^\d{1,3}(\.\d{1,3}){3}$/.test(host)) return { domain: null, reason: "ip-address" };
  const d = registrableDomain(host);
  return d ? { domain: d, reason: "ok" } : { domain: null, reason: "no-registrable-domain" };
}
