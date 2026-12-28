#!/usr/bin/env python3
"""Serves a directory built by render.py on 127.0.0.1 with the Content-Security-Policy HTTP header from csp-header.txt.
Static files only: no API, no proxy, no network access. For local checks of the served configuration; never a deployment."""
import argparse, os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
TYPES = {".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".woff2": "font/woff2"}
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        name = {"/": "index.html"}.get(self.path.split("?")[0], self.path.split("?")[0].lstrip("/"))
        path = os.path.join(self.server.root, name)
        if name not in {"index.html", "app.js", "api.js", "ui.js", "time.js", "charts.js", "telemetry.js", "evidence.js", "tasks.js", "profile.js", "admin.js", "team.js", "live.js", "minutes.js", "shell.js", "account.js", "search.js", "notifications.js", "messages.js", "dashboard.js", "kit.js", "taskdata.js", "filters.js", "tasktable.js", "taskforms.js", "dashpage.js", "taskspage.js", "activitypage.js", "config.js", "inter-latin.woff2", "style.css"} or not os.path.isfile(path):
            self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        data = open(path, "rb").read()
        self.send_response(200); self.send_header("Content-Type", TYPES[os.path.splitext(name)[1]]); self.send_header("Content-Length", str(len(data)))
        self.send_header("Content-Security-Policy", open(os.path.join(self.server.root, "csp-header.txt")).read().strip())
        self.send_header("X-Content-Type-Options", "nosniff"); self.send_header("Referrer-Policy", "no-referrer"); self.send_header("Cache-Control", "no-store")
        self.end_headers(); self.wfile.write(data)
ap = argparse.ArgumentParser(); ap.add_argument("--dir", required=True); ap.add_argument("--port", type=int, required=True); a = ap.parse_args()
srv = ThreadingHTTPServer(("127.0.0.1", a.port), H); srv.root = os.path.abspath(a.dir); srv.serve_forever()
