// LOCAL stand-in for Supabase Auth (GoTrue), backed by auth.users in the LOCAL database. Used by the dev server only; never a deployment.
// Not GoTrue: it reproduces the request/response shapes the web app uses so the browser's Network tab shows the same kind of Auth traffic.
import crypto from "node:crypto";

const verifyPassword = (stored, pw) => {
  const [scheme, salt, hash] = String(stored || "").split("$"); if (scheme !== "scrypt" || !salt || !hash) return false;
  const d = crypto.scryptSync(pw, Buffer.from(salt, "hex"), 32), w = Buffer.from(hash, "hex"); return d.length === w.length && crypto.timingSafeEqual(d, w);
};
const fails = new Map();   // email -> [timestamps]; a small brake on password guessing
const tooMany = (email) => { const now = Date.now(), l = (fails.get(email) || []).filter((t) => now - t < 60_000); fails.set(email, l); return l.length >= 10; };

export function authRoutes({ withDb, makeJwt, readBody, send, identity }) {
  return async function (req, res, u) {
    const p = u.pathname, m = req.method;
    if (p === "/dev/mail" && m === "GET") {
      const to = (u.searchParams.get("to") || "").toLowerCase();
      const rows = await withDb((c) => c.query("select id, created_at, to_email, subject, body from auth.local_mail" + (to ? " where lower(to_email) = $1" : "") + " order by id desc limit 50", to ? [to] : []));
      send(res, 200, rows.rows); return true;
    }
    if (p === "/auth/v1/token" && m === "POST" && u.searchParams.get("grant_type") === "password") {
      const b = await readBody(req); const email = String(b.email || "").trim().toLowerCase();
      if (tooMany(email)) { send(res, 429, { code: 429, error_code: "over_request_rate_limit", msg: "Too many attempts. Try again in a minute." }); return true; }
      const { rows } = await withDb((c) => c.query("select id, email, encrypted_password, email_confirmed_at from auth.users where lower(email) = $1", [email]));
      const rec = rows[0];
      if (!rec || !verifyPassword(rec.encrypted_password, String(b.password || ""))) { fails.get(email)?.push(Date.now()) ?? fails.set(email, [Date.now()]); send(res, 400, { code: 400, error_code: "invalid_credentials", msg: "Invalid login credentials" }); return true; }
      if (!rec.email_confirmed_at) { send(res, 400, { code: 400, error_code: "email_not_confirmed", msg: "Email not confirmed" }); return true; }
      send(res, 200, { access_token: makeJwt(rec.id, rec.email), token_type: "bearer", refresh_token: crypto.randomBytes(12).toString("base64url"), expires_in: 3600, user: { id: rec.id, email: rec.email } }); return true;
    }
    return false;
  };
}
