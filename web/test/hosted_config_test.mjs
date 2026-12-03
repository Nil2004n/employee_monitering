// Unit tests of the fail-closed pieces of the hosted harness. No network, no browser, no real credentials (generated placeholders).
import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync, chmodSync, symlinkSync, mkdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Refusal, parseArgs, requireHosted, loadCredentials, Redactor, ROLES, EMAIL_FOR, REVIEWED_REF, REVIEWED_ORIGIN, assertServedConfig } from "./hosted_config.mjs";
import { Audit, FailClosed, decodeRole } from "./hosted_audit.mjs";

const dir = mkdtempSync(join(tmpdir(), "hosted-cfg-")); process.on("exit", () => rmSync(dir, { recursive: true, force: true }));
const goodDoc = () => Object.fromEntries(ROLES.map((r) => [r, { email: EMAIL_FOR[r], password: "pw-" + r + "-0123456789abcdefghij" }]));
function file(name, content, mode = 0o600) { const p = join(dir, name); writeFileSync(p, typeof content === "string" ? content : JSON.stringify(content)); chmodSync(p, mode); return p; }
const refuses = (fn, re) => assert.throws(fn, (e) => e instanceof Refusal && re.test(e.message), `expected a Refusal matching ${re}`);

test("hosted mode is never the default and must name the reviewed project and a credentials file", () => {
  refuses(() => requireHosted(parseArgs([])), /explicitly with --hosted/);
  refuses(() => requireHosted(parseArgs(["--project", REVIEWED_REF, "--creds", "x"])), /explicitly with --hosted/);
  refuses(() => requireHosted(parseArgs(["--hosted"])), /--project must be exactly/);
  refuses(() => requireHosted(parseArgs(["--hosted", "--creds", "x"])), /--project must be exactly/);
  refuses(() => requireHosted(parseArgs(["--hosted", "--project", REVIEWED_REF])), /--creds/);
  const ok = requireHosted(parseArgs(["--hosted", "--project", REVIEWED_REF, "--creds", "/x"]));
  assert.equal(ok.origin, REVIEWED_ORIGIN); assert.equal(ok.mock, null);
});
test("a wrong project ref (or anything but the exact ref) is refused", () => {
  for (const bad of ["otherprojectref12345678", "PEICGDDZNZEUMUFTIEOK", REVIEWED_REF + "x", " " + REVIEWED_REF, `https://${REVIEWED_REF}.supabase.co`, "", "peicgddznzeumuftieo"])
    refuses(() => requireHosted(parseArgs(["--hosted", "--project", bad, "--creds", "/x"])), /--project must be exactly|needs a value/);
});
test("credentials and keys are never accepted on the command line; unknown flags are refused without echoing values", () => {
  for (const argv of [["--hosted", "--password hunter2hunter2hunter2"], ["--hosted", "--password=hunter2hunter2hunter2"], ["--hosted", "--password", "hunter2hunter2hunter2"], ["--hosted", "--email=a@b.c"], ["--key", "sb_secret_x"], ["--hosted", "positional-secret-value"], ["--service-role-key", "eyJ.x.y"]]) {
    assert.throws(() => parseArgs(argv), (e) => e instanceof Refusal && !/hunter2|sb_secret|eyJ|positional-secret|a@b/.test(e.message));
  }
  refuses(() => parseArgs(["--project"]), /needs a value/); refuses(() => parseArgs(["--creds", "--hosted"]), /needs a value/);
});
test("the mock gateway may only be a loopback address", () => {
  for (const bad of ["https://peicgddznzeumuftieok.supabase.co", "http://example.com:80", "http://127.0.0.1", "http://localhost:8787", "http://127.0.0.1:8787/x"])
    refuses(() => requireHosted(parseArgs(["--hosted", "--project", REVIEWED_REF, "--creds", "/x", "--mock-gateway", bad])), /loopback/);
  assert.equal(requireHosted(parseArgs(["--hosted", "--project", REVIEWED_REF, "--creds", "/x", "--mock-gateway", "http://127.0.0.1:8787"])).mock, "http://127.0.0.1:8787");
});
test("a valid 0600 credentials file is accepted and frozen", () => {
  const c = loadCredentials(file("ok.json", goodDoc())); assert.deepEqual(Object.keys(c).sort(), [...ROLES].sort()); assert.ok(Object.isFrozen(c));
});
test("a missing file, a directory and a symlink are rejected", () => {
  refuses(() => loadCredentials(join(dir, "nope.json")), /missing/);
  mkdirSync(join(dir, "d")); refuses(() => loadCredentials(join(dir, "d")), /not a regular file|cannot be opened/);
  const target = file("t.json", goodDoc()); symlinkSync(target, join(dir, "link.json")); refuses(() => loadCredentials(join(dir, "link.json")), /symbolic link/);
});
test("any mode other than exactly 0600 is rejected", () => {
  for (const m of [0o644, 0o640, 0o604, 0o660, 0o666, 0o700, 0o400, 0o601, 0o000 + 0o777]) refuses(() => loadCredentials(file("m" + m.toString(8) + ".json", goodDoc(), m)), /mode 0600/);
});
test("malformed, incomplete, extended or non-synthetic credential files are rejected, without echoing their contents", () => {
  const msgs = [];
  const bad = (name, content, re) => { try { loadCredentials(file(name, content)); assert.fail("accepted " + name); } catch (e) { assert.ok(e instanceof Refusal, name); assert.match(e.message, re, name); msgs.push(e.message); } };
  bad("empty.json", "", /size/); bad("notjson.json", "{not json at all", /valid JSON/); bad("array.json", "[]", /JSON object|size/);
  const missing = goodDoc(); delete missing.E2; bad("missing.json", missing, /exactly the identities/);
  const extra = goodDoc(); extra.Z = { email: "z@example.com", password: "x".repeat(24) }; bad("extra.json", extra, /exactly the identities/);
  const real = goodDoc(); real.M.email = "someone@rcciit.org.in"; bad("real.json", real, /synthetic address/);
  const swapped = goodDoc(); swapped.M.email = EMAIL_FOR.E1; bad("swapped.json", swapped, /synthetic address/);
  const short = goodDoc(); short.O.password = "short"; bad("short.json", short, /weak or malformed/);
  const spaced = goodDoc(); spaced.X.password = "has a space in it 0123456789"; bad("spaced.json", spaced, /weak or malformed/);
  const extraField = goodDoc(); extraField.N.note = "x"; bad("field.json", extraField, /exactly email and password/);
  const nonstr = goodDoc(); nonstr.E1.password = 12345678901234567890; bad("nonstr.json", nonstr, /exactly email and password/);
  assert.ok(msgs.every((m) => !/pw-M-|pw-O-|someone@rcciit|hunter/.test(m)), "an error message contained a value from the file");
});
test("the redactor removes secrets, tokens and keys from anything printed", () => {
  const r = new Redactor(["pw-M-0123456789abcdefghij"]);
  const tok = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoiYXV0aGVudGljYXRlZCJ9.c2lnbmF0dXJl";
  const out = r.clean(`login pw-M-0123456789abcdefghij Bearer ${tok} key sb_publishable_ABCDEFGHIJKLMNOPQR secret sb_secret_zzzzzzzzzzzz`);
  assert.ok(!/pw-M-|eyJ|sb_publishable_|sb_secret_/.test(out), out);
});

// ---- the request auditor: ordinary credentials, the pinned origin, the allow-list, no provisioning
const KEY = "sb_publishable_REHEARSALPLACEHOLDER0000";
const jwt = (role) => { const b = (o) => Buffer.from(JSON.stringify(o)).toString("base64url"); return `${b({ alg: "HS256" })}.${b({ role, sub: "x" })}.sig`; };
const a = () => new Audit({ origin: REVIEWED_ORIGIN, key: KEY, staticOrigin: "http://127.0.0.1:8802" });
const req = (au, over) => au.request({ channel: "api", method: "POST", url: REVIEWED_ORIGIN + "/rest/v1/rpc/hub_my_workspaces", headers: { apikey: KEY, authorization: `Bearer ${jwt("authenticated")}` }, who: "M", ...over });
const stops = (fn, re) => assert.throws(fn, (e) => e instanceof FailClosed && re.test(e.message));
test("audit: only the pinned project origin, the publishable key and ordinary user tokens pass", () => {
  assert.ok(req(a(), {}).kind === "user"); assert.ok(req(a(), { headers: { apikey: KEY } }).kind === "anon");
  stops(() => req(a(), { url: "https://other.supabase.co/rest/v1/rpc/hub_my_workspaces" }), /pinned project origin/);
  stops(() => req(a(), { url: "http://peicgddznzeumuftieok.supabase.co/rest/v1/rpc/hub_my_workspaces" }), /pinned project origin/);
  stops(() => req(a(), { headers: { apikey: "sb_publishable_SOMETHINGELSE00000000", authorization: `Bearer ${jwt("authenticated")}` } }), /apikey is not the publishable key/);
  stops(() => req(a(), { headers: { apikey: KEY, authorization: `Bearer ${jwt("service_role")}` } }), /ordinary signed-in user token/);
  stops(() => req(a(), { headers: { apikey: KEY, authorization: `Bearer ${jwt("supabase_admin")}` } }), /ordinary signed-in user token/);
  stops(() => req(a(), { headers: { apikey: KEY, authorization: "Bearer sb_secret_abcdefghijklmnop" } }), /ordinary signed-in user token/);
  stops(() => req(a(), { headers: { apikey: KEY, authorization: `Bearer ${jwt("authenticated")}`, "x-service-role": "1" } }), /not an ordinary client header/);
});
test("audit: no provisioning, role assignment, Auth change, admin, sign-up or storage path is reachable", () => {
  for (const [method, path] of [["POST", "/auth/v1/signup"], ["POST", "/auth/v1/admin/users"], ["PUT", "/auth/v1/user"], ["GET", "/auth/v1/settings"], ["POST", "/auth/v1/recover"],
      ["POST", "/storage/v1/object/evidence/x"], ["POST", "/rest/v1/rpc/exec_sql"], ["POST", "/rest/v1/tenants"], ["POST", "/rest/v1/employees"], ["GET", "/rest/v1/auth_users"], ["POST", "/rest/v1/rpc/hub_set_role"]])
    stops(() => req(a(), { method, url: REVIEWED_ORIGIN + path }), /allow-list|only the password sign-in|rpc must be POST|table is not|declared to be denied/);
  // direct table writes (including role changes) only as probes declared to be denied
  stops(() => req(a(), { method: "PATCH", url: REVIEWED_ORIGIN + "/rest/v1/workspace_members?role=eq.employee" }), /declared to be denied/);
  stops(() => req(a(), { method: "POST", url: REVIEWED_ORIGIN + "/rest/v1/workspace_members" }), /declared to be denied/);
  assert.ok(req(a(), { method: "PATCH", url: REVIEWED_ORIGIN + "/rest/v1/workspace_members?role=eq.employee", expectDenied: true }).write === "table-write");
  stops(() => req(a(), { method: "POST", url: REVIEWED_ORIGIN + "/auth/v1/token?grant_type=refresh_token" }), /only the password sign-in/);
  // an anonymous write is refused unless it is a probe declared to be denied
  const anonPost = { url: REVIEWED_ORIGIN + "/rest/v1/rpc/hub_post_announcement", headers: { apikey: KEY } };
  stops(() => req(a(), anonPost), /anonymous caller is only allowed as a probe/); assert.equal(req(a(), { ...anonPost, expectDenied: true }).kind, "anon");
});
test("audit: a declared-denied write that succeeds stops the run; a denied one is recorded; summary counts the packet writes", () => {
  const au = a(); const h = (fn, over = {}) => req(au, { url: REVIEWED_ORIGIN + "/rest/v1/rpc/" + fn, ...over });
  au.outcome(h("hub_post_announcement"), 200, "id"); au.outcome(h("hub_post_announcement"), 200, "id"); au.outcome(h("hub_update_announcement"), 200, null); au.outcome(h("hub_delete_announcement"), 200, null);
  au.outcome(h("hub_post_announcement", { expectDenied: true, who: "E1" }), 403, { message: "denied" });
  au.outcome(req(au, { method: "PATCH", url: REVIEWED_ORIGIN + "/rest/v1/announcements?id=eq.x", expectDenied: true }), 200, []);   // hidden row: 200 with no rows = denied
  const s = au.summary(); assert.deepEqual([s.created, s.edited, s.deleted, s.otherSuccessfulWrites, s.deniedProbes, s.deniedProbesThatSucceeded], [2, 1, 1, 0, 2, 0]);
  stops(() => au.outcome(h("hub_delete_announcement", { expectDenied: true, who: "E1" }), 200, null), /STOP.*outside the access contract/);
  stops(() => au.outcome(req(au, { method: "PATCH", url: REVIEWED_ORIGIN + "/rest/v1/announcements?id=eq.x", expectDenied: true }), 200, [{ id: "x" }]), /STOP/);
  assert.equal(au.summary().deniedProbesThatSucceeded, 2);
});
test("a served configuration that is not the pinned origin and the publishable key is refused before any credential is typed", () => {
  const K = "sb_publishable_REHEARSALPLACEHOLDER0000"; assert.ok(assertServedConfig({ apiUrl: REVIEWED_ORIGIN, anonKey: K }, REVIEWED_ORIGIN, K));
  for (const bad of [{ apiUrl: "https://other.supabase.co", anonKey: K }, { apiUrl: REVIEWED_ORIGIN + "/", anonKey: K }, { apiUrl: "http://peicgddznzeumuftieok.supabase.co", anonKey: K },
      { apiUrl: window_origin(), anonKey: K }, { apiUrl: REVIEWED_ORIGIN, anonKey: "sb_secret_abcdefghijklmnop" }, { apiUrl: REVIEWED_ORIGIN, anonKey: "other" }, null, {}])
    refuses(() => assertServedConfig(bad, REVIEWED_ORIGIN, K), /pinned project origin|publishable key/);
});
function window_origin() { return "http://127.0.0.1:8802"; }
test("the harness sources contain no service-role, admin or provisioning capability", async () => {
  const { readFileSync } = await import("node:fs"); const here = new URL(".", import.meta.url).pathname;
  for (const f of ["hosted_config.mjs", "hosted_api.mjs", "hosted_e2e.mjs"]) {
    let t; try { t = readFileSync(here + f, "utf8"); } catch { continue; }
    t = t.split("\n").filter((l) => !/^\s*(\/\/|\*)/.test(l)).join("\n");
    for (const bad of [/SUPABASE_SERVICE/i, /service_role[^"']{0,3}["']\s*[,\]]?\s*[:=]\s*process/i, /\/auth\/v1\/admin/, /\/auth\/v1\/signup/, /insert\s+into\s+auth\./i, /create\s+(table|function|policy)/i, /apply_migration/, /captureScreenshot/, /\.shot\(/, /Tracing\./, /startScreencast/, /net-log/, /enable-logging/])
      assert.ok(!bad.test(t), `${f} matches ${bad}`);
  }
});
