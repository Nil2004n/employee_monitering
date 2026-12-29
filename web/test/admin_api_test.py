#!/usr/bin/env python3
"""HTTP-level tests for sign-up, workspace creation, invitations and Owner / Admin / Collaborator, as ordinary accounts through the local dev server's real Auth and
data endpoints. The server holds no authorization logic; every refusal comes from the database. Needs a fresh web/dev/up.sh demo (or `npm run dev`; set HUB_DIR to its
state directory). Synthetic data only; nothing is ever emailed."""
import json, os, re, subprocess, time, unittest
from monitoring_api_test import call, login, rpc, DESIGN, ELI, MAYA, BASE, D

def sql(q): return subprocess.run(["psql", "-X", "-q", "-At", "-h", D, "-U", "postgres", "-d", "postgres", "-v", "ON_ERROR_STOP=1", "-c", q], capture_output=True, text=True, check=True).stdout.strip()
def inbox(email): return call("GET", "/dev/mail?to=" + email)[1]
def token_from_mail(email, which=0):
    links = [m.group(1) for mail in inbox(email) for m in [re.search(r"/#/confirm/([0-9a-f]{48})", mail["body"])] if m]    # newest first; notices without a link are skipped
    return links[which]
def new_account(email, password="correct-horse-1"):
    s, _ = call("POST", "/auth/v1/signup", None, {"email": email, "password": password}); assert s == 200, s
    s, b = call("POST", "/auth/v1/verify", None, {"type": "signup", "token": token_from_mail(email)}); assert s == 200, (s, b)
    return b["access_token"]
U = lambda n: f"{n}.{os.getpid()}@example.test"      # unique per run

class Admin(unittest.TestCase):
    def refused(self, res, who=""): self.assertIn(res[0], (400, 401, 403), f"{who}: {res}")
    def roles(self, tok, ws): s, r = rpc(tok, "ws_members", p_workspace=ws); self.assertEqual(s, 200, r); return {m["email"]: m["role"] for m in r}

    def test_01_signup_and_confirmation(self):
        e = U("signup")
        self.assertEqual(call("POST", "/auth/v1/signup", None, {"email": "not-an-email", "password": "correct-horse-1"})[0], 422)
        s, b = call("POST", "/auth/v1/signup", None, {"email": e, "password": "short"}); self.assertEqual((s, b["error_code"]), (422, "weak_password"))
        s, new = call("POST", "/auth/v1/signup", None, {"email": e, "password": "correct-horse-1"}); self.assertEqual(s, 200)
        s, again = call("POST", "/auth/v1/signup", None, {"email": e, "password": "another-pass-9"}); self.assertEqual(s, 200)
        self.assertEqual(set(new), set(again))                                                      # a repeated address answers like a new one (no enumeration)
        self.assertEqual(call("POST", "/auth/v1/signup", None, {"email": "maya@example.test", "password": "another-pass-9"})[0], 200)
        s, b = call("POST", "/auth/v1/token?grant_type=password", None, {"email": e, "password": "correct-horse-1"}); self.assertEqual((s, b["error_code"]), (400, "email_not_confirmed"))
        self.assertEqual(call("POST", "/auth/v1/resend", None, {"type": "signup", "email": e})[0], 429)    # too soon
        self.assertEqual(call("POST", "/auth/v1/resend", None, {"type": "signup", "email": "nobody@example.test"})[0], 200)    # same answer for an unknown address
        self.assertEqual(call("POST", "/auth/v1/verify", None, {"type": "signup", "token": "0" * 48})[0], 403)
        self.assertEqual(call("POST", "/auth/v1/verify", None, {"type": "signup", "token": "short"})[0], 403)
        tok = token_from_mail(e)
        sql(f"update auth.users set confirmation_sent_at = now() - interval '25 hours' where email = '{e}'")
        s, b = call("POST", "/auth/v1/verify", None, {"type": "signup", "token": tok}); self.assertEqual((s, b["error_code"]), (403, "otp_expired"))     # expired
        sql(f"update auth.users set confirmation_sent_at = now() - interval '2 minutes' where email = '{e}'")
        self.assertEqual(call("POST", "/auth/v1/resend", None, {"type": "signup", "email": e})[0], 200)
        fresh = token_from_mail(e, 0); self.assertNotEqual(fresh, tok)
        self.assertEqual(call("POST", "/auth/v1/verify", None, {"type": "signup", "token": tok})[0], 403)      # the old link died with the new one
        s, b = call("POST", "/auth/v1/verify", None, {"type": "signup", "token": fresh}); self.assertEqual(s, 200); self.assertEqual(b["user"]["email"], e)
        self.assertEqual(call("POST", "/auth/v1/verify", None, {"type": "signup", "token": fresh})[0], 403)    # single use
        self.assertEqual(call("POST", "/auth/v1/token?grant_type=password", None, {"email": e, "password": "correct-horse-1"})[0], 200)
        self.assertNotIn("maya", json.dumps(inbox(e)))
        self.assertEqual(sql(f"select count(*) from employees where email = '{e}'"), "0")                      # an account is not an employee, and belongs to no workspace

    def test_02_new_account_has_nothing_and_creates_a_workspace(self):
        e = U("creator"); tok = new_account(e)
        self.assertEqual(rpc(tok, "hub_my_workspaces"), (200, []))
        for fn, a in (("hub_people", {"p_workspace": DESIGN}), ("ws_members", {"p_workspace": DESIGN}), ("ws_settings", {"p_workspace": DESIGN}), ("task_list", {"p_workspace": DESIGN}), ("hub_join", {"p_code": "0" * 12}), ("ws_invite_accept", {"p_token": "0" * 64})): self.refused(rpc(tok, fn, **a), fn)
        for tbl in ("employees", "workspaces", "workspace_members", "announcements", "workspace_invitations"):
            s, rows = call("GET", f"/rest/v1/{tbl}", tok); self.assertTrue(s in (401, 403) or rows == [], f"{tbl}: {s} {rows}")
        for bad in ({"p_name": "", "p_slug": "good-slug"}, {"p_name": "N", "p_slug": "ab"}, {"p_name": "N", "p_slug": "Bad Slug"}): self.assertEqual(rpc(tok, "ws_create", **bad)[0], 400, bad)
        slug = f"alpha-{os.getpid()}"; s, ws = rpc(tok, "ws_create", p_name="Alpha", p_slug=slug); self.assertEqual(s, 200)
        s, w = rpc(tok, "hub_my_workspaces"); self.assertEqual([(x["role"], x["name"], x["clock_in_code"]) for x in w], [("owner", "Alpha", slug.upper())])
        self.assertEqual(rpc(tok, "ws_create", p_name="Again", p_slug=slug.upper())[0], 409)                     # identifier taken
        self.assertEqual(sql(f"select count(*) from workspaces where name = 'Again'"), "0")
        p = rpc(tok, "ws_my_permissions", p_workspace=ws)[1]; self.assertEqual((p["role"], p["can_set_roles"], p["can_monitor"], p["can_leave"]), ("owner", True, False, False))
        self.refused(call("POST", "/rest/v1/workspaces", tok, {"tenant_id": "00000000-0000-4000-8000-0000000000a1", "code": "STEAL", "name": "x"}), "direct workspace insert into someone else's tenant")
        self.refused(call("POST", "/rest/v1/workspace_members", tok, {"workspace_id": DESIGN, "employee_id": MAYA, "role": "owner"}), "direct membership insert")
        self.refused(rpc(login("maya"), "ws_members", p_workspace=ws), "maya reads the new workspace")             # nor does anyone else see it
        self.assertEqual(len([w for w in rpc(login("eli"), "hub_my_workspaces")[1] if w["name"] == "Alpha"]), 0)

    def test_03_invitations_roles_and_transfer(self):
        eo, ea, ec, ec2 = U("own"), U("adm"), U("col"), U("col2")
        owner = new_account(eo); adm_t = new_account(ea); col_t = new_account(ec); col2_t = new_account(ec2)
        ws = rpc(owner, "ws_create", p_name="Beta", p_slug=f"beta-{os.getpid()}")[1]
        self.assertEqual(rpc(owner, "ws_invite", p_workspace=ws, p_email="bad", p_role="employee")[0], 400)
        i_adm = rpc(owner, "ws_invite", p_workspace=ws, p_email=ea, p_role="manager")[1]; i_col = rpc(owner, "ws_invite", p_workspace=ws, p_email=ec, p_role="employee")[1]
        self.assertEqual(rpc(owner, "ws_invite", p_workspace=ws, p_email=ea, p_role="employee")[0], 409)         # one pending invitation per address
        self.assertNotIn("token", json.dumps(rpc(owner, "ws_invitations", p_workspace=ws)[1]))
        self.refused(rpc(col_t, "ws_invite_accept", p_token=i_adm["token"]), "the wrong account accepts the Admin invitation")
        self.refused(rpc(col2_t, "ws_invite_lookup", p_token=i_col["token"]), "a third account looks it up")
        self.assertEqual(rpc(adm_t, "ws_invite_lookup", p_token=i_adm["token"])[1]["role"], "manager")
        self.assertEqual(rpc(adm_t, "ws_invite_accept", p_token=i_adm["token"])[0], 200)
        self.refused(rpc(adm_t, "ws_invite_accept", p_token=i_adm["token"]), "duplicate acceptance")
        self.assertEqual(rpc(col_t, "ws_invite_accept", p_token=i_col["token"])[0], 200)
        self.assertEqual(self.roles(owner, ws), {eo: "owner", ea: "manager", ec: "employee"})
        # the Admin: invites a Collaborator, cannot do more
        i2 = rpc(adm_t, "ws_invite", p_workspace=ws, p_email=ec2, p_role="employee"); self.assertEqual(i2[0], 200)
        before = self.roles(owner, ws)
        members = rpc(owner, "ws_members", p_workspace=ws)[1]; mid = {m["email"]: m["employee_id"] for m in members}
        for what, res in (("invite an Admin", rpc(adm_t, "ws_invite", p_workspace=ws, p_email=U("x"), p_role="manager")),
                          ("promote self", rpc(adm_t, "hub_set_role", p_workspace=ws, p_employee=mid[ea], p_role="manager")),
                          ("promote a Collaborator", rpc(adm_t, "hub_set_role", p_workspace=ws, p_employee=mid[ec], p_role="manager")),
                          ("make self Owner", rpc(adm_t, "hub_set_role", p_workspace=ws, p_employee=mid[ea], p_role="owner")),
                          ("demote the Owner", rpc(adm_t, "hub_set_role", p_workspace=ws, p_employee=mid[eo], p_role="employee")),
                          ("remove the Owner", rpc(adm_t, "hub_remove_member", p_workspace=ws, p_employee=mid[eo])),
                          ("transfer ownership", rpc(adm_t, "ws_transfer_ownership", p_workspace=ws, p_to=mid[ea], p_confirm=f"beta-{os.getpid()}".upper())),
                          ("grant monitoring to self", rpc(adm_t, "ws_set_monitoring", p_workspace=ws, p_employee=mid[ea], p_enabled=True))): self.refused(res, what)
        for what, res in (("a Collaborator invites", rpc(col_t, "ws_invite", p_workspace=ws, p_email=U("y"), p_role="employee")), ("a Collaborator lists members", rpc(col_t, "ws_members", p_workspace=ws)),
                          ("a Collaborator removes the Owner", rpc(col_t, "hub_remove_member", p_workspace=ws, p_employee=mid[eo])), ("a Collaborator edits settings", rpc(col_t, "ws_settings_update", p_workspace=ws, p_name="Hijack", p_timezone="UTC"))): self.refused(res, what)
        self.assertEqual(self.roles(owner, ws), before)                                                           # denied requests changed nothing
        self.assertEqual(rpc(col2_t, "ws_invite_accept", p_token=i2[1]["token"])[0], 200)
        # revoked and expired
        i3 = rpc(owner, "ws_invite", p_workspace=ws, p_email=U("late"), p_role="employee")[1]; late_t = new_account(U("late"))
        self.assertEqual(rpc(owner, "ws_invite_revoke", p_invitation=i3["id"])[0], 200); self.refused(rpc(late_t, "ws_invite_accept", p_token=i3["token"]), "revoked")
        i4 = rpc(owner, "ws_invite", p_workspace=ws, p_email=U("late"), p_role="employee")[1]
        sql(f"update workspace_invitations set expires_at = now() - interval '1 minute' where id = '{i4['id']}'"); self.refused(rpc(late_t, "ws_invite_accept", p_token=i4["token"]), "expired")
        i5 = rpc(owner, "ws_invite_resend", p_invitation=i4["id"])[1]; self.assertNotEqual(i5["token"], i4["token"]); self.assertEqual(i5["role"], "employee")
        self.refused(rpc(late_t, "ws_invite_accept", p_token=i4["token"]), "the old link after a resend")
        self.assertEqual(rpc(late_t, "ws_invite_accept", p_token=i5["token"])[0], 200)
        # an account of another organisation cannot be invited in
        i6 = rpc(owner, "ws_invite", p_workspace=ws, p_email="maya@example.test", p_role="employee")[1]
        self.refused(rpc(login("maya"), "ws_invite_accept", p_token=i6["token"]), "maya belongs to another organisation")
        # transfer: wrong confirmation, then the real one; the former Owner loses Owner-only powers
        code = f"beta-{os.getpid()}".upper()
        self.refused(rpc(owner, "ws_transfer_ownership", p_workspace=ws, p_to=mid[ea], p_confirm="wrong"), "wrong confirmation")
        self.assertEqual(rpc(owner, "ws_transfer_ownership", p_workspace=ws, p_to=mid[ea], p_confirm=code)[0], 200)
        r = self.roles(adm_t, ws); self.assertEqual((r[ea], r[eo]), ("owner", "manager")); self.assertEqual(list(r.values()).count("owner"), 1)
        for what, res in (("the former Owner transfers", rpc(owner, "ws_transfer_ownership", p_workspace=ws, p_to=mid[eo], p_confirm=code)), ("the former Owner promotes", rpc(owner, "hub_set_role", p_workspace=ws, p_employee=mid[ec], p_role="manager")),
                          ("the former Owner invites an Admin", rpc(owner, "ws_invite", p_workspace=ws, p_email=U("z"), p_role="manager"))): self.refused(res, what)
        self.assertEqual(rpc(adm_t, "hub_set_role", p_workspace=ws, p_employee=mid[ec], p_role="manager")[0], 200)     # the new Owner can
        self.refused(rpc(adm_t, "hub_remove_member", p_workspace=ws, p_employee=mid[ea]), "the Owner cannot leave")
        # tasks and reviews in the new workspace (Admin creates, Collaborator submits and revises)
        tid = rpc(adm_t, "task_create", p_workspace=ws, p_assignee=mid[ec], p_title="First task", p_instructions="Do it")
        self.assertEqual(tid[0], 200)

    def test_04_an_owner_in_one_workspace_is_only_a_collaborator_in_another(self):
        from monitoring_api_test import SUPPORT, ANA, SID
        maya, sam = login("maya"), login("sam")
        p = rpc(maya, "ws_my_permissions", p_workspace=SUPPORT)[1]; self.assertEqual((p["role"], p["can_manage_members"], p["can_set_roles"], p["can_monitor"]), ("employee", False, False, False))
        for what, res in (("members", rpc(maya, "ws_members", p_workspace=SUPPORT)), ("invite", rpc(maya, "ws_invite", p_workspace=SUPPORT, p_email=U("q"), p_role="employee")),
                          ("set role", rpc(maya, "hub_set_role", p_workspace=SUPPORT, p_employee=ANA, p_role="manager")), ("grant monitoring", rpc(maya, "ws_set_monitoring", p_workspace=SUPPORT, p_employee=MAYA, p_enabled=True)),
                          ("settings", rpc(maya, "ws_settings_update", p_workspace=SUPPORT, p_name="Hijack", p_timezone="UTC")), ("transfer", rpc(maya, "ws_transfer_ownership", p_workspace=SUPPORT, p_to=MAYA, p_confirm="SUPPORT-CLOCKIN")),
                          ("Ana's sessions recorded in Support", rpc(maya, "mon_sessions", p_workspace=SUPPORT, p_employee=ANA)), ("a Support session in detail", rpc(maya, "mon_session_detail", p_session=rpc(sam, "mon_sessions", p_workspace=SUPPORT, p_employee=ANA)[1][0]["session_id"]))): self.refused(res, "Maya in Support: " + what)
        self.assertEqual(rpc(sam, "ws_my_permissions", p_workspace=DESIGN)[0] in (401, 403), True)       # and Sam, Owner of Support, has nothing in Design
        # monitoring is explicit: the seeded Owner has it; withdrawing it removes monitoring, not administration
        own_before = rpc(maya, "ws_my_permissions", p_workspace=DESIGN)[1]; self.assertTrue(own_before["can_monitor"])
        self.assertEqual(rpc(maya, "ws_set_monitoring", p_workspace=DESIGN, p_employee=MAYA, p_enabled=False)[0], 200)
        p = rpc(maya, "ws_my_permissions", p_workspace=DESIGN)[1]; self.assertEqual((p["role"], p["can_monitor"], p["can_manage_members"]), ("owner", False, True))
        self.refused(rpc(maya, "mon_sessions", p_workspace=DESIGN, p_employee=ELI), "monitoring withdrawn")
        self.assertEqual(rpc(maya, "profile_history", p_workspace=DESIGN, p_employee=ELI)[0], 200)        # task history is administration, not monitoring
        self.assertEqual(rpc(maya, "ws_set_monitoring", p_workspace=DESIGN, p_employee=MAYA, p_enabled=True)[0], 200)
        self.assertEqual(rpc(maya, "mon_sessions", p_workspace=DESIGN, p_employee=ELI)[0], 200)

    def test_05_new_account_joins_with_the_class_code(self):
        own, joiner, creator = new_account(U("codeowner")), new_account(U("joiner")), new_account(U("creator2"))
        slug = f"code-{os.getpid()}"; ws = rpc(own, "ws_create", p_name="Code Lab", p_slug=slug)[1]
        self.refused(rpc(joiner, "hub_join", p_code="0" * 12), "no code exists yet")
        code = rpc(own, "hub_join_set", p_workspace=ws, p_enabled=False, p_rotate=False)[1]
        self.refused(rpc(joiner, "hub_join", p_code=code), "code switched off")
        self.assertEqual(rpc(own, "hub_join_set", p_workspace=ws, p_enabled=True, p_rotate=False)[1], code)
        self.assertEqual(sql(f"select count(*) from employees where email = '{U('joiner')}'"), "0")            # signing up attached nothing
        self.assertEqual(rpc(joiner, "hub_join", p_code=code.upper())[0], 200)
        s, w = rpc(joiner, "hub_my_workspaces"); self.assertEqual([(x["role"], x["name"]) for x in w], [("employee", "Code Lab")])
        self.assertEqual(sql(f"select count(*) from employees e join workspaces w on w.tenant_id = e.tenant_id where e.email = '{U('joiner')}' and w.id = '{ws}'"), "1")   # employee record in the workspace's organisation
        self.assertEqual(rpc(joiner, "hub_join", p_code=code)[0], 200); self.assertEqual(sql(f"select count(*) from workspace_members where workspace_id = '{ws}'"), "2")
        # the Java agent's own lookups, exactly as it sends them, for an account that joined by code: one employee record, then its workspace through the embedded read
        uid = call("GET", "/auth/v1/user", joiner)[1]["id"]
        s, emp = call("GET", f"/rest/v1/employees?auth_user_id=eq.{uid}", joiner); self.assertEqual((s, len(emp), sorted(emp[0]) if emp else None), (200, 1, ["auth_user_id", "created_at", "display_name", "email", "id", "job_title", "tenant_id"]))
        self.assertEqual(emp[0]["email"], U("joiner")); eid = emp[0]["id"]
        s, mem = call("GET", f"/rest/v1/workspace_members?employee_id=eq.{eid}&select=workspace:workspaces(id,code,name,tenant_id)", joiner)
        self.assertEqual((s, [(m["workspace"]["id"], m["workspace"]["code"], m["workspace"]["tenant_id"] == emp[0]["tenant_id"]) for m in mem]), (200, [(ws, slug.upper(), True)]))
        self.assertEqual(call("GET", f"/rest/v1/employees?auth_user_id=eq.{uid}", own)[1], [])                                  # and nobody else can read that employee record
        for what, res in (("manage members", rpc(joiner, "ws_members", p_workspace=ws)), ("invite", rpc(joiner, "ws_invite", p_workspace=ws, p_email=U("q"), p_role="employee")), ("read the code", rpc(joiner, "hub_join_info", p_workspace=ws)),
                          ("monitoring of the Owner", rpc(joiner, "mon_sessions", p_workspace=ws, p_employee=rpc(own, "ws_my_permissions", p_workspace=ws)[1]["employee_id"]))): self.refused(res, "joiner: " + what)
        # an account that already has an organisation of its own cannot join another one with a code
        rpc(creator, "ws_create", p_name="Own Org", p_slug=f"own-{os.getpid()}")
        s, r = rpc(creator, "hub_join", p_code=code); self.assertIn(s, (401, 403)); self.assertIn("another organisation", r["message"])
        # a reset kills the old code at once
        new = rpc(own, "hub_join_set", p_workspace=ws, p_enabled=True, p_rotate=True)[1]; self.assertNotEqual(new, code)
        late = new_account(U("late2")); self.refused(rpc(late, "hub_join", p_code=code), "old code after a reset"); self.assertEqual(rpc(late, "hub_join", p_code=new)[0], 200)

if __name__ == "__main__":
    unittest.main(verbosity=2)
