// LOCAL stand-in for Supabase Auth (GoTrue), backed by auth.users in the LOCAL database. Used by the dev server only; never a deployment.
// Not GoTrue: it reproduces the request/response shapes the web app uses so the browser's Network tab shows the same kind of Auth traffic.
import crypto from "node:crypto";

const verifyPassword = (stored, pw) => {
  const [scheme, salt, hash] = String(stored || "").split("$"); if (scheme !== "scrypt" || !salt || !hash) return false;
  const d = crypto.scryptSync(pw, Buffer.from(salt, "hex"), 32), w = Buffer.from(hash, "hex"); return d.length === w.length && crypto.timingSafeEqual(d, w);
};
const sha = (t) => crypto.createHash("sha256").update(t).digest("hex");
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const CONFIRM_HOURS = Number(process.env.AUTH_CONFIRM_HOURS || 24), RESEND_SECONDS = Number(process.env.AUTH_RESEND_SECONDS || 60);
const hashPw = (pw) => { const salt = crypto.randomBytes(16); return `scrypt$${salt.toString("hex")}$${crypto.scryptSync(pw, salt, 32).toString("hex")}`; };
const SIGNUP_LIMIT = Number(process.env.AUTH_SIGNUP_LIMIT || 20);   // sign-ups per minute (a brake on abuse of the local endpoint; the test demo raises it)
const signups = [];   // timestamps of recent sign-ups
const fails = new Map();   // email -> [timestamps]; a small brake on password guessing
const tooMany = (email) => { const now = Date.now(), l = (fails.get(email) || []).filter((t) => now - t < 60_000); fails.set(email, l); return l.length >= 10; };

export function authRoutes({ withDb, makeJwt, makeRefresh, readRefresh, accessTtl = 3600, readBody, send, identity, origin }) {
  const session = (u) => ({ access_token: makeJwt(u.id, u.email), token_type: "bearer", refresh_token: makeRefresh(u.id, u.email), expires_in: accessTtl, expires_at: Math.floor(Date.now() / 1000) + accessTtl, user: { id: u.id, email: u.email } });
  const mail = (c, to, subject, body) => c.query("insert into auth.local_mail (to_email, subject, body) values ($1, $2, $3)", [to, subject, body]);
  const issue = async (c, id, email) => {   // new single-use confirmation token (only its hash is stored)
    const token = crypto.randomBytes(24).toString("hex");
    await c.query("update auth.users set confirmation_token_hash = $2, confirmation_sent_at = now() where id = $1", [id, sha(token)]);
    await mail(c, email, "Confirm your KeyRing account", `Open this link to confirm your address (valid ${CONFIRM_HOURS} hours, works once):\n${origin()}/#/confirm/${token}\n\nIf you did not sign up, ignore this message.`);
  };
  return async function (req, res, u) {
    const p = u.pathname, m = req.method;
    if (p === "/dev/mail" && m === "GET") {
      const to = (u.searchParams.get("to") || "").toLowerCase();
      const rows = await withDb((c) => c.query("select id, created_at, to_email, subject, body from auth.local_mail" + (to ? " where lower(to_email) = $1" : "") + " order by id desc limit 50", to ? [to] : []));
      send(res, 200, rows.rows); return true;
    }
    if (p === "/auth/v1/user" && m === "GET") { const c = identity(req); if (!c) { send(res, 401, { code: 401, error_code: "bad_jwt", msg: "invalid JWT" }); return true; } send(res, 200, { id: c.sub, email: c.email }); return true; }
    if (p === "/auth/v1/token" && m === "POST" && u.searchParams.get("grant_type") === "refresh_token") {
      const b = await readBody(req); const c = readRefresh(b.refresh_token);
      const { rows } = c ? await withDb((cl) => cl.query("select id, email, email_confirmed_at from auth.users where id = $1", [c.sub])) : { rows: [] };
      if (!rows.length || !rows[0].email_confirmed_at) { send(res, 400, { code: 400, error_code: "refresh_token_not_found", msg: "Invalid Refresh Token: Refresh Token Not Found" }); return true; }
      send(res, 200, session(rows[0])); return true;
    }
    if (p === "/auth/v1/logout" && m === "POST") { res.writeHead(204, { "Cache-Control": "no-store" }); res.end(); return true; }
    if (p === "/auth/v1/token" && m === "POST" && u.searchParams.get("grant_type") === "password") {
      const b = await readBody(req); const email = String(b.email || "").trim().toLowerCase();
      if (tooMany(email)) { send(res, 429, { code: 429, error_code: "over_request_rate_limit", msg: "Too many attempts. Try again in a minute." }); return true; }
      const { rows } = await withDb((c) => c.query("select id, email, encrypted_password, email_confirmed_at from auth.users where lower(email) = $1", [email]));
      const rec = rows[0];
      if (!rec || !verifyPassword(rec.encrypted_password, String(b.password || ""))) { fails.get(email)?.push(Date.now()) ?? fails.set(email, [Date.now()]); send(res, 400, { code: 400, error_code: "invalid_credentials", msg: "Invalid login credentials" }); return true; }
      if (!rec.email_confirmed_at) { send(res, 400, { code: 400, error_code: "email_not_confirmed", msg: "Email not confirmed" }); return true; }
      send(res, 200, session(rec)); return true;
    }
    if (p === "/auth/v1/signup" && m === "POST") {
      const b = await readBody(req); const email = String(b.email || "").trim().toLowerCase(), password = String(b.password || "");
      if (!EMAIL.test(email) || email.length > 254) { send(res, 422, { code: 422, error_code: "validation_failed", msg: "Unable to validate email address: invalid format" }); return true; }
      if (password.length < 8 || password.length > 72) { send(res, 422, { code: 422, error_code: "weak_password", msg: "Password should be at least 8 characters." }); return true; }
      const now = Date.now(); while (signups.length && now - signups[0] > 60_000) signups.shift();
      if (signups.length >= SIGNUP_LIMIT) { send(res, 429, { code: 429, error_code: "over_email_send_rate_limit", msg: "Too many sign-ups. Try again in a minute." }); return true; }
      signups.push(now);
      const out = await withDb(async (c) => {
        await c.query("begin");
        try {
          const ex = await c.query("select id from auth.users where lower(email) = $1", [email]);
          let id;
          if (ex.rows.length) { id = ex.rows[0].id; await mail(c, email, "Someone tried to sign up with your address", "An account with this address already exists. If this was you, sign in instead; otherwise ignore this message."); }
          else { id = (await c.query("insert into auth.users (email, encrypted_password) values ($1, $2) returning id", [email, hashPw(password)])).rows[0].id; await issue(c, id, email); }
          await c.query("commit"); return { id };
        } catch (e) { await c.query("rollback"); throw e; }
      });
      // The same shape for a new and for an existing address: the response never says which (no account enumeration).
      send(res, 200, { id: out.id, email, confirmation_sent_at: new Date().toISOString() }); return true;
    }
    if (p === "/auth/v1/verify" && m === "POST") {
      const b = await readBody(req); const token = String(b.token || "");
      const bad = () => send(res, 403, { code: 403, error_code: "otp_expired", msg: "Email link is invalid or has expired" });
      if (b.type !== "signup" || !/^[0-9a-f]{48}$/.test(token)) { bad(); return true; }
      const user = await withDb(async (c) => {
        await c.query("begin");
        try {
          const r = await c.query("select id, email, confirmation_sent_at from auth.users where confirmation_token_hash = $1 and email_confirmed_at is null for update", [sha(token)]);
          if (!r.rows.length || Date.now() - new Date(r.rows[0].confirmation_sent_at).getTime() > CONFIRM_HOURS * 3600_000) { await c.query("rollback"); return null; }
          await c.query("update auth.users set email_confirmed_at = now(), confirmation_token_hash = null where id = $1", [r.rows[0].id]);
          await c.query("commit"); return r.rows[0];
        } catch (e) { await c.query("rollback"); throw e; }
      });
      if (!user) { bad(); return true; }
      send(res, 200, session(user)); return true;
    }
    if (p === "/auth/v1/resend" && m === "POST") {
      const b = await readBody(req); const email = String(b.email || "").trim().toLowerCase();
      const wait = await withDb(async (c) => {
        const r = await c.query("select id, confirmation_sent_at from auth.users where lower(email) = $1 and email_confirmed_at is null", [email]);
        if (!r.rows.length) return 0;                               // unknown or already confirmed: same answer, nothing sent
        const age = (Date.now() - new Date(r.rows[0].confirmation_sent_at || 0).getTime()) / 1000;
        if (age < RESEND_SECONDS) return Math.ceil(RESEND_SECONDS - age);
        await issue(c, r.rows[0].id, email); return 0;
      });
      if (wait) send(res, 429, { code: 429, error_code: "over_email_send_rate_limit", msg: `For security purposes, you can only request this after ${wait} seconds.` }); else send(res, 200, {});
      return true;
    }
    return false;
  };
}
