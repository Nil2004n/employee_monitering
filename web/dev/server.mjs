// KeyRing web portal: `npm run dev`. FRONTEND ONLY. Serves the static app on 127.0.0.1; the BROWSER talks directly to the hosted Supabase project (Auth and PostgREST RPC) using the
// public config in web/supabase.public.js. This process proxies nothing, has no gateway, no mock Auth, no database access (it never reads DATABASE_URL and never opens a database
// connection), and does not fall back to anything. For the local database demo use the explicit `npm run dev:local`.
// CSP: the same policy in the HTML meta tag and the HTTP header; connect-src is 'self' plus the one pinned project origin.
// Terminal log: method, path, status and time of requests to THIS server only. Direct Supabase requests never pass through here: inspect them in DevTools -> Network.
import http from "node:http";
import path from "node:path";
import { csp, renderFile, FILES } from "./render.mjs";
import { loadPublicConfig, SetupError, PINNED_URL } from "./public_config.mjs";

const PORT = Number(process.env.PORT || 8787), HOST = "127.0.0.1";
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".woff2": "font/woff2" };

let cfg;
try { cfg = await loadPublicConfig(); renderFile("config.js", "hosted-test", cfg.key); }   // renders once to prove the config is accepted by the renderer too
catch (e) { console.error(`\nCannot start the dev server (setup):\n  ${e instanceof SetupError || e.message ? e.message : e}\n`); process.exit(1); }

const STATIC = new Map([["/", "index.html"], ["/index.html", "index.html"], ["/config.js", "config.js"], ...[...FILES, "config.js"].map((f) => [`/${f}`, f])]);
const server = http.createServer((req, res) => {
  const t0 = process.hrtime.bigint(), u = new URL(req.url, `http://${HOST}:${PORT}`);
  res.on("finish", () => console.log(`${new Date().toISOString().slice(11, 23)}  ${req.method.padEnd(6)} ${u.pathname}  ${res.statusCode}  ${(Number(process.hrtime.bigint() - t0) / 1e6).toFixed(1)} ms`));
  const name = req.method === "GET" ? STATIC.get(u.pathname) : null;
  const head = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer", "Content-Security-Policy": csp("hosted-test", true) };
  if (!name) { res.writeHead(404, { ...head, "Content-Length": 0 }); return res.end(); }
  const body = renderFile(name, "hosted-test", cfg.key);
  res.writeHead(200, { ...head, "Content-Type": TYPES[path.extname(name)], "Content-Length": body.length }); res.end(body);
});
server.on("error", (e) => { console.error(`\nCannot start the dev server:\n  ${e.code === "EADDRINUSE" ? `port ${PORT} is in use (set PORT=...)` : e.message}\n`); process.exit(1); });
server.listen(PORT, HOST, () => {
  console.log(`\nKeyRing web portal (frontend only)\n  Frontend:   http://${HOST}:${PORT}/\n  Backend:    ${PINNED_URL}  (the browser connects directly: Auth /auth/v1, RPC /rest/v1)`);
  console.log("  Config:     web/supabase.public.js (public URL and publishable key; the key is never printed)");
  console.log("  This is the REAL project: accounts are real and confirmation emails are really sent. No local database or gateway is used.");
  console.log("  Network:    open DevTools -> Network and filter by \"supabase\": every Auth and RPC request goes straight to the project and does NOT appear in this terminal.");
  console.log("  Local demo with a local database instead: npm run dev:local.   Stop: Ctrl+C\n");
});
for (const sig of ["SIGINT", "SIGTERM"]) process.on(sig, () => { console.log(`\n${sig}: stopping`); server.close(() => process.exit(0)); setTimeout(() => process.exit(0), 1500).unref(); });
