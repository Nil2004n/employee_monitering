// A minimal ordinary client for the hosted Auth and PostgREST paths, used by the direct-API checks of the harness. It signs in as a
// synthetic user with that user's own password, then uses only that user's token and the publishable key. Every request is audited first.
// `base` is the real project origin (hosted run) or a loopback mock gateway (rehearsal); the audit always sees the pinned origin.
import { Refusal } from "./hosted_config.mjs";

export class Client {
  constructor({ audit, origin, base, key, who }) { this.audit = audit; this.origin = origin; this.base = base; this.key = key; this.who = who; this.token = null; }
  async send(method, path, { body, expectDenied = false, label = "" } = {}) {
    const headers = { apikey: this.key, "Content-Type": "application/json", Authorization: `Bearer ${this.token || this.key}` };
    const h = this.audit.request({ channel: "api", method, url: this.origin + path, headers, expectDenied, who: this.who, label });
    let res;
    try { res = await fetch(this.base + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) }); }
    catch (e) { throw new Refusal(`the service is not reachable (${method} ${path.split("?")[0]})`); }
    const text = await res.text(); let data = null; try { data = text ? JSON.parse(text) : null; } catch { data = text; }
    this.audit.outcome(h, res.status, data);
    return { status: res.status, body: data };
  }
  async signIn(email, password) {
    const r = await this.send("POST", "/auth/v1/token?grant_type=password", { body: { email, password }, label: "sign-in" });
    if (r.status !== 200 || !r.body || !r.body.access_token) throw new Refusal(`${this.who}: sign-in was refused (HTTP ${r.status})`);
    this.token = r.body.access_token; return this;
  }
  rpc(fn, args = {}, opts) { return this.send("POST", `/rest/v1/rpc/${fn}`, { body: args, ...opts }); }
  get(table, query = "") { return this.send("GET", `/rest/v1/${table}${query ? "?" + query : ""}`); }
  write(method, table, query, body, opts) { return this.send(method, `/rest/v1/${table}${query ? "?" + query : ""}`, { body, ...opts }); }
  tamper() { const c = new Client(this); c.token = this.token.slice(0, -3) + (this.token.endsWith("AAA") ? "BBB" : "AAA"); return c; }
}
