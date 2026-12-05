#!/usr/bin/env python3
"""HTTP-level tests for Classroom-style roles, the class code and membership management, as ordinary identities through the local demo gateway.
Needs a fresh web/dev/up.sh demo (it changes memberships and leaves the demo as it found it except for a class code in Design). Synthetic data."""
import unittest
from monitoring_api_test import call, login, rpc, DESIGN, SUPPORT, ELI, ANA, SAM
MAYA, NEWT = "00000000-0000-4000-8000-0000000000c1", "00000000-0000-4000-8000-0000000000c6"

class Classroom(unittest.TestCase):
    @classmethod
    def setUpClass(cls): cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina", "newt")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")
    def roles(self, ws=DESIGN):
        s, rows = rpc(self.t["maya"], "hub_people", p_workspace=ws); self.assertEqual(s, 200); return {r["employee_id"]: r["role"] for r in rows}

    def test_01_flow(self):
        m, e, n = self.t["maya"], self.t["eli"], self.t["newt"]
        self.assertEqual(self.roles()[MAYA], "owner")
        self.refused(rpc(e, "hub_join_info", p_workspace=DESIGN), "student reads code"); self.refused(rpc(e, "hub_join_set", p_workspace=DESIGN, p_enabled=True, p_rotate=False), "student sets code")
        s, code = rpc(m, "hub_join_set", p_workspace=DESIGN, p_enabled=False, p_rotate=False); self.assertEqual(s, 200); self.assertRegex(code, r"^[0-9a-f]{12}$")
        self.refused(rpc(n, "hub_join", p_code=code), "disabled code"); self.refused(rpc(n, "hub_join", p_code="000000000000"), "wrong code")
        self.assertEqual(rpc(m, "hub_join_set", p_workspace=DESIGN, p_enabled=True, p_rotate=False)[1], code)
        self.refused(rpc(self.t["olive"], "hub_join", p_code=code), "olive cannot join: another organisation")
        NINA = "00000000-0000-4000-8000-0000000000c8"
        self.assertEqual(rpc(self.t["nina"], "hub_join", p_code=code)[0], 200)                                                      # nina: an account with no employee record yet: joins as a Collaborator
        nina_emp = [p["employee_id"] for p in rpc(m, "hub_people", p_workspace=DESIGN)[1] if p["email"] == "nina@example.test"]; self.assertEqual(len(nina_emp), 1)
        self.assertEqual(rpc(m, "hub_remove_member", p_workspace=DESIGN, p_employee=nina_emp[0])[0], 200)                         # put the demo back as it was
        self.assertEqual(rpc(n, "hub_join", p_code=code)[0], 200); self.assertEqual(rpc(n, "hub_join", p_code=code)[0], 200)   # twice: no change
        self.assertEqual(self.roles()[NEWT], "employee")
        s, ws = rpc(n, "hub_my_workspaces"); self.assertEqual([(w["name"], w["role"]) for w in ws], [("Design Team", "employee")])
        # a student cannot manage anything
        for fn, a in (("hub_set_role", {"p_workspace": DESIGN, "p_employee": ELI, "p_role": "manager"}), ("hub_remove_member", {"p_workspace": DESIGN, "p_employee": ELI}), ("hub_join_info", {"p_workspace": DESIGN})): self.refused(rpc(n, fn, **a), "newt " + fn)
        # the owner of Support / a teacher of another class has no power here
        self.refused(rpc(self.t["sam"], "hub_set_role", p_workspace=DESIGN, p_employee=NEWT, p_role="manager"), "sam in Design"); self.refused(rpc(self.t["sam"], "hub_remove_member", p_workspace=DESIGN, p_employee=NEWT), "sam remove")
        # roles
        self.assertEqual(rpc(m, "hub_set_role", p_workspace=DESIGN, p_employee=NEWT, p_role="manager")[0], 200); self.assertEqual(self.roles()[NEWT], "manager")
        self.assertEqual(rpc(n, "hub_join_info", p_workspace=DESIGN)[0], 200)                                                       # a co-teacher reads the code
        self.refused(rpc(n, "hub_set_role", p_workspace=DESIGN, p_employee=MAYA, p_role="employee"), "co-teacher demotes owner"); self.refused(rpc(n, "hub_remove_member", p_workspace=DESIGN, p_employee=MAYA), "co-teacher removes owner")
        self.assertEqual(rpc(n, "hub_remove_member", p_workspace=DESIGN, p_employee=ELI)[0], 200)                                    # a teacher removes a student
        self.assertNotIn(ELI, self.roles())
        self.refused(rpc(e, "hub_people", p_workspace=DESIGN), "removed student has no access")
        self.assertEqual(rpc(e, "hub_join", p_code=code)[0], 200); self.assertEqual(self.roles()[ELI], "employee")                # rejoin as a student only
        self.assertEqual(rpc(m, "hub_set_role", p_workspace=DESIGN, p_employee=NEWT, p_role="employee")[0], 200); self.assertEqual(self.roles()[NEWT], "employee")
        self.refused(rpc(m, "hub_remove_member", p_workspace=DESIGN, p_employee=MAYA), "owner cannot leave")
        self.assertEqual(rpc(n, "hub_remove_member", p_workspace=DESIGN, p_employee=NEWT)[0], 200); self.assertNotIn(NEWT, self.roles())   # a student leaves
        s, newcode = rpc(m, "hub_join_set", p_workspace=DESIGN, p_enabled=True, p_rotate=True); self.assertNotEqual(newcode, code)
        self.refused(rpc(n, "hub_join", p_code=code), "rotated code")
        self.assertEqual(rpc(m, "hub_join_set", p_workspace=DESIGN, p_enabled=False, p_rotate=False)[0], 200)
    def test_02_no_direct_membership_or_code_table_access(self):
        for who in ("maya", "eli", "newt"):
            for tbl in ("workspace_join_codes",): self.refused(call("GET", f"/rest/v1/{tbl}", self.t[who]), who + " " + tbl)
            self.refused(call("PATCH", f"/rest/v1/workspace_members?employee_id=eq.{NEWT}", self.t[who], {"role": "owner"}), who + " patch member"); self.refused(call("POST", "/rest/v1/workspace_members", self.t[who], {"workspace_id": DESIGN, "employee_id": NEWT, "role": "owner"}), who + " insert member")
        self.refused(call("POST", "/rest/v1/rpc/hub_join", None, {"p_code": "aaaaaaaaaaaa"}), "anonymous join")

if __name__ == "__main__":
    unittest.main(verbosity=2)
