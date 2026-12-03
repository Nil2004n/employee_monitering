// One ordinary agent membership lookup for a synthetic identity (packet step E, narrowed): the packaged agent starts, signs in with
// the identity's own password (read from the 0600 credentials file and handed over on stdin, never argv or env) and reads its memberships.
// No clock-in, no device, no session, no event, no sampler. Prints and writes the NORMALIZED membership list so three checkpoints can be compared.
//   node test/agent_lookup.mjs --creds FILE --role M --url URL --out FILE      env: HUB_PUBLISHABLE_KEY
// URL must be the reviewed project origin or a loopback mock (http://127.0.0.1:PORT); anything else is refused.
import { spawn } from "node:child_process";
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { Refusal, loadCredentials, REVIEWED_ORIGIN, ROLES, Redactor } from "./hosted_config.mjs";

export function parseLookupArgs(argv) {
  const o = {}; const allowed = new Set(["--creds", "--role", "--url", "--out"]);
  for (let i = 0; i < argv.length; i += 2) { if (!allowed.has(argv[i]) || argv[i + 1] === undefined) throw new Refusal("unsupported argument; credentials are never accepted on the command line"); o[argv[i].slice(2)] = argv[i + 1]; }
  if (!o.creds || !o.role || !o.url || !o.out) throw new Refusal("--creds, --role, --url and --out are required");
  if (!ROLES.includes(o.role)) throw new Refusal("unknown role");
  if (o.url !== REVIEWED_ORIGIN && !/^http:\/\/127\.0\.0\.1:\d{2,5}$/.test(o.url)) throw new Refusal("--url must be the reviewed project origin or a loopback mock");
  return o;
}

/** The agent's Membership records reduced to the fields that matter, sorted: what must be identical at every checkpoint. */
export function normalize(raw) {
  const list = Array.isArray(raw) ? raw : (raw.memberships || raw.items || Object.values(raw).find(Array.isArray) || []);
  const pick = (m) => ({ workspaceCode: m.workspaceCode ?? m.code, workspaceName: m.workspaceName ?? m.name, workspaceId: m.workspaceId ?? m.id, tenantId: m.tenantId, employeeId: m.employeeId, email: m.email });
  return list.map(pick).sort((a, b) => String(a.workspaceCode).localeCompare(String(b.workspaceCode)));
}

async function main() {
  const a = parseLookupArgs(process.argv.slice(2)); const creds = loadCredentials(a.creds); const key = process.env.HUB_PUBLISHABLE_KEY;
  if (!key || !(key.startsWith("sb_publishable_"))) throw new Refusal("HUB_PUBLISHABLE_KEY must hold a publishable key (sb_publishable_...)");
  if (process.env.HUB_HARNESS_NO_LIVE === "1" && a.url === REVIEWED_ORIGIN) throw new Refusal("live requests are disabled in this environment (HUB_HARNESS_NO_LIVE=1)");
  const out = new Redactor([creds[a.role].password, key]);
  const tmp = mkdtempSync(`${tmpdir()}/lookup-out-`); const raw = `${tmp}/membership.json`;
  const sh = new URL("../dev/agent_lookup.sh", import.meta.url).pathname;
  const child = spawn("sh", [sh], { env: { ...process.env, EMAIL: creds[a.role].email, URL: a.url, KEY: key, OUT: raw }, stdio: ["pipe", "ignore", "pipe"] });
  let err = ""; child.stderr.on("data", (d) => (err += d)); child.stdin.end(creds[a.role].password + "\n");
  const code = await new Promise((r) => child.on("close", r));
  try { if (code !== 0) throw new Refusal("the agent lookup failed: " + out.clean(err).split("\n").slice(-2).join(" ").slice(0, 200)); const n = normalize(JSON.parse(readFileSync(raw, "utf8"))); writeFileSync(a.out, JSON.stringify(n, null, 1)); console.log(JSON.stringify(n)); }
  finally { rmSync(tmp, { recursive: true, force: true }); }
}
if (import.meta.url === `file://${process.argv[1]}`) main().then(() => process.exit(0)).catch((e) => { console.error(e instanceof Refusal ? "refused: " + e.message : "error: " + (e && e.message)); process.exit(e instanceof Refusal ? 2 : 4); });
