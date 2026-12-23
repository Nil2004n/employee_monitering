#!/usr/bin/env python3
"""Single source of truth for the web app's Content-Security-Policy and its two build configurations.

  demo         self-contained: connect-src 'self' only (the local demo gateway serves the app and the API from one origin)
  hosted-test  connect-src 'self' plus ONE exact origin, the reviewed Supabase project origin, and a PUBLISHABLE key only

The same policy string is written into the page's meta tag AND sent as the HTTP header (the header adds frame-ancestors, which a
meta tag cannot carry), so the two can never intersect into something stricter than intended. Everything except connect-src is
identical in both modes. Nothing here contacts any server.

  render.py --mode demo|hosted-test --out DIR [--publishable-key KEY]
"""
import argparse, base64, json, os, re, shutil, sys

REVIEWED_ORIGIN = "https://peicgddznzeumuftieok.supabase.co"      # the one reviewed project origin; nothing else is accepted
WEB = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
FILES = ["index.html", "app.js", "api.js", "ui.js", "time.js", "charts.js", "telemetry.js", "evidence.js", "tasks.js", "profile.js", "admin.js", "team.js", "live.js", "minutes.js", "shell.js", "account.js", "search.js", "notifications.js", "messages.js", "dashboard.js", "style.css"]            # config.js is generated per mode
PLACEHOLDER = "__CSP__"

# Directive order and values. connect-src is the only one that differs between modes.
UNRELATED = [("default-src", "'none'"), ("script-src", "'self'"), ("style-src", "'self'")]
TAIL = [("img-src", "'self' data:"), ("base-uri", "'none'"), ("form-action", "'none'")]
HEADER_ONLY = [("frame-ancestors", "'none'")]

def connect_src(mode):
    if mode == "demo": return "'self'"
    if mode == "hosted-test": return "'self' " + REVIEWED_ORIGIN
    raise ValueError("mode must be demo or hosted-test")

def csp(mode, header=False):
    parts = UNRELATED + [("connect-src", connect_src(mode))] + TAIL + (HEADER_ONLY if header else [])
    return "; ".join(f"{k} {v}" for k, v in parts)

def parse(policy):
    return {d.split()[0]: " ".join(d.split()[1:]) for d in policy.split(";") if d.strip()}

def check_origin(origin):
    if origin != REVIEWED_ORIGIN:
        raise ValueError(f"only the reviewed project origin {REVIEWED_ORIGIN} is accepted (got {origin!r})")
    return origin

def check_publishable_key(key):
    """Accept only a publishable key: sb_publishable_..., or a legacy anon JWT whose role is exactly 'anon'."""
    if not isinstance(key, str) or not key or key != key.strip():
        raise ValueError("no publishable key given")
    if key.startswith("sb_publishable_") and re.fullmatch(r"sb_publishable_[A-Za-z0-9_-]{16,}", key):
        return key
    if key.count(".") == 2:
        try:
            body = key.split(".")[1]; claims = json.loads(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)))
        except Exception:
            raise ValueError("not a valid key")
        if claims.get("role") == "anon":
            return key
        raise ValueError(f"a JWT with role {claims.get('role')!r} is not a publishable key")
    raise ValueError("not a publishable key (expected sb_publishable_..., never a secret or service-role key)")

def config_js(mode, key=None):
    if mode == "demo":
        return ("// Demo configuration (generated): the local gateway serves the app and the API from one origin.\n"
                "export const config = {\n  apiUrl: window.location.origin,\n  anonKey: \"local-demo-publishable-key\",\n"
                "  demoNotice: \"Local demo with synthetic data. Nothing here is connected to a live project.\",\n  features: { screenshots: true, localMail: true },   // the local demo shows synthetic images from the local Storage emulation and the local mail outbox\n};\n")
    key = check_publishable_key(key)
    return ("// Hosted-test configuration (generated). Publishable key only; a service-role key must never appear here.\n"
            f"export const config = {{\n  apiUrl: {json.dumps(check_origin(REVIEWED_ORIGIN))},\n  anonKey: {json.dumps(key)},\n"
            "  demoNotice: \"Connected to the hosted Supabase project: accounts are real and confirmation emails are really sent.\",\n  features: { screenshots: true, localMail: false },   // the screenshot viewer is ON (approved by the owner 2026-12-05): images are fetched with the viewer's own sign-in and shown only if the database allows it; there is no local mail outbox\n};\n")

def render_index(mode):
    src = open(os.path.join(WEB, "index.html"), encoding="utf-8").read()
    if PLACEHOLDER not in src: raise RuntimeError("index.html lost its CSP placeholder")
    return src.replace(PLACEHOLDER, csp(mode, header=False))

def render_file(name, mode, key=None):
    """Bytes of one served file for a mode (used by the demo gateway so the demo is rendered, never raw)."""
    if name == "index.html": return render_index(mode).encode()
    if name == "config.js": return config_js(mode, key).encode()
    return open(os.path.join(WEB, name), "rb").read()

def build(mode, out, key=None):
    """Render everything in memory first (so a refused key or origin leaves nothing behind), then write."""
    if os.path.exists(out) and os.listdir(out): raise RuntimeError(f"{out} is not empty")
    files = {name: render_file(name, mode, key) for name in FILES + ["config.js"]}
    files["csp-header.txt"] = csp(mode, header=True).encode()
    files["build.json"] = json.dumps({"mode": mode, "connect-src": connect_src(mode), "meta-csp": csp(mode),
                                      "header-csp": csp(mode, header=True)}, indent=1).encode()
    os.makedirs(out, exist_ok=True)
    for name, data in files.items():
        with open(os.path.join(out, name), "wb") as f: f.write(data)
    return out

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--mode", required=True, choices=["demo", "hosted-test"])
    ap.add_argument("--out", required=True); ap.add_argument("--publishable-key", default=os.environ.get("HUB_PUBLISHABLE_KEY"))
    a = ap.parse_args()
    try: build(a.mode, a.out, a.publishable_key)
    except (ValueError, RuntimeError) as e: print("refused:", e, file=sys.stderr); sys.exit(2)
    print(f"built {a.mode} into {a.out}\nmeta   : {csp(a.mode)}\nheader : {csp(a.mode, header=True)}")

if __name__ == "__main__":
    main()
