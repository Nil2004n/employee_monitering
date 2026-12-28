#!/usr/bin/env python3
"""Unit checks of the generated Content-Security-Policy and build configurations (dev/render.py). No network, no browser."""
import json, os, sys, tempfile, unittest, base64
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "dev"))
import render

KEY = "sb_publishable_LOCALCHECKPLACEHOLDER0"   # a placeholder, not a real key
def jwt(role): 
    b = lambda d: base64.urlsafe_b64encode(json.dumps(d).encode()).rstrip(b"=").decode()
    return f"{b({'alg':'HS256'})}.{b({'role': role, 'ref': 'x'})}.sig"

class Csp(unittest.TestCase):
    def test_demo_is_self_contained(self):
        self.assertEqual(render.parse(render.csp("demo"))["connect-src"], "'self'")
    def test_hosted_test_allows_only_self_and_the_reviewed_origin(self):
        v = render.parse(render.csp("hosted-test"))["connect-src"].split()
        self.assertEqual(v, ["'self'", "https://peicgddznzeumuftieok.supabase.co"])
        self.assertNotIn("*", render.csp("hosted-test")); self.assertNotIn("http:", render.csp("hosted-test"))
    def test_every_other_directive_is_identical_in_both_modes_and_nothing_is_weakened(self):
        d, h = render.parse(render.csp("demo")), render.parse(render.csp("hosted-test"))
        self.assertEqual({k: v for k, v in d.items() if k != "connect-src"}, {k: v for k, v in h.items() if k != "connect-src"})
        want = {"default-src": "'none'", "script-src": "'self'", "style-src": "'self'", "img-src": "'self' data:", "font-src": "'self'", "base-uri": "'none'", "form-action": "'none'"}
        for k, v in want.items(): self.assertEqual(h[k], v, k)
        tokens = (render.csp("hosted-test", True) + " " + render.csp("demo", True)).replace(";", " ").split()
        for bad in ("'unsafe-inline'", "'unsafe-eval'", "*", "https:", "http:", "ws:", "wss:", "blob:", "filesystem:"):
            self.assertNotIn(bad, tokens, bad)
    def test_header_adds_only_frame_ancestors(self):
        m, h = render.parse(render.csp("hosted-test")), render.parse(render.csp("hosted-test", header=True))
        self.assertEqual({k: v for k, v in h.items() if k not in m}, {"frame-ancestors": "'none'"}); self.assertEqual({k: h[k] for k in m}, m)
    def test_only_the_exact_reviewed_origin_is_accepted(self):
        render.check_origin(render.REVIEWED_ORIGIN)
        for bad in ("https://other.supabase.co", "http://peicgddznzeumuftieok.supabase.co", render.REVIEWED_ORIGIN + "/", render.REVIEWED_ORIGIN + ".evil.test",
                    "https://*.supabase.co", "https://peicgddznzeumuftieok.supabase.co:8443", ""):
            with self.assertRaises(ValueError, msg=bad): render.check_origin(bad)
    def test_only_a_publishable_key_is_accepted(self):
        for ok in (KEY, jwt("anon")): self.assertEqual(render.check_publishable_key(ok), ok)
        for bad in ("sb_secret_abcdefghijklmnopqrstuvwxyz", jwt("service_role"), jwt("authenticated"), "", None, " " + KEY, "sb_publishable_short", "plain-text", "a.b.c"):
            with self.assertRaises(ValueError, msg=str(bad)): render.check_publishable_key(bad)
    def test_build_writes_the_same_policy_to_meta_and_header_file(self):
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "b"); render.build("hosted-test", out, KEY)
            idx = open(os.path.join(out, "index.html")).read()
            self.assertNotIn(render.PLACEHOLDER, idx); self.assertIn(f'content="{render.csp("hosted-test")}"', idx)
            self.assertEqual(open(os.path.join(out, "csp-header.txt")).read(), render.csp("hosted-test", True))
            cfg = open(os.path.join(out, "config.js")).read()
            self.assertIn(render.REVIEWED_ORIGIN, cfg); self.assertIn(KEY, cfg); self.assertNotIn("service_role", cfg)
    def test_build_refuses_a_secret_key_and_a_dirty_directory(self):
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaises(ValueError): render.build("hosted-test", os.path.join(d, "x"), "sb_secret_abcdefghijklmnopqrstuvwxyz")
            self.assertFalse(os.path.exists(os.path.join(d, "x", "config.js")))
            open(os.path.join(d, "f"), "w").write("x")
            with self.assertRaises(RuntimeError): render.build("demo", d)
    def test_the_screenshot_viewer_is_enabled_only_in_the_local_demo(self):
        self.assertIn("screenshots: true", render.config_js("demo")); self.assertIn("screenshots: true", render.config_js("hosted-test", KEY))
    def test_the_source_index_has_no_hard_coded_policy(self):
        src = open(os.path.join(os.path.dirname(__file__), "..", "index.html")).read()
        self.assertEqual(src.count("Content-Security-Policy"), 1); self.assertIn(f'content="{render.PLACEHOLDER}"', src); self.assertNotIn("connect-src", src)
    def test_the_app_sources_contain_no_key_or_foreign_origin(self):
        for n in ("app.js", "api.js", "config.js", "index.html"):
            t = open(os.path.join(os.path.dirname(__file__), "..", n)).read()
            self.assertNotIn("supabase.co", t, n); self.assertNotIn("sb_publishable_", t, n); self.assertNotIn("service_role", t, n)

if __name__ == "__main__":
    unittest.main(verbosity=2)
