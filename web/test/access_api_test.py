#!/usr/bin/env python3
"""HTTP-level access tests for the workspace hub, as ordinary signed-in identities (and anonymous), through the local demo
gateway against the local PostgreSQL. The gateway holds no authorization logic: every refusal below comes from the
database (RLS, grants, function checks). Needs web/dev/up.sh to be running. Synthetic data only."""
import base64, hmac, hashlib, json, os, sys, time, unittest, urllib.error, urllib.request

D = "/tmp/hub-demo"
PORT = open(f"{D}/port").read().strip()
BASE = f"http://127.0.0.1:{PORT}"
PW = json.load(open(f"{D}/passwords.json"))
DESIGN = "00000000-0000-4000-8000-0000000000b1"; SUPPORT = "00000000-0000-4000-8000-0000000000b2"; OTHER = "00000000-0000-4000-8000-0000000000b3"
A_WELCOME = "00000000-0000-4000-8000-0000000000e1"; A_SUPPORT = "00000000-0000-4000-8000-0000000000e3"; A_OTHER = "00000000-0000-4000-8000-0000000000e4"

def call(method, path, token=None, body=None):
    h = {"apikey": "local-demo-publishable-key", "Content-Type": "application/json"}
    if token: h["Authorization"] = "Bearer " + token
    req = urllib.request.Request(BASE + path, data=None if body is None else json.dumps(body).encode(), method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            t = r.read().decode(); return r.status, (json.loads(t) if t else None)
    except urllib.error.HTTPError as e:
        t = e.read().decode()
        try: return e.code, json.loads(t)
        except Exception: return e.code, t

def login(name):
    s, b = call("POST", "/auth/v1/token?grant_type=password", None, {"email": f"{name}@example.test", "password": PW[f"{name}@example.test"]})
    assert s == 200, (name, s); return b["access_token"]

def rpc(tok, fn, **a): return call("POST", "/rest/v1/rpc/" + fn, tok, a)
def snapshot(tok, ws=DESIGN): return rpc(tok, "hub_list_announcements", p_workspace=ws)[1]

class Hub(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
        cls.before = snapshot(cls.t["maya"])
    def denied(self, res, who=""):
        s, b = res; self.assertIn(s, (401, 403), f"{who}: expected refusal, got {s} {b}")
    def rows0(self, res, who=""):
        s, b = res; self.assertEqual((s, b), (200, []), f"{who}: expected an empty result, got {s} {b}")

    # ----- sign-in
    def test_01_wrong_password_and_unknown_user(self):
        self.assertEqual(call("POST", "/auth/v1/token?grant_type=password", None, {"email": "maya@example.test", "password": "nope"})[0], 400)
        self.assertEqual(call("POST", "/auth/v1/token?grant_type=password", None, {"email": "nobody@example.test", "password": "x"})[0], 400)
    def test_02_forged_and_expired_tokens_are_anonymous(self):
        def b(x): return base64.urlsafe_b64encode(x).rstrip(b"=").decode()
        for secret, exp in ((b"not-the-gateway-secret", 3600), (b"x", -10)):
            h = b(json.dumps({"alg": "HS256", "typ": "JWT"}).encode())
            p = b(json.dumps({"sub": "00000000-0000-4000-8000-0000000000d1", "role": "authenticated", "exp": int(time.time()) + exp}).encode())
            forged = f"{h}.{p}.{b(hmac.new(secret, f'{h}.{p}'.encode(), hashlib.sha256).digest())}"
            self.denied(rpc(forged, "hub_list_announcements", p_workspace=DESIGN), "forged JWT")
        t = self.t["maya"]; tampered = t[:-3] + ("AAA" if not t.endswith("AAA") else "BBB")
        self.denied(rpc(tampered, "hub_list_announcements", p_workspace=DESIGN), "tampered signature")

    # ----- anonymous
    def test_10_anonymous(self):
        for fn, a in (("hub_my_workspaces", {}), ("hub_people", {"p_workspace": DESIGN}), ("hub_list_announcements", {"p_workspace": DESIGN}),
                      ("hub_post_announcement", {"p_workspace": DESIGN, "p_title": "x", "p_body": "y"}),
                      ("hub_update_announcement", {"p_id": A_WELCOME, "p_title": "x", "p_body": "y"}), ("hub_delete_announcement", {"p_id": A_WELCOME})):
            self.denied(call("POST", "/rest/v1/rpc/" + fn, None, a), "anon " + fn)
        for tbl in ("announcements", "workspaces", "workspace_members", "employees"):
            self.denied(call("GET", f"/rest/v1/{tbl}", None), "anon select " + tbl)
        self.denied(call("POST", "/rest/v1/announcements", None, {"workspace_id": DESIGN, "title": "x", "body": "y", "author_employee_id": DESIGN}), "anon insert")
    def test_11_signed_in_without_an_employee_record(self):
        n = self.t["nina"]
        self.assertEqual(rpc(n, "hub_my_workspaces"), (200, []))
        for fn, a in (("hub_people", {"p_workspace": DESIGN}), ("hub_list_announcements", {"p_workspace": DESIGN}),
                      ("hub_post_announcement", {"p_workspace": DESIGN, "p_title": "x", "p_body": "y"})):
            self.denied(rpc(n, fn, **a), "nina " + fn)

    # ----- manager of Design
    def test_20_manager_manages_announcements_in_their_workspace(self):
        m = self.t["maya"]
        s, ws = rpc(m, "hub_my_workspaces"); self.assertEqual(s, 200)
        self.assertEqual({(w["name"], w["role"]) for w in ws}, {("Design Team", "manager"), ("Support Team", "employee")})
        s, ppl = rpc(m, "hub_people", p_workspace=DESIGN); self.assertEqual((s, len(ppl)), (200, 3))
        s, new_id = rpc(m, "hub_post_announcement", p_workspace=DESIGN, p_title="API test", p_body="posted by the manager")
        self.assertEqual(s, 200); self.assertRegex(new_id, r"^[0-9a-f-]{36}$")
        self.assertEqual(rpc(m, "hub_update_announcement", p_id=new_id, p_title="API test (edited)", p_body="v2")[0], 200)
        row = [a for a in snapshot(m) if a["id"] == new_id][0]
        self.assertEqual((row["title"], row["body"], row["author_email"], row["can_manage"]), ("API test (edited)", "v2", "maya@example.test", True))
        self.assertEqual(rpc(m, "hub_delete_announcement", p_id=new_id)[0], 200)
        self.assertFalse([a for a in snapshot(m) if a["id"] == new_id])
    def test_21_manager_is_only_an_employee_in_the_other_workspace(self):
        m = self.t["maya"]
        self.denied(rpc(m, "hub_post_announcement", p_workspace=SUPPORT, p_title="x", p_body="y"), "manager of Design posting in Support")
        self.denied(rpc(m, "hub_update_announcement", p_id=A_SUPPORT, p_title="pwn", p_body="pwn"))
        self.denied(rpc(m, "hub_delete_announcement", p_id=A_SUPPORT))
        self.assertEqual(rpc(m, "hub_list_announcements", p_workspace=SUPPORT)[0], 200)   # still reads as a member
    def test_22_manager_cannot_reach_another_tenant_by_id(self):
        m = self.t["maya"]
        for res in (rpc(m, "hub_list_announcements", p_workspace=OTHER), rpc(m, "hub_people", p_workspace=OTHER),
                    rpc(m, "hub_post_announcement", p_workspace=OTHER, p_title="x", p_body="y"),
                    rpc(m, "hub_update_announcement", p_id=A_OTHER, p_title="pwn", p_body="pwn"), rpc(m, "hub_delete_announcement", p_id=A_OTHER)):
            self.denied(res, "maya -> Other Co")
        self.rows0(call("GET", f"/rest/v1/announcements?id=eq.{A_OTHER}", m), "maya direct read")
        self.rows0(call("PATCH", f"/rest/v1/announcements?id=eq.{A_OTHER}", m, {"title": "pwn"}), "maya direct patch")
        self.rows0(call("DELETE", f"/rest/v1/announcements?id=eq.{A_OTHER}", m), "maya direct delete")
    def test_23_manager_cannot_move_or_re_attribute(self):
        m = self.t["maya"]
        self.denied(call("PATCH", f"/rest/v1/announcements?id=eq.{A_WELCOME}", m, {"workspace_id": SUPPORT}), "move to Support")
        self.denied(call("PATCH", f"/rest/v1/announcements?id=eq.{A_WELCOME}", m, {"workspace_id": OTHER}), "move to Other Co")
        self.denied(call("PATCH", f"/rest/v1/announcements?id=eq.{A_WELCOME}", m, {"author_employee_id": "00000000-0000-4000-8000-0000000000c2"}), "re-attribute")
        self.denied(call("POST", "/rest/v1/announcements", m, {"workspace_id": DESIGN, "title": "forged", "body": "x", "author_employee_id": "00000000-0000-4000-8000-0000000000c2"}), "forged author")
    def test_24_manager_has_no_client_path_to_roles(self):
        m = self.t["maya"]
        self.denied(call("PATCH", "/rest/v1/workspace_members?employee_id=eq.00000000-0000-4000-8000-0000000000c2", m, {"role": "manager"}), "grant role")
        self.denied(call("POST", "/rest/v1/workspace_members", m, {"workspace_id": DESIGN, "employee_id": "00000000-0000-4000-8000-0000000000c4", "role": "employee"}), "add member")
        self.denied(call("DELETE", "/rest/v1/workspace_members?employee_id=eq.00000000-0000-4000-8000-0000000000c2", m), "remove member")

    # ----- member (employee) of Design
    def test_30_member_reads_but_cannot_manage(self):
        e = self.t["eli"]
        s, feed = rpc(e, "hub_list_announcements", p_workspace=DESIGN); self.assertEqual(s, 200)
        self.assertEqual({a["id"] for a in feed}, {a["id"] for a in self.before}); self.assertFalse(any(a["can_manage"] for a in feed))
        self.denied(rpc(e, "hub_post_announcement", p_workspace=DESIGN, p_title="x", p_body="y"), "member post")
        self.denied(rpc(e, "hub_update_announcement", p_id=A_WELCOME, p_title="pwn", p_body="pwn"), "member edit")
        self.denied(rpc(e, "hub_delete_announcement", p_id=A_WELCOME), "member delete")
        self.rows0(call("PATCH", f"/rest/v1/announcements?id=eq.{A_WELCOME}", e, {"title": "pwn"}), "member direct patch")
        self.rows0(call("DELETE", f"/rest/v1/announcements?id=eq.{A_WELCOME}", e), "member direct delete")
        self.denied(call("POST", "/rest/v1/announcements", e, {"workspace_id": DESIGN, "title": "x", "body": "y", "author_employee_id": "00000000-0000-4000-8000-0000000000c2"}), "member direct insert")
        self.denied(call("POST", "/rest/v1/announcements", e, {"workspace_id": DESIGN, "title": "x", "body": "y", "author_employee_id": "00000000-0000-4000-8000-0000000000c1"}), "member insert as manager")
    def test_31_member_cannot_promote_or_join(self):
        e = self.t["eli"]
        self.denied(call("PATCH", "/rest/v1/workspace_members?employee_id=eq.00000000-0000-4000-8000-0000000000c2", e, {"role": "manager"}), "self-promotion")
        self.denied(call("POST", "/rest/v1/workspace_members", e, {"workspace_id": DESIGN, "employee_id": "00000000-0000-4000-8000-0000000000c2", "role": "manager"}), "insert manager membership")
        self.denied(call("POST", "/rest/v1/workspace_members", e, {"workspace_id": SUPPORT, "employee_id": "00000000-0000-4000-8000-0000000000c2"}), "join another workspace")
    def test_32_member_sees_managers_and_self_only(self):
        s, ppl = rpc(self.t["eli"], "hub_people", p_workspace=DESIGN); self.assertEqual(s, 200)
        self.assertEqual({p["email"] for p in ppl}, {"maya@example.test", "eli@example.test"})
    def test_33_member_cannot_see_other_workspaces_by_changing_the_id(self):
        e = self.t["eli"]
        self.assertEqual([w["name"] for w in rpc(e, "hub_my_workspaces")[1]], ["Design Team"])
        for ws in (SUPPORT, OTHER, "99999999-9999-4999-8999-999999999999"):
            self.denied(rpc(e, "hub_list_announcements", p_workspace=ws), "list " + ws[-4:]); self.denied(rpc(e, "hub_people", p_workspace=ws), "people " + ws[-4:])
        self.rows0(call("GET", f"/rest/v1/announcements?id=eq.{A_SUPPORT}", e)); self.rows0(call("GET", f"/rest/v1/announcements?workspace_id=eq.{SUPPORT}", e))
        self.rows0(call("GET", f"/rest/v1/workspaces?id=eq.{SUPPORT}", e)); self.rows0(call("GET", "/rest/v1/workspaces?code=eq.SUPPORT-CLOCKIN", e))
        self.rows0(call("GET", "/rest/v1/employees?id=eq.00000000-0000-4000-8000-0000000000c1", e), "peer employee row")

    # ----- same-tenant outsider and other-tenant manager
    def test_40_same_tenant_outsider_cannot_reach_design(self):
        s_ = self.t["sam"]   # manager of Support, no membership in Design
        for res in (rpc(s_, "hub_list_announcements", p_workspace=DESIGN), rpc(s_, "hub_people", p_workspace=DESIGN),
                    rpc(s_, "hub_post_announcement", p_workspace=DESIGN, p_title="x", p_body="y"),
                    rpc(s_, "hub_update_announcement", p_id=A_WELCOME, p_title="pwn", p_body="pwn"), rpc(s_, "hub_delete_announcement", p_id=A_WELCOME)):
            self.denied(res, "sam -> Design")
        self.rows0(call("GET", f"/rest/v1/announcements?id=eq.{A_WELCOME}", s_)); self.rows0(call("PATCH", f"/rest/v1/announcements?id=eq.{A_WELCOME}", s_, {"title": "pwn"}))
        self.rows0(call("GET", "/rest/v1/workspaces?code=eq.DESIGN-CLOCKIN", s_), "the clock-in code resolves nothing for an outsider")
        self.assertEqual(rpc(s_, "hub_post_announcement", p_workspace=SUPPORT, p_title="Sam news", p_body="own workspace")[0], 200)   # manages Support
    def test_41_other_tenant_manager_cannot_reach_design(self):
        o = self.t["olive"]
        for res in (rpc(o, "hub_list_announcements", p_workspace=DESIGN), rpc(o, "hub_people", p_workspace=DESIGN),
                    rpc(o, "hub_post_announcement", p_workspace=DESIGN, p_title="x", p_body="y"),
                    rpc(o, "hub_update_announcement", p_id=A_WELCOME, p_title="pwn", p_body="pwn"), rpc(o, "hub_delete_announcement", p_id=A_WELCOME)):
            self.denied(res, "olive -> Design")
        self.rows0(call("GET", f"/rest/v1/announcements?id=eq.{A_WELCOME}", o))
    def test_50_nothing_changed_after_every_denied_attempt(self):
        after = snapshot(self.t["maya"])
        strip = lambda rows: sorted(json.dumps(r, sort_keys=True) for r in rows)
        # the manager's own temporary post was deleted, Sam posted in Support only: Design is as it was
        self.assertEqual(strip(after), strip(self.before))
        s, other = rpc(self.t["olive"], "hub_list_announcements", p_workspace=OTHER); self.assertEqual(other[0]["title"], "Other Co private notice")

if __name__ == "__main__":
    unittest.main(verbosity=2)
