// Races in real parallel database sessions (no mocks): two ownership transfers at once, one invitation accepted twice at once, one account accepting invitations from two
// organisations at once, two accounts creating the same workspace identifier at once, one account creating at once. The database must end in a consistent state every time.
// Usage: node web/test/concurrency_test.mjs   (DATABASE_URL, default: the legacy demo database in /tmp/hub-demo, i.e. after web/dev/up.sh). Synthetic data; leaves new rows behind.
import crypto from "node:crypto";
import pg from "pg";
import { assertLoopback } from "../dev/localdb.mjs";
const URL_ = process.env.DATABASE_URL || "postgres://postgres@localhost/postgres?host=/tmp/hub-demo"; assertLoopback(URL_);
const RUN = crypto.randomBytes(3).toString("hex");
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const root = new pg.Client({ connectionString: URL_ }); await root.connect();
const uuid = () => crypto.randomUUID();
async function user(email, confirmed = true) { const id = uuid(); await root.query("insert into auth.users (id, email, email_confirmed_at) values ($1, $2, $3)", [id, email, confirmed ? new Date() : null]); return id; }
/** Run fn as the authenticated user `sub` in its own connection and transaction (like one API request). Resolves {ok, value|code}. */
async function as(sub, fn) {
  const c = new pg.Client({ connectionString: URL_ }); await c.connect();
  try { await c.query("begin"); await c.query("set local role authenticated"); await c.query("select set_config('request.jwt.sub', $1, true)", [sub]); const v = await fn(c); await c.query("commit"); return { ok: true, value: v }; }
  catch (e) { try { await c.query("rollback"); } catch {} return { ok: false, code: e.code, message: e.message }; }
  finally { await c.end(); }
}
const call = (sub, text, params = []) => as(sub, async (c) => (await c.query(text, params)).rows[0]);
const one = async (q, p = []) => (await root.query(q, p)).rows[0];

// ---- two ownership transfers at once
const O = await user(`o.${RUN}@c.test`), A = await user(`a.${RUN}@c.test`), B = await user(`b.${RUN}@c.test`);
const ws = (await call(O, "select ws_create($1, $2) as id", [`Race ${RUN}`, `race-${RUN}`])).value.id;
for (const [u, em] of [[A, `a.${RUN}@c.test`], [B, `b.${RUN}@c.test`]]) {
  const inv = (await call(O, "select ws_invite($1, $2, 'employee') as r", [ws, em])).value.r; const r = await call(u, "select ws_invite_accept($1) as w", [inv.token]); if (!r.ok) throw new Error("setup: " + r.message);
}
const emp = async (u) => (await one("select id from employees where auth_user_id = $1", [u])).id;
const [eA, eB] = [await emp(A), await emp(B)];
const t = await Promise.all([call(O, "select ws_transfer_ownership($1, $2, $3) as x", [ws, eA, `RACE-${RUN}`.toUpperCase()]), call(O, "select ws_transfer_ownership($1, $2, $3) as x", [ws, eB, `RACE-${RUN}`.toUpperCase()])]);
const owners = (await root.query("select e.email, m.role from workspace_members m join employees e on e.id = m.employee_id where m.workspace_id = $1 order by 1", [ws])).rows;
check("two transfers at once: exactly one succeeds, the other is refused", t.filter((x) => x.ok).length === 1 && t.filter((x) => !x.ok && x.code === "42501").length === 1, JSON.stringify(t.map((x) => x.ok ? "ok" : x.code)));
check("... the workspace has exactly one Owner and the former Owner is an Admin", owners.filter((r) => r.role === "owner").length === 1 && owners.find((r) => r.email.startsWith("o.")).role === "manager", JSON.stringify(owners));
const NEW = owners.find((r) => r.role === "owner").email.startsWith("a.") ? A : B, OTHER = NEW === A ? B : A;
const t2 = await Promise.all([call(NEW, "select ws_transfer_ownership($1, $2, $3) as x", [ws, await emp(O), `RACE-${RUN}`.toUpperCase()]), call(NEW, "select ws_transfer_ownership($1, $2, $3) as x", [ws, await emp(OTHER), `RACE-${RUN}`.toUpperCase()]), call(NEW, "select hub_set_role($1, $2, 'manager') as x", [ws, await emp(OTHER)])]);
check("a transfer racing role changes by the same Owner: still exactly one Owner and never zero", (await one("select count(*)::int n from workspace_members where workspace_id = $1 and role = 'owner'", [ws])).n === 1, JSON.stringify(t2.map((x) => x.ok ? "ok" : x.code)));

// ---- one invitation accepted twice at once
const N = await user(`n.${RUN}@c.test`); const inv = (await call(NEW, "select ws_invite($1, $2, 'employee') as r", [ws, `n.${RUN}@c.test`])).value.r;
const acc = await Promise.all([call(N, "select ws_invite_accept($1) as w", [inv.token]), call(N, "select ws_invite_accept($1) as w", [inv.token]), call(N, "select ws_invite_accept($1) as w", [inv.token])]);
check("one invitation accepted three times at once: exactly one acceptance", acc.filter((x) => x.ok).length === 1, JSON.stringify(acc.map((x) => x.ok ? "ok" : x.code)));
check("... one membership, one employee record, the invitation is accepted", (await one("select count(*)::int n from workspace_members m join employees e on e.id = m.employee_id where m.workspace_id = $1 and e.auth_user_id = $2", [ws, N])).n === 1
  && (await one("select count(*)::int n from employees where auth_user_id = $1", [N])).n === 1 && (await one("select status from workspace_invitations where id = $1", [inv.id])).status === "accepted");

// ---- one account, invitations from two organisations, at once
const W2 = await user(`w2.${RUN}@c.test`); const ws2 = (await call(W2, "select ws_create($1, $2) as id", [`Other ${RUN}`, `other-${RUN}`])).value.id;
const M = await user(`m.${RUN}@c.test`); const i1 = (await call(NEW, "select ws_invite($1, $2, 'employee') as r", [ws, `m.${RUN}@c.test`])).value.r, i2 = (await call(W2, "select ws_invite($1, $2, 'employee') as r", [ws2, `m.${RUN}@c.test`])).value.r;
const both = await Promise.all([call(M, "select ws_invite_accept($1) as w", [i1.token]), call(M, "select ws_invite_accept($1) as w", [i2.token])]);
check("one account accepting invitations of two organisations at once: exactly one wins, never two employee records", both.filter((x) => x.ok).length === 1 && (await one("select count(*)::int n from employees where auth_user_id = $1", [M])).n === 1, JSON.stringify(both.map((x) => x.ok ? "ok" : x.message.slice(0, 40))));

// ---- two accounts creating the same identifier; one account creating twice at once
const P = await user(`p.${RUN}@c.test`), Q = await user(`q.${RUN}@c.test`); const base = await one("select (select count(*) from tenants)::int t, (select count(*) from employees)::int e, (select count(*) from workspaces)::int w");
const same = await Promise.all([call(P, "select ws_create('Same', $1) as id", [`same-${RUN}`]), call(Q, "select ws_create('Same', $1) as id", [`same-${RUN}`])]);
const after = await one("select (select count(*) from tenants)::int t, (select count(*) from employees)::int e, (select count(*) from workspaces)::int w");
check("two accounts creating the same identifier at once: one wins, the other gets 23505", same.filter((x) => x.ok).length === 1 && same.some((x) => x.code === "23505"), JSON.stringify(same.map((x) => x.ok ? "ok" : x.code)));
check("... exactly one tenant, one employee and one workspace were added (the loser left nothing behind)", after.t - base.t === 1 && after.e - base.e === 1 && after.w - base.w === 1, JSON.stringify([base, after]));
const R = await user(`r.${RUN}@c.test`); const twice = await Promise.all([call(R, "select ws_create('One', $1) as id", [`one-${RUN}`]), call(R, "select ws_create('Two', $1) as id", [`two-${RUN}`])]);
check("one account creating two workspaces at once: one organisation and one employee record only", twice.every((x) => x.ok) && (await one("select count(*)::int n from employees where auth_user_id = $1", [R])).n === 1 && (await one("select count(distinct w.tenant_id)::int n from workspace_members m join employees e on e.id = m.employee_id join workspaces w on w.id = m.workspace_id where e.auth_user_id = $1", [R])).n === 1);

// ---- class-code joins (codes are used in memory only and never printed)
const ownJ = await user(`jo.${RUN}@c.test`), ownK = await user(`ko.${RUN}@c.test`);
const wsJ = (await call(ownJ, "select ws_create($1, $2) as id", [`Join ${RUN}`, `join-${RUN}`])).value.id, wsK = (await call(ownK, "select ws_create($1, $2) as id", [`Other ${RUN}`, `joink-${RUN}`])).value.id;
const codeJ = (await call(ownJ, "select hub_join_set($1, true) as c", [wsJ])).value.c, codeK = (await call(ownK, "select hub_join_set($1, true) as c", [wsK])).value.c;
const count = async (sql, p) => (await one(sql, p)).n;
const J1 = await user(`j1.${RUN}@c.test`); const three = await Promise.all([1, 2, 3].map(() => call(J1, "select hub_join($1) as w", [codeJ])));
check("one new account joining with the same code three times at once: no error, exactly one employee record and one membership", three.every((x) => x.ok) && await count("select count(*)::int n from employees where auth_user_id = $1", [J1]) === 1 && await count("select count(*)::int n from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1", [J1]) === 1, JSON.stringify(three.map((x) => x.ok ? "ok" : x.code)));
const J2 = await user(`j2.${RUN}@c.test`); const race2 = await Promise.all([call(J2, "select hub_join($1) as w", [codeJ]), call(J2, "select hub_join($1) as w", [codeK])]);
check("one new account using the codes of TWO organisations at once: exactly one succeeds, the other is refused, and there is one employee record", race2.filter((x) => x.ok).length === 1 && race2.filter((x) => !x.ok && x.code === "42501").length === 1 && await count("select count(*)::int n from employees where auth_user_id = $1", [J2]) === 1 && await count("select count(*)::int n from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1", [J2]) === 1, JSON.stringify(race2.map((x) => x.ok ? "ok" : x.code)));
let consistent = true, joined = 0, refused = 0, rotated = 0;
for (let i = 0; i < 10; i++) {
  const Jr = await user(`jr${i}.${RUN}@c.test`); const cur = (await call(ownJ, "select hub_join_set($1, true) as c", [wsJ])).value.c;
  const [jr, rot] = await Promise.all([call(Jr, "select hub_join($1) as w", [cur]), call(ownJ, "select hub_join_set($1, true, true) as c", [wsJ])]);
  const emps = await count("select count(*)::int n from employees where auth_user_id = $1", [Jr]), mems = await count("select count(*)::int n from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1", [Jr]);
  if (!(emps === mems && (jr.ok ? mems === 1 : mems === 0 && jr.code === "42501") && rot.ok)) consistent = false; jr.ok ? joined++ : refused++; if (rot.ok && rot.value.c !== cur) rotated++;
  const late = await user(`jl${i}.${RUN}@c.test`); const old = await call(late, "select hub_join($1) as w", [cur]); if (old.ok) consistent = false;   // the old code never works after the reset
}
check(`a join racing a code reset (10 rounds: ${joined} joined, ${refused} refused): employee record and membership always agree (both or neither), and the old code never works afterwards`, consistent && rotated === 10, JSON.stringify({ joined, refused, rotated }));
const AD = await user(`ad.${RUN}@c.test`); const adInv = (await call(ownJ, "select ws_invite($1, $2, 'manager') as r", [wsJ, `ad.${RUN}@c.test`])).value.r; await call(AD, "select ws_invite_accept($1) as w", [adInv.token]);
const codeNow = (await call(ownJ, "select hub_join_set($1, true) as c", [wsJ])).value.c; const adm = await Promise.all([1, 2, 3].map(() => call(AD, "select hub_join($1) as w", [codeNow])));
check("an existing Admin using the class code three times at once stays an Admin with their monitoring flag untouched, with one membership", adm.every((x) => x.ok) && (await one("select m.role, m.monitoring_access from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1 and m.workspace_id = $2", [AD, wsJ])).role === "manager" && (await one("select m.monitoring_access from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1 and m.workspace_id = $2", [AD, wsJ])).monitoring_access === false && await count("select count(*)::int n from workspace_members m join employees e on e.id = m.employee_id where e.auth_user_id = $1", [AD]) === 1);
await root.end();
console.log(`\n${total - failed}/${total} concurrency checks passed`); process.exit(failed ? 1 : 0);
