#!/usr/bin/env python3
"""HTTP-level tests for tasks, submissions and private reviews (Phase 3c), as ordinary identities through the local demo gateway. The database enforces
every state transition and every refusal. Needs web/dev/up.sh. Synthetic data only."""
import json, unittest
from monitoring_api_test import call, login, rpc, DESIGN, SUPPORT, ELI, ANA, SAM, MAYA
T = lambda n: f"00000000-0000-4000-8000-0000000007{n:02d}"

class Tasks(unittest.TestCase):
    @classmethod
    def setUpClass(cls): cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")
    def conflict(self, res, who=""): self.assertEqual(res[0], 409, f"{who}: {res}")
    def detail(self, who, tid): return rpc(self.t[who], "task_detail", p_task=tid)

    def test_01_lists_are_scoped(self):
        titles = lambda who, ws, **a: sorted(x["title"] for x in rpc(self.t[who], "task_list", p_workspace=ws, **a)[1])
        self.assertEqual(len(rpc(self.t["maya"], "task_list", p_workspace=DESIGN)[1]), 5)                                   # the manager sees the workspace's tasks
        self.assertEqual(titles("eli", DESIGN), ["Design review checklist", "Handover notes", "Prepare the sprint demo"])      # the employee sees their own
        self.assertEqual(titles("ana", DESIGN), ["Accessibility audit", "Logo variants"])
        self.assertEqual(titles("sam", SUPPORT), ["Rota draft"]); self.assertEqual(titles("ana", SUPPORT), ["Rota draft"])
        self.assertEqual(titles("maya", SUPPORT), [])                                                                          # Maya is only an employee in Support: no tasks of others
        self.refused(rpc(self.t["sam"], "task_list", p_workspace=DESIGN), "Sam in Design"); self.refused(rpc(self.t["olive"], "task_list", p_workspace=DESIGN), "other tenant"); self.refused(rpc(self.t["nina"], "task_list", p_workspace=DESIGN), "no employee")
        self.refused(call("POST", "/rest/v1/rpc/task_list", None, {"p_workspace": DESIGN}), "anonymous")
        self.assertEqual(titles("maya", DESIGN, p_state="submitted"), ["Handover notes"]); self.assertEqual(titles("maya", DESIGN, p_assignee=ANA), ["Accessibility audit", "Logo variants"])
        for bad in ({"p_limit": 0}, {"p_limit": 101}, {"p_state": "weird"}): self.assertEqual(rpc(self.t["maya"], "task_list", p_workspace=DESIGN, **bad)[0], 400)
        self.assertNotIn("accessibility notes", json.dumps(rpc(self.t["eli"], "task_list", p_workspace=DESIGN)[1]))          # feedback never travels in the list
    def test_02_seeded_history_and_privacy(self):
        s, d = self.detail("maya", T(1)); self.assertEqual((s, d["state"], d["revision_count"], d["timezone"]), (200, "accepted", 2, "Europe/Berlin"))
        self.assertEqual([r["review"]["decision"] for r in d["revisions"]], ["changes_requested", "accepted"]); self.assertIn("accessibility notes", d["revisions"][0]["review"]["feedback"])
        s, e = self.detail("eli", T(1)); self.assertEqual((s, e["is_assignee"], e["can_submit"], e["can_review"]), (200, True, False, False)); self.assertEqual(e["revisions"], d["revisions"])
        for who in ("ana", "sam", "olive", "nina"): self.refused(self.detail(who, T(1)), who)                                   # peer, other-workspace manager, other tenant, no employee
        self.refused(call("POST", "/rest/v1/rpc/task_detail", None, {"p_task": T(1)}), "anonymous")
        self.assertEqual(self.detail("ana", "99999999-9999-4999-8999-999999999999")[0], self.detail("ana", T(1))[0])           # a missing task answers like a forbidden one
        self.refused(self.detail("maya", T(6)), "Maya (employee in Support) -> Ana's Support task"); self.assertEqual(self.detail("sam", T(6))[0], 200)
        self.assertEqual(self.detail("eli", T(5))[1]["can_review"], False); self.assertEqual(self.detail("maya", T(5))[1]["can_review"], True)
    def test_03_the_full_loop_with_stale_duplicate_and_out_of_turn_actions(self):
        m, e, a, sam = self.t["maya"], self.t["eli"], self.t["ana"], self.t["sam"]
        s, tid = rpc(m, "task_create", p_workspace=DESIGN, p_assignee=ELI, p_title="API workflow task", p_instructions="Do the thing", p_deadline="2099-01-05T10:00:00Z"); self.assertEqual(s, 200)
        for who, why in (("eli", "assignee cannot publish"), ("ana", "employee"), ("sam", "manager of another workspace"), ("olive", "other tenant")): self.refused(rpc(self.t[who], "task_create", p_workspace=DESIGN, p_assignee=ELI, p_title="x", p_instructions="y"), why)
        self.refused(rpc(m, "task_create", p_workspace=DESIGN, p_assignee=SAM, p_title="x", p_instructions="y"), "assignee not a member"); self.refused(rpc(m, "task_create", p_workspace=DESIGN, p_assignee=MAYA, p_title="x", p_instructions="y"), "assigned to the author")
        self.assertEqual(rpc(m, "task_create", p_workspace=DESIGN, p_assignee=ELI, p_title="  ", p_instructions="y")[0], 400); self.assertEqual(rpc(m, "task_create", p_workspace=DESIGN, p_assignee=ELI, p_title="x", p_instructions="y", p_deadline="2020-01-01T00:00:00Z")[0], 400)
        self.refused(rpc(a, "task_submit", p_task=tid, p_expected_revision=0, p_note="not mine"), "peer submit"); self.refused(rpc(m, "task_submit", p_task=tid, p_expected_revision=0, p_note="manager submit"), "manager submit")
        self.assertEqual(rpc(e, "task_submit", p_task=tid, p_expected_revision=0, p_note="n", p_links=["http://example.org"])[0], 400); self.assertEqual(rpc(e, "task_submit", p_task=tid, p_expected_revision=0, p_note="n", p_links=["javascript:alert(1)"])[0], 400)
        self.assertEqual(rpc(e, "task_submit", p_task=tid, p_expected_revision=0, p_note="n", p_links=["https://a.example"] * 6)[0], 400)
        self.conflict(rpc(e, "task_submit", p_task=tid, p_expected_revision=3, p_note="stale"), "stale revision")
        s, r1 = rpc(e, "task_submit", p_task=tid, p_expected_revision=0, p_note="First draft <b>x</b>", p_links=["https://example.org/work?id=1"]); self.assertEqual((s, r1["revision"]), (200, 1))
        self.conflict(rpc(e, "task_submit", p_task=tid, p_expected_revision=0, p_note="double click"), "duplicate submit"); self.conflict(rpc(e, "task_submit", p_task=tid, p_expected_revision=1, p_note="while awaiting review"), "submit while submitted")
        before = self.detail("maya", tid)[1]
        for who in ("eli", "ana", "sam", "olive"): self.refused(rpc(self.t[who], "task_review", p_submission=r1["submission_id"], p_decision="accepted"), "review by " + who)    # assignee, peer, other manager, other tenant
        self.assertEqual(self.detail("maya", tid)[1], before)                                                                  # the refused actions changed nothing
        self.assertEqual(rpc(m, "task_review", p_submission=r1["submission_id"], p_decision="changes_requested")[0], 400); self.assertEqual(rpc(m, "task_review", p_submission=r1["submission_id"], p_decision="maybe", p_feedback="x")[0], 400)
        self.assertEqual(rpc(m, "task_review", p_submission=r1["submission_id"], p_decision="changes_requested", p_feedback="Add the missing section")[0], 200)
        self.conflict(rpc(m, "task_review", p_submission=r1["submission_id"], p_decision="accepted"), "second review of the same revision")
        d = self.detail("eli", tid)[1]; self.assertEqual((d["state"], d["can_submit"], d["revisions"][0]["review"]["feedback"]), ("changes_requested", True, "Add the missing section"))
        self.refused(self.detail("ana", tid), "peer reads feedback")
        s, r2 = rpc(e, "task_submit", p_task=tid, p_expected_revision=1, p_note="Second draft", p_links=[], p_session=None); self.assertEqual((s, r2["revision"]), (200, 2))
        d = self.detail("maya", tid)[1]; self.assertEqual([x["revision"] for x in d["revisions"]], [1, 2]); self.assertEqual(d["revisions"][0]["review"]["decision"], "changes_requested"); self.assertIsNone(d["revisions"][1]["review"])
        self.conflict(rpc(m, "task_review", p_submission=r1["submission_id"], p_decision="accepted"), "review of the superseded revision")
        self.assertEqual(rpc(m, "task_review", p_submission=r2["submission_id"], p_decision="accepted", p_feedback="Good")[0], 200)
        d = self.detail("maya", tid)[1]; self.assertEqual((d["state"], d["can_review"], d["revisions"][0]["review"]["decision"], d["revisions"][1]["review"]["decision"]), ("accepted", False, "changes_requested", "accepted"))
        self.conflict(rpc(e, "task_submit", p_task=tid, p_expected_revision=2, p_note="late"), "submit after acceptance"); self.conflict(rpc(m, "task_review", p_submission=r2["submission_id"], p_decision="changes_requested", p_feedback="changed my mind"), "review after acceptance")
    def test_04_a_session_link_is_optional_and_must_be_the_assignees_own(self):
        e = self.t["eli"]; own = "00000000-0000-4000-8000-000000000101"; peers = "00000000-0000-4000-8000-000000000108"
        self.refused(rpc(e, "task_submit", p_task=T(2), p_expected_revision=0, p_note="n", p_session=peers), "someone else's session"); self.assertEqual(self.detail("eli", T(2))[1]["revision_count"], 0)
        s, r = rpc(e, "task_submit", p_task=T(2), p_expected_revision=0, p_note="Demo ready; no monitoring needed"); self.assertEqual(s, 200)      # complete without any session, telemetry or rating
        self.assertIsNone(self.detail("eli", T(2))[1]["revisions"][0]["session_id"])
    def test_05_the_tables_are_closed_to_every_client(self):
        for who in ("maya", "eli", "sam"):
            for tbl in ("tasks", "task_submissions", "task_reviews"):
                self.refused(call("GET", f"/rest/v1/{tbl}", self.t[who]), f"{who} select {tbl}")
        before = self.detail("maya", T(5))[1]
        for res in (call("PATCH", f"/rest/v1/tasks?id=eq.{T(5)}", self.t["eli"], {"state": "accepted"}), call("DELETE", f"/rest/v1/tasks?id=eq.{T(5)}", self.t["maya"]),
                    call("POST", "/rest/v1/task_reviews", self.t["eli"], {"submission_id": "00000000-0000-4000-8000-000000000803", "decision": "accepted", "reviewer_employee_id": ELI}),
                    call("PATCH", "/rest/v1/task_submissions?revision=eq.1", self.t["eli"], {"note": "rewritten"})): self.refused(res)
        self.assertEqual(self.detail("maya", T(5))[1], before)

if __name__ == "__main__":
    unittest.main(verbosity=2)
