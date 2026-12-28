#!/usr/bin/env python3
"""LOCAL DEMO GATEWAY (development only; never deploy, never point at a real project).

The hosted project exposes GoTrue (sign-in) and PostgREST (table and rpc access). Neither is installed here, so this
gateway offers the small subset of that surface the hub uses, against a LOCAL throwaway PostgreSQL:
  POST /auth/v1/token?grant_type=password   password sign-in against synthetic local users, returns an HS256 JWT
  POST /rest/v1/rpc/<function>              calls one of the hub functions
  GET|POST|PATCH|DELETE /rest/v1/<table>    eq-filter table access to a short allow-list
It contains NO authorization logic. Every database call runs inside a transaction as the role the token names
(authenticated, or anon without a valid token) with request.jwt.sub set, exactly what PostgREST does, so row-level
security, grants and function privileges decide. What it does NOT prove: PostgREST or GoTrue behaviour themselves.
"""
import argparse, base64, hashlib, hmac, json, os, re, sys, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import psycopg
from psycopg import sql
from psycopg.types.json import Jsonb
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import render

RPCS = {"profile_get", "profile_update", "profile_names", "search_all", "notif_list", "notif_unread_count", "notif_mark_read", "notif_mark_all_read", "msg_start", "msg_conversations", "msg_thread", "msg_send", "msg_mark_read", "msg_unread_count", "dash_overview", "task_list_all", "people_all", "hub_my_workspaces", "hub_people", "hub_join", "hub_join_set", "hub_join_info", "hub_set_role", "hub_remove_member", "hub_list_announcements", "hub_post_announcement",
        "hub_update_announcement", "hub_delete_announcement",
        "mon_workspace_context", "mon_live_board", "mon_minutes", "mon_sessions", "mon_session_detail", "mon_timesheet",
        "mon_telemetry", "mon_observations", "mon_probe_summary", "mon_devices",
        "mon_screenshots", "mon_screenshot_ref", "mon_findings", "mon_activity", "mon_rating",
        "task_create", "task_submit", "task_review", "task_list", "task_detail",
        "portfolio_status", "portfolio_save", "portfolio_mine", "portfolio_publish", "portfolio_unpublish", "public_portfolio_list", "public_portfolio_entry", "profile_history"}
TABLES = {"announcements", "workspaces", "workspace_members", "employees", "work_sessions", "session_events", "telemetry_samples", "devices", "observations", "screenshots", "analysis_windows", "analysis_findings", "activity_windows", "activity_ratings", "tasks", "task_submissions", "task_reviews", "portfolio_entries", "portfolio_settings", "workspace_join_codes"}
STORAGE = "/storage/v1/object/authenticated/evidence/"
OBJ = re.compile(r"[0-9a-f-]{36}/[0-9a-f-]{36}/[0-9a-f-]{36}\.png")
EMBED = re.compile(r"^workspace:workspaces\(id,code,name,tenant_id\)$")   # the agent's one embedded read (PostgREST resource embedding)
IDENT = re.compile(r"^[a-z_][a-z0-9_]{0,40}$")
WEB = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
STATIC = {"/": "index.html", "/index.html": "index.html", "/app.js": "app.js", "/api.js": "api.js", "/ui.js": "ui.js", "/time.js": "time.js", "/charts.js": "charts.js", "/telemetry.js": "telemetry.js", "/evidence.js": "evidence.js", "/tasks.js": "tasks.js", "/profile.js": "profile.js", "/admin.js": "admin.js", "/team.js": "team.js", "/live.js": "live.js", "/minutes.js": "minutes.js", "/shell.js": "shell.js", "/account.js": "account.js", "/search.js": "search.js", "/notifications.js": "notifications.js", "/messages.js": "messages.js", "/dashboard.js": "dashboard.js", "/inter-latin.woff2": "inter-latin.woff2", "/kit.js": "kit.js", "/taskdata.js": "taskdata.js", "/filters.js": "filters.js", "/tasktable.js": "tasktable.js", "/taskforms.js": "taskforms.js", "/dashpage.js": "dashpage.js", "/taskspage.js": "taskspage.js", "/activitypage.js": "activitypage.js",
          "/config.js": "config.js", "/style.css": "style.css"}
TYPES = {".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".woff2": "font/woff2"}
CSP = render.csp("demo", header=True)

def b64u(b): return base64.urlsafe_b64encode(b).rstrip(b"=").decode()
def b64d(s): return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))

def make_jwt(secret, sub, email, ttl=3600):
    h = b64u(json.dumps({"alg": "HS256", "typ": "JWT"}).encode())
    p = b64u(json.dumps({"sub": sub, "email": email, "role": "authenticated", "aud": "authenticated",
                         "iat": int(time.time()), "exp": int(time.time()) + ttl}).encode())
    sig = b64u(hmac.new(secret, f"{h}.{p}".encode(), hashlib.sha256).digest())
    return f"{h}.{p}.{sig}"

def read_jwt(secret, token):
    try:
        h, p, s = token.split(".")
        want = b64u(hmac.new(secret, f"{h}.{p}".encode(), hashlib.sha256).digest())
        if not hmac.compare_digest(want, s): return None
        claims = json.loads(b64d(p))
        return claims if claims.get("exp", 0) > time.time() and claims.get("role") == "authenticated" else None
    except Exception:
        return None

def check_password(rec, password):
    d = hashlib.pbkdf2_hmac("sha256", password.encode(), bytes.fromhex(rec["salt"]), 100_000)
    return hmac.compare_digest(d.hex(), rec["hash"])

class Handler(BaseHTTPRequestHandler):
    server_version = "keyring-hub-demo"
    def log_message(self, *a): pass

    def send(self, code, body, ctype="application/json", extra=None):
        data = body if isinstance(body, bytes) else json.dumps(body, default=str).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store"); self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer"); self.send_header("Content-Security-Policy", CSP)
        self.end_headers(); self.wfile.write(data)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}") if n else {}

    def identity(self):
        a = self.headers.get("Authorization", "")
        claims = read_jwt(self.server.secret, a[7:]) if a.startswith("Bearer ") else None
        return claims   # None = anon (the publishable key alone is not a user)

    def run(self, fn):
        """Run fn(cursor) inside one transaction as the caller's role; map database errors like PostgREST."""
        claims = self.identity()
        try:
            with psycopg.connect(self.server.dsn, autocommit=False) as conn:
                with conn.cursor() as cur:
                    cur.execute(sql.SQL("set local role {}").format(sql.Identifier("authenticated" if claims else "anon")))
                    cur.execute("select set_config('request.jwt.sub', %s, true), set_config('request.jwt.claims', %s, true)",
                                (claims["sub"] if claims else "", json.dumps(claims or {})))
                    out = fn(cur)
                conn.commit()
            return 200, out
        except psycopg.Error as e:
            code = getattr(e, "sqlstate", None) or ""
            msg = (getattr(e.diag, "message_primary", None) or str(e))
            status = 400
            if code == "42501": status = 401 if not claims else 403
            elif code in ("23505", "40001", "55000"): status = 409
            return status, {"code": code, "message": msg}

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if u.path in STATIC:
            name = STATIC[u.path]
            return self.send(200, render.render_file(name, "demo"), TYPES[os.path.splitext(name)[1]])
        if u.path.startswith("/rest/v1/"): return self.table("GET", u)
        if u.path.startswith(STORAGE): return self.object(u.path[len(STORAGE):])
        self.send(404, {"message": "not found"})

    def object(self, name):
        """Local emulation of Storage's authenticated GET: the caller's row-level security on storage.objects decides, exactly as Storage does.
        This gateway holds no rule of its own; a name the caller cannot see answers 404, as Storage does. Bytes come from a local demo directory."""
        if not self.server.objects or not OBJ.fullmatch(name): return self.send(404, {"message": "Object not found"})
        s, rows = self.run(lambda cur: (cur.execute("select 1 from storage.objects where bucket_id = 'evidence' and name = %s", (name,)), cur.fetchall())[1])
        if s != 200 or not rows: return self.send(404 if s == 200 else s, {"message": "Object not found"})
        path = os.path.realpath(os.path.join(self.server.objects, name))
        if not path.startswith(os.path.realpath(self.server.objects) + os.sep) or not os.path.isfile(path): return self.send(404, {"message": "Object not found"})
        self.send(200, open(path, "rb").read(), "image/png")

    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        if u.path == "/auth/v1/token" and "grant_type=password" in (u.query or ""):
            b = self.body(); rec = self.server.users.get(str(b.get("email", "")).lower())
            if not rec or not check_password(rec, str(b.get("password", ""))):
                return self.send(400, {"error_code": "invalid_credentials", "msg": "Invalid login credentials"})
            return self.send(200, {"access_token": make_jwt(self.server.secret, rec["id"], rec["email"]), "token_type": "bearer",
                                   "refresh_token": b64u(os.urandom(12)), "expires_in": 3600, "user": {"id": rec["id"], "email": rec["email"]}})
        if u.path.startswith("/rest/v1/rpc/"):
            fn = u.path.rsplit("/", 1)[1]
            if fn not in RPCS: return self.send(404, {"message": "no such function"})
            args = self.body()
            if not isinstance(args, dict) or not all(IDENT.match(k) for k in args): return self.send(400, {"message": "bad arguments"})
            def call(cur):
                named = sql.SQL(", ").join(sql.SQL("{} => ").format(sql.Identifier(k)) + sql.Placeholder() for k in args)
                cur.execute(sql.SQL("select * from public.{}({})").format(sql.Identifier(fn), named), [Jsonb(v) if isinstance(v, (dict, list)) else v for v in args.values()])
                rows = cur.fetchall(); cols = [c.name for c in cur.description]
                if len(cols) == 1 and cols[0] == fn: return rows[0][0] if rows and rows[0][0] != "" else None
                return [dict(zip(cols, r)) for r in rows]
            s, out = self.run(call); return self.send(s, out)
        if u.path.startswith("/rest/v1/"): return self.table("POST", u)
        self.send(404, {"message": "not found"})

    def do_PATCH(self): self.table("PATCH", urllib.parse.urlparse(self.path))
    def do_DELETE(self): self.table("DELETE", urllib.parse.urlparse(self.path))

    def table(self, method, u):
        name = u.path[len("/rest/v1/"):]
        if name not in TABLES: return self.send(404, {"message": "no such table"})
        q = urllib.parse.parse_qs(u.query)
        conds, params = [], []
        for k, vs in q.items():
            if k in ("select", "order"): continue
            if not IDENT.match(k) or not vs[0].startswith("eq."): return self.send(400, {"message": "only eq filters"})
            conds.append(sql.SQL("{} = {}").format(sql.Identifier(k), sql.Placeholder())); params.append(vs[0][3:])
        where = sql.SQL(" where ") + sql.SQL(" and ").join(conds) if conds else sql.SQL("")
        tbl = sql.Identifier("public", name)
        def rowsof(cur): return [dict(zip([c.name for c in cur.description], r)) for r in cur.fetchall()]
        if method == "GET" and name == "workspace_members" and EMBED.match(q.get("select", [""])[0]):
            # the agent's membership read: workspace_members with the embedded workspace, both under the caller's row-level security
            mconds = sql.SQL(" and ").join(sql.SQL("{} = {}").format(sql.Identifier("m", k), sql.Placeholder()) for k in q if k not in ("select", "order"))
            stmt = sql.SQL("select jsonb_build_object('workspace', jsonb_build_object('id', w.id, 'code', w.code, 'name', w.name, 'tenant_id', w.tenant_id)) "
                           "from public.workspace_members m join public.workspaces w on w.id = m.workspace_id") + (sql.SQL(" where ") + mconds if q.keys() - {"select", "order"} else sql.SQL(""))
            s, out = self.run(lambda cur: (cur.execute(stmt, params), [r[0] for r in cur.fetchall()])[1])
        elif method == "GET":
            s, out = self.run(lambda cur: (cur.execute(sql.SQL("select * from {}{}").format(tbl, where), params), rowsof(cur))[1])
        else:
            b = self.body() if method != "DELETE" else {}
            if method == "POST":
                cols = list(b)
                if not cols or not all(IDENT.match(c) for c in cols): return self.send(400, {"message": "bad body"})
                stmt = sql.SQL("insert into {} ({}) values ({}) returning *").format(
                    tbl, sql.SQL(", ").join(map(sql.Identifier, cols)), sql.SQL(", ").join(sql.Placeholder() for _ in cols))
                s, out = self.run(lambda cur: (cur.execute(stmt, list(b.values())), rowsof(cur))[1])
            elif method == "PATCH":
                cols = list(b)
                if not cols or not all(IDENT.match(c) for c in cols): return self.send(400, {"message": "bad body"})
                stmt = sql.SQL("update {} set {}{} returning *").format(
                    tbl, sql.SQL(", ").join(sql.SQL("{} = {}").format(sql.Identifier(c), sql.Placeholder()) for c in cols), where)
                s, out = self.run(lambda cur: (cur.execute(stmt, list(b.values()) + params), rowsof(cur))[1])
            else:
                s, out = self.run(lambda cur: (cur.execute(sql.SQL("delete from {}{} returning *").format(tbl, where), params), rowsof(cur))[1])
        self.send(201 if (s == 200 and method == "POST") else s, out)

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--dsn", required=True); ap.add_argument("--users", required=True)
    ap.add_argument("--port", type=int, default=8787); ap.add_argument("--objects", default=None); a = ap.parse_args()
    srv = ThreadingHTTPServer(("127.0.0.1", a.port), Handler)
    srv.dsn = a.dsn; srv.secret = os.urandom(32); srv.objects = a.objects
    srv.users = {u["email"].lower(): u for u in json.load(open(a.users))}
    print(f"local demo gateway on http://127.0.0.1:{a.port} (synthetic users only)", flush=True)
    srv.serve_forever()

if __name__ == "__main__":
    main()
