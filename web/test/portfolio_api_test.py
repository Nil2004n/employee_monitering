#!/usr/bin/env python3
"""HTTP-level tests for the private profile and the opt-in portfolio (Phase 3d), as ordinary identities and as an anonymous caller with the publishable key
only, through the local demo gateway. Needs web/dev/up.sh (publishing is ON in the local demo seed only). Synthetic data."""
import json, unittest
from monitoring_api_test import call, login, rpc, DESIGN, SUPPORT, ELI, ANA, SAM
ENTRY, DRAFT = "00000000-0000-4000-8000-00000000a001", "00000000-0000-4000-8000-00000000a002"
T = lambda n: f"00000000-0000-4000-8000-0000000007{n:02d}"
ALLOW = {"id", "display_name", "title", "contribution", "summary", "public_link", "published_at", "accepted_by_manager"}
def anon(fn, **a): return call("POST", "/rest/v1/rpc/" + fn, None, a)
SAVE = dict(p_id=None, p_task=None, p_display_name=None, p_public_link=None)
def save(tok, **kw): return rpc(tok, "portfolio_save", **{**SAVE, **kw})

class Portfolio(unittest.TestCase):
    @classmethod
    def setUpClass(cls): cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")

    def test_01_anonymous_sees_only_the_allowlisted_fields_of_published_entries(self):
        s, lst = anon("public_portfolio_list"); self.assertEqual((s, len(lst)), (200, 1)); self.assertEqual(set(lst[0]), ALLOW)
        txt = json.dumps(lst)
        for private in ("eli@", "example.test", "00000000-0000-4000-8000-0000000000c2", "00000000-0000-4000-8000-0000000000b1", T(1), "employee_id", "workspace", "before I can accept", "Thanks, this covers", "Plain text only", "instructions"): self.assertNotIn(private, txt, private)
        self.assertTrue(lst[0]["accepted_by_manager"]); self.assertEqual(lst[0]["public_link"], "https://example.org/portfolio/design-checklist")
        self.assertEqual(anon("public_portfolio_entry", p_id=ENTRY)[1]["title"], "Design review checklist")
        self.assertIsNone(anon("public_portfolio_entry", p_id=DRAFT)[1]); self.assertIsNone(anon("public_portfolio_entry", p_id="99999999-9999-4999-8999-999999999999")[1])    # a draft looks like a missing entry
        for bad in (0, 49): self.assertEqual(anon("public_portfolio_list", p_limit=bad)[0], 400)
    def test_02_anonymous_reaches_nothing_else(self):
        for fn, a in (("portfolio_mine", {"p_workspace": DESIGN}), ("portfolio_save", {**SAVE, "p_workspace": DESIGN, "p_title": "x", "p_contribution": "x", "p_summary": "x"}), ("portfolio_publish", {"p_entry": DRAFT}),
                      ("portfolio_unpublish", {"p_entry": ENTRY}), ("profile_history", {"p_workspace": DESIGN, "p_employee": ELI}), ("portfolio_status", {}), ("task_list", {"p_workspace": DESIGN})):
            self.refused(anon(fn, **a), fn)
        for tbl in ("portfolio_entries", "portfolio_settings", "tasks", "task_reviews", "employees"): self.refused(call("GET", f"/rest/v1/{tbl}", None), tbl)
        self.refused(call("PATCH", f"/rest/v1/portfolio_entries?id=eq.{ENTRY}", None, {"status": "draft"})); self.refused(call("POST", "/rest/v1/portfolio_entries", None, {"title": "x"}))
    def test_03_drafts_and_entries_are_the_employees_own(self):
        s, d = rpc(self.t["eli"], "portfolio_mine", p_workspace=DESIGN); self.assertEqual((s, len(d["entries"]), d["publishing_enabled"]), (200, 2, True))
        self.assertEqual({e["status"] for e in d["entries"]}, {"published", "draft"})
        self.assertEqual([e["blockers"] for e in d["entries"] if e["preview"]["id"] == DRAFT], [["Choose the name to show publicly"]])
        self.assertEqual(len(rpc(self.t["ana"], "portfolio_mine", p_workspace=DESIGN)[1]["entries"]), 0); self.assertEqual(len(rpc(self.t["maya"], "portfolio_mine", p_workspace=DESIGN)[1]["entries"]), 0)   # not even the manager
        self.refused(rpc(self.t["olive"], "portfolio_mine", p_workspace=DESIGN), "other tenant"); self.refused(rpc(self.t["sam"], "portfolio_mine", p_workspace=DESIGN), "manager of Support")
    def test_04_publish_edit_unpublish_with_denied_attempts_changing_nothing(self):
        e, before = self.t["eli"], anon("public_portfolio_list")[1]
        for who in ("ana", "maya", "sam", "olive", "nina"):
            self.refused(rpc(self.t[who], "portfolio_publish", p_entry=DRAFT), who + " publish"); self.refused(rpc(self.t[who], "portfolio_unpublish", p_entry=ENTRY), who + " unpublish")
            self.refused(save(self.t[who], p_workspace=DESIGN, p_id=ENTRY, p_title="hijack", p_contribution="x", p_summary="x"), who + " edit")
        self.assertEqual(anon("public_portfolio_list")[1], before)                                                      # nothing changed
        self.refused(save(e, p_workspace=DESIGN, p_task=T(3), p_title="x", p_contribution="x", p_summary="x"), "linking Ana's task")
        self.assertEqual(save(e, p_workspace=DESIGN, p_title="x", p_contribution="x", p_summary="x", p_public_link="http://insecure.example")[0], 400)
        self.assertEqual(save(e, p_workspace=DESIGN, p_title="x", p_contribution="x", p_summary="x", p_public_link="javascript:alert(1)")[0], 400)
        self.assertEqual(rpc(e, "portfolio_publish", p_entry=DRAFT)[0], 400)                                            # no public name chosen yet
        s, nid = save(e, p_workspace=DESIGN, p_task=T(1), p_display_name="Eli API", p_title="API <b>entry</b>", p_contribution="c", p_summary="s", p_public_link="https://example.org/api"); self.assertEqual(s, 200)
        self.assertEqual(len(anon("public_portfolio_list")[1]), 1)                                                      # a draft is not public
        self.assertEqual(rpc(e, "portfolio_publish", p_entry=nid)[0], 200); pubd = anon("public_portfolio_list")[1]; self.assertEqual((len(pubd), pubd[0]["title"], pubd[0]["accepted_by_manager"]), (2, "API <b>entry</b>", True))
        self.assertEqual(save(e, p_workspace=DESIGN, p_id=nid, p_title="API entry v2", p_contribution="c", p_summary="s", p_display_name="Eli API")[0], 200)
        self.assertEqual(len(anon("public_portfolio_list")[1]), 1)                                                      # editing unpublished it
        self.assertEqual(rpc(e, "portfolio_publish", p_entry=nid)[0], 200); self.assertEqual(rpc(e, "portfolio_unpublish", p_entry=nid)[0], 200)
        self.assertEqual(anon("public_portfolio_list")[1], before); self.assertIsNone(anon("public_portfolio_entry", p_id=nid)[1])
    def test_05_private_profile_follows_the_workspace_rule(self):
        s, h = rpc(self.t["eli"], "profile_history", p_workspace=DESIGN, p_employee=ELI); self.assertEqual((s, sorted(x["title"] for x in h), all(x["is_own"] for x in h)), (200, ["Design review checklist", "Handover notes", "Prepare the sprint demo"], True))
        self.assertNotIn("risks", json.dumps(h)); self.assertNotIn("accessibility notes", json.dumps(h))                    # no feedback text
        s, hm = rpc(self.t["maya"], "profile_history", p_workspace=DESIGN, p_employee=ELI); self.assertEqual((s, len(hm), any(x["is_own"] for x in hm)), (200, 3, False))
        for who, ws, emp in (("ana", DESIGN, ELI), ("sam", DESIGN, ELI), ("olive", DESIGN, ELI), ("nina", DESIGN, ELI), ("maya", SUPPORT, ANA), ("eli", DESIGN, ANA)): self.refused(rpc(self.t[who], "profile_history", p_workspace=ws, p_employee=emp), f"{who} {emp[-2:]}")
        self.assertEqual(sorted(x["title"] for x in rpc(self.t["sam"], "profile_history", p_workspace=SUPPORT, p_employee=ANA)[1]), ["Rota draft"])   # Sam sees Ana only in Support
        self.assertEqual(rpc(self.t["maya"], "profile_history", p_workspace=DESIGN, p_employee=ELI, p_limit=0)[0], 400)

if __name__ == "__main__":
    unittest.main(verbosity=2)
