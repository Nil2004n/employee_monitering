// Integration tests of the hosted harness through its REAL command line. Every case must exit with code 2 (refused) BEFORE any request is made,
// and no output may contain a password from the credentials file. Uses generated placeholder credentials in temporary 0600 files; needs no server.
import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, writeFileSync, chmodSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ROLES, EMAIL_FOR, REVIEWED_REF } from "./hosted_config.mjs";

const HERE = new URL(".", import.meta.url).pathname; const dir = mkdtempSync(join(tmpdir(), "hosted-cli-")); process.on("exit", () => rmSync(dir, { recursive: true, force: true }));
const pw = (r) => `placeholder-${r}-0123456789abcdefgh`;
const doc = () => Object.fromEntries(ROLES.map((r) => [r, { email: EMAIL_FOR[r], password: pw(r) }]));
function creds(name, d = doc(), mode = 0o600) { const p = join(dir, name); writeFileSync(p, JSON.stringify(d)); chmodSync(p, mode); return p; }
const KEY = "sb_publishable_REHEARSALPLACEHOLDER0000";
function run(args, env = {}) { const r = spawnSync("node", [HERE + "hosted_e2e.mjs", ...args], { env: { PATH: process.env.PATH, HOME: process.env.HOME, HUB_HARNESS_NO_LIVE: "1", HUB_PUBLISHABLE_KEY: KEY, ...env }, encoding: "utf8", timeout: 20000 }); return { code: r.status, out: (r.stdout || "") + (r.stderr || "") }; }
const refused = (r, re) => { assert.equal(r.code, 2, r.out); assert.match(r.out, re, r.out); assert.ok(!ROLES.some((x) => r.out.includes(pw(x))), "a password was printed"); assert.ok(!/PASS |FAIL /.test(r.out), "a check ran before the refusal"); };
const ok = (extra = []) => ["--hosted", "--project", REVIEWED_REF, "--mock-gateway", "http://127.0.0.1:59999", ...extra];   // port 59999: nothing listens; a refusal must come first

test("default: no arguments runs nothing (the local demo is e2e.mjs)", () => refused(run([]), /explicitly with --hosted/));
test("hosted mode without the pinned project or with a wrong one", () => { refused(run(["--hosted", "--creds", creds("a.json")]), /--project must be exactly/); refused(run(["--hosted", "--project", "someotherprojectref0000", "--creds", creds("b.json")]), /--project must be exactly/); });
test("a missing credentials file", () => refused(run([...ok(), "--creds", join(dir, "absent.json")]), /credentials file is missing/));
test("a credentials file that is group- or world-readable (every broader mode)", () => { for (const m of [0o644, 0o640, 0o604, 0o660, 0o666, 0o700]) refused(run([...ok(), "--creds", creds(`m${m}.json`, doc(), m)]), /mode 0600/); });
test("missing fixture credentials (an identity absent, an empty file, a non-synthetic address)", () => {
  const d1 = doc(); delete d1.M; refused(run([...ok(), "--creds", creds("nom.json", d1)]), /exactly the identities/);
  refused(run([...ok(), "--creds", creds("empty.json", {})]), /exactly the identities/);
  const d2 = doc(); d2.E1.email = "someone@rcciit.org.in"; refused(run([...ok(), "--creds", creds("real.json", d2)]), /synthetic address/);
});
test("a credential on the command line is refused and never echoed", () => {
  const r = run([...ok(), "--creds", creds("c.json"), "--password", pw("M")]); refused(r, /unknown or unsupported argument \(--password\)/);
  refused(run([...ok(), "--creds", creds("c2.json"), `--password=${pw("M")}`]), /not echoed/);
});
test("a mock gateway that is not loopback is refused (no way to point a rehearsal at the network)", () => refused(run(["--hosted", "--project", REVIEWED_REF, "--creds", creds("d.json"), "--mock-gateway", "https://peicgddznzeumuftieok.supabase.co"]), /loopback/));
test("live requests are refused in an environment that disables them", () => refused(run(["--hosted", "--project", REVIEWED_REF, "--creds", creds("e.json")]), /live requests are disabled/));
test("a key that is not a publishable key is refused before any request (secret key, empty, missing)", () => {
  refused(run([...ok(), "--creds", creds("f.json")], { HUB_PUBLISHABLE_KEY: "sb_secret_abcdefghijklmnopqrstuvwx" }), /hosted-test build was refused/);
  refused(run([...ok(), "--creds", creds("g.json")], { HUB_PUBLISHABLE_KEY: "" }), /HUB_PUBLISHABLE_KEY/);
  const b = (o) => Buffer.from(JSON.stringify(o)).toString("base64url"); const svc = `${b({ alg: "HS256" })}.${b({ role: "service_role" })}.sig`;
  refused(run([...ok(), "--creds", creds("h.json")], { HUB_PUBLISHABLE_KEY: svc }), /hosted-test build was refused/);
});
