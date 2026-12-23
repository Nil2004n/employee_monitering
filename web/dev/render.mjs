// Node port of web/dev/render.py: the Content-Security-Policy and the two build configurations (demo, hosted-test).
// render.py remains the reviewed reference used by the Phase 3a harness; web/test/render_parity_test.mjs proves both produce identical output.
// Nothing here contacts any server.
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";

export const REVIEWED_ORIGIN = "https://peicgddznzeumuftieok.supabase.co";
export const WEB = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
export const FILES = ["index.html", "app.js", "api.js", "ui.js", "time.js", "charts.js", "telemetry.js", "evidence.js", "tasks.js", "profile.js", "admin.js", "team.js", "live.js", "minutes.js", "shell.js", "account.js", "search.js", "notifications.js", "messages.js", "dashboard.js", "style.css"];   // config.js is generated per mode
const PLACEHOLDER = "__CSP__";
const UNRELATED = [["default-src", "'none'"], ["script-src", "'self'"], ["style-src", "'self'"]];
const TAIL = [["img-src", "'self' data:"], ["base-uri", "'none'"], ["form-action", "'none'"]];
const HEADER_ONLY = [["frame-ancestors", "'none'"]];

export function connectSrc(mode) {
  if (mode === "demo") return "'self'";
  if (mode === "hosted-test") return "'self' " + REVIEWED_ORIGIN;
  throw new Error("mode must be demo or hosted-test");
}
export function csp(mode, header = false) {
  return [...UNRELATED, ["connect-src", connectSrc(mode)], ...TAIL, ...(header ? HEADER_ONLY : [])].map(([k, v]) => `${k} ${v}`).join("; ");
}
export function checkOrigin(origin) {
  if (origin !== REVIEWED_ORIGIN) throw new Error(`only the reviewed project origin ${REVIEWED_ORIGIN} is accepted (got ${JSON.stringify(origin)})`);
  return origin;
}
export function checkPublishableKey(key) {
  // Frontend config takes a PUBLISHABLE key only (sb_publishable_...). Secret, service-role and legacy JWT keys, passwords and connection strings are all refused.
  if (typeof key !== "string" || !key || key !== key.trim()) throw new Error("no publishable key given");
  if (/^sb_publishable_[A-Za-z0-9_-]{16,}$/.test(key) && !/REPLACE_WITH|PLACEHOLDER/i.test(key)) return key;
  throw new Error("not a publishable key (expected sb_publishable_..., never a secret, service-role or legacy JWT key)");
}
export function configJs(mode, key) {
  if (mode === "demo") {
    return "// Demo configuration (generated): the local gateway serves the app and the API from one origin.\n"
      + "export const config = {\n  apiUrl: window.location.origin,\n  anonKey: \"local-demo-publishable-key\",\n"
      + "  demoNotice: \"Local demo with synthetic data. Nothing here is connected to a live project.\",\n  features: { screenshots: true, localMail: true },   // the local demo shows synthetic images from the local Storage emulation and the local mail outbox\n};\n";
  }
  key = checkPublishableKey(key);
  return "// Hosted-test configuration (generated). Publishable key only; a service-role key must never appear here.\n"
    + `export const config = {\n  apiUrl: ${JSON.stringify(checkOrigin(REVIEWED_ORIGIN))},\n  anonKey: ${JSON.stringify(key)},\n`
    + "  demoNotice: \"Connected to the hosted Supabase project: accounts are real and confirmation emails are really sent.\",\n  features: { screenshots: true, localMail: false },   // the screenshot viewer is ON (approved by the owner 2026-12-05): images are fetched with the viewer's own sign-in and shown only if the database allows it; there is no local mail outbox\n};\n";
}
export function renderIndex(mode) {
  const src = readFileSync(path.join(WEB, "index.html"), "utf8");
  if (!src.includes(PLACEHOLDER)) throw new Error("index.html lost its CSP placeholder");
  return src.replace(PLACEHOLDER, csp(mode, false));
}
export function renderFile(name, mode, key) {
  if (name === "index.html") return Buffer.from(renderIndex(mode));
  if (name === "config.js") return Buffer.from(configJs(mode, key));
  return readFileSync(path.join(WEB, name));
}
export function build(mode, out, key) {
  if (existsSync(out) && readdirSync(out).length) throw new Error(`${out} is not empty`);
  const files = {};
  for (const n of [...FILES, "config.js"]) files[n] = renderFile(n, mode, key);
  files["csp-header.txt"] = Buffer.from(csp(mode, true));
  files["build.json"] = Buffer.from(JSON.stringify({ mode, "connect-src": connectSrc(mode), "meta-csp": csp(mode), "header-csp": csp(mode, true) }, null, 1));
  mkdirSync(out, { recursive: true });
  for (const [n, d] of Object.entries(files)) writeFileSync(path.join(out, n), d);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const a = process.argv.slice(2); const get = (f) => { const i = a.indexOf(f); return i >= 0 ? a[i + 1] : undefined; };
  const mode = get("--mode"), out = get("--out");
  if (!mode || !out) { console.error("usage: node web/dev/render.mjs --mode demo|hosted-test --out DIR   (hosted-test takes the key from web/supabase.public.js)"); process.exit(2); }
  try {
    const key = mode === "hosted-test" ? (await (await import("./public_config.mjs")).loadPublicConfig()).key : undefined;
    build(mode, out, key);
  } catch (e) { console.error("refused:", e.message); process.exit(2); }
  console.log(`built ${mode} into ${out}\nmeta   : ${csp(mode)}\nheader : ${csp(mode, true)}`);
}
