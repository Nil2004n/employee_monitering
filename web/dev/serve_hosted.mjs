// Serves the web app in the HOSTED-TEST configuration: static files only, on 127.0.0.1. The BROWSER talks directly to the hosted Supabase project; this process proxies nothing,
// holds no database or key logic, and only injects the publishable key into the generated config.js. The Content-Security-Policy (meta tag and header, identical) pins connect-src to
// 'self' plus the one reviewed project origin. A publishable key only: a secret or service-role key is refused. Local development uses `npm run dev` instead (local database).
//   key: HUB_PUBLISHABLE_KEY, or the file .local/hosted.key (mode 0600, git-ignored; HOSTED_KEY_FILE overrides the path). Port: HOSTED_PORT (default 8788).
// Terminal log: method, path, status and time. The key is never printed.
import http from "node:http";
import { readFileSync, existsSync, statSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { csp, renderFile, FILES, REVIEWED_ORIGIN, checkPublishableKey } from "./render.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const PORT = Number(process.env.HOSTED_PORT || 8788), HOST = "127.0.0.1";
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8" };
function loadKey() {
  if (process.env.HUB_PUBLISHABLE_KEY) return process.env.HUB_PUBLISHABLE_KEY.trim();
  const f = process.env.HOSTED_KEY_FILE || path.join(ROOT, ".local/hosted.key");
  if (existsSync(f)) { if ((statSync(f).mode & 0o077) !== 0) throw new Error(".local/hosted.key must not be readable by others (chmod 600)"); return readFileSync(f, "utf8").trim(); }
  throw new Error("no publishable key: set HUB_PUBLISHABLE_KEY, or put it in .local/hosted.key (mode 600)");
}
let key; try { key = checkPublishableKey(loadKey()); renderFile("config.js", "hosted-test", key); } catch (e) { console.error(`\nCannot start the hosted-test server:\n  ${e.message}\n`); process.exit(1); }
const STATIC = new Map([["/", "index.html"], ["/index.html", "index.html"], ["/config.js", "config.js"], ...[...FILES, "config.js"].map((f) => [`/${f}`, f])]);
const server = http.createServer((req, res) => {
  const t0 = process.hrtime.bigint(); const u = new URL(req.url, `http://${HOST}:${PORT}`);
  res.on("finish", () => console.log(`${new Date().toISOString().slice(11, 23)}  ${req.method.padEnd(6)} ${u.pathname}  ${res.statusCode}  ${(Number(process.hrtime.bigint() - t0) / 1e6).toFixed(1)} ms`));
  const name = req.method === "GET" ? STATIC.get(u.pathname) : null;
  const head = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer", "Content-Security-Policy": csp("hosted-test", true) };
  if (!name) { res.writeHead(404, { ...head, "Content-Length": 0 }); return res.end(); }
  const body = renderFile(name, "hosted-test", key); res.writeHead(200, { ...head, "Content-Type": TYPES[path.extname(name)], "Content-Length": body.length }); res.end(body);
});
server.on("error", (e) => { console.error(`\nCannot start the hosted-test server:\n  ${e.code === "EADDRINUSE" ? `port ${PORT} is in use (set HOSTED_PORT=...)` : e.message}\n`); process.exit(1); });
server.listen(PORT, HOST, () => {
  console.log(`\nKeyRing web portal (HOSTED project, direct connection)\n  App:        http://${HOST}:${PORT}/\n  API target: ${REVIEWED_ORIGIN}  (the browser connects directly; Auth /auth/v1, data /rest/v1)\n  Key:        publishable key only (from ${process.env.HUB_PUBLISHABLE_KEY ? "HUB_PUBLISHABLE_KEY" : ".local/hosted.key"}); never printed`);
  console.log("  This is the REAL project: accounts you create are real, and confirmation emails are really sent.\n  Network:    DevTools -> Network shows the requests going straight to the project origin (filter by 'supabase').\n  Not available here: the screenshot viewer (disabled) and the local mail inbox (there is none). Stop: Ctrl+C\n");
});
for (const sig of ["SIGINT", "SIGTERM"]) process.on(sig, () => { console.log(`\n${sig}: stopping`); server.close(() => process.exit(0)); setTimeout(() => process.exit(0), 1500).unref(); });
