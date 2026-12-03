#!/usr/bin/env python3
"""HTTP-level access and correctness tests for the sessions/timesheet API (Phase 3b slice 1), as ordinary signed-in identities through the local
demo gateway against the local PostgreSQL. The gateway holds no authorization logic; every refusal comes from the database. Needs web/dev/up.sh.
Synthetic data only."""
import json, unittest, urllib.error, urllib.request
D = "/tmp/hub-demo"; BASE = f"http://127.0.0.1:{open(D + '/port').read().strip()}"; PW = json.load(open(D + "/passwords.json"))
DESIGN = "00000000-0000-4000-8000-0000000000b1"; SUPPORT = "00000000-0000-4000-8000-0000000000b2"; OTHER = "00000000-0000-4000-8000-0000000000b3"
MAYA, ELI, ANA, SAM, OLIVE = (f"00000000-0000-4000-8000-0000000000c{i}" for i in (1, 2, 3, 4, 5))
SID = lambda n: f"00000000-0000-4000-8000-0000000001{n:02d}"      # session n of the seed (1..13)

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
    s, b = call("POST", "/auth/v1/token?grant_type=password", None, {"email": f"{name}@example.test", "password": PW[f"{name}@example.test"]}); assert s == 200; return b["access_token"]
def rpc(tok, fn, **a): return call("POST", "/rest/v1/rpc/" + fn, tok, a)
def sessions(tok, ws, emp, **kw): return rpc(tok, "mon_sessions", p_workspace=ws, p_employee=emp, **kw)

class Monitoring(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
        cls.snap = {n: call("GET", "/rest/v1/work_sessions", cls.t[n])[1] for n in ("maya", "eli", "ana")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")

    # ---- correctness of the numbers (manager view of Eli in Design, Berlin)
    def test_01_the_hard_time_cases(self):
        s, rows = sessions(self.t["maya"], DESIGN, ELI); self.assertEqual(s, 200); by = {r["session_id"]: r for r in rows}
        self.assertEqual(len(rows), 8)
        got = lambda n: (by[SID(n)]["work_ms"], by[SID(n)]["break_ms"], by[SID(n)]["interruption_ms"], by[SID(n)]["unknown_interruptions"], by[SID(n)]["state"])
        self.assertEqual(got(1), (28800000, 0, 0, 0, "completed"))                  # normal 8 h
        self.assertEqual(got(2), (26400000, 2700000, 0, 0, "completed"))            # 7 h 20 min work, 45 min break
        self.assertEqual(got(3), (9900000, 0, 0, 0, "completed"))                   # across local midnight
        self.assertEqual(got(4), (14400000, 0, 0, 0, "completed"))                  # DST day: 4 h real time
        self.assertEqual(got(5), (0, 0, 0, 0, "open"))                              # unfinished: nothing invented
        self.assertEqual(got(6), (25200000, 0, 3600000, 0, "completed"))            # known interruption excluded
        self.assertEqual(got(7), (28800000, 0, 0, 1, "completed"))                  # unknown interruption: flagged, not deducted
        self.assertIsNone(by[SID(5)]["clock_out_at"])
        self.assertEqual((by[SID(6)]["sample_count"], by[SID(6)]["sampled_minutes"], by[SID(6)]["work_minutes"]), (60, 60, 420))   # sparse coverage, same 7 h
        self.assertEqual((by[SID(5)]["sample_count"], by[SID(5)]["sampled_minutes"]), (0, 0))
        self.assertTrue(all(r["received_at"] and r["received_at"] != r["clock_in_at"] for r in rows))
        self.assertEqual({r["session_id"]: r["device_label"] for r in rows if r["device_label"] != "synthetic-eli-laptop"}, {SID(14): "synthetic-eli-desktop"}); self.assertFalse(any(r["is_own"] for r in rows))
    def test_02_timesheet_in_workspace_days(self):
        s, days = rpc(self.t["maya"], "mon_timesheet", p_workspace=DESIGN, p_employee=ELI, p_from="2026-03-24", p_to="2026-04-02")
        self.assertEqual(s, 200)
        self.assertEqual({d["day"]: (d["work_ms"], d["break_ms"], d["interruption_ms"], d["sessions"], d["open_sessions"], d["unknown_interruptions"]) for d in days}, {
            "2026-03-24": (28800000, 0, 0, 1, 0, 0), "2026-03-25": (26400000, 2700000, 0, 1, 0, 0), "2026-03-26": (5400000, 0, 0, 1, 0, 0), "2026-03-27": (4500000, 0, 0, 1, 0, 0),
            "2026-03-29": (21600000, 0, 0, 2, 0, 0), "2026-03-30": (3600000, 0, 0, 2, 1, 0), "2026-03-31": (25200000, 0, 3600000, 1, 0, 0), "2026-04-01": (28800000, 0, 0, 1, 0, 1)})
        self.assertNotIn("2026-03-28", {d["day"] for d in days})                        # no records: absent, not a zero row
    def test_03_workspaces_have_their_own_timezone(self):
        self.assertEqual(rpc(self.t["maya"], "mon_workspace_context", p_workspace=DESIGN)[1][0]["timezone"], "Europe/Berlin")
        c = rpc(self.t["sam"], "mon_workspace_context", p_workspace=SUPPORT)[1][0]; self.assertEqual((c["timezone"], c["is_manager"]), ("America/New_York", True))
        s, d = rpc(self.t["sam"], "mon_timesheet", p_workspace=SUPPORT, p_employee=ANA, p_from="2026-03-24", p_to="2026-03-24"); self.assertEqual((s, [(x["day"], x["work_ms"]) for x in d]), (200, [("2026-03-24", 14400000)]))
    def test_04_detail_shows_events_and_hides_the_break_note_from_managers(self):
        s, d = rpc(self.t["maya"], "mon_session_detail", p_session=SID(2)); self.assertEqual(s, 200)
        self.assertEqual([e["type"] for e in d["events"]], ["CLOCK_IN", "BREAK_START", "RESUME", "CLOCK_OUT"]); self.assertEqual([e["reason"] for e in d["events"]], [None] * 4)
        self.assertEqual((d["totals"]["work_ms"], d["totals"]["break_ms"], d["timezone"], d["is_own"]), (26400000, 2700000, "Europe/Berlin", False))
        s, own = rpc(self.t["eli"], "mon_session_detail", p_session=SID(2)); self.assertEqual([e["reason"] for e in own["events"]][1], "Lunch"); self.assertTrue(own["is_own"])
        s, d6 = rpc(self.t["maya"], "mon_session_detail", p_session=SID(6)); self.assertTrue(any(e["type"] == "RECOVERY_ACK" and "interrupted after 2026-03-31" in (e["reason"] or "") for e in d6["events"]))
        s, d3 = rpc(self.t["maya"], "mon_session_detail", p_session=SID(3)); self.assertEqual([(x["day"], x["work_ms"]) for x in d3["days"]], [("2026-03-26", 5400000), ("2026-03-27", 4500000)])
        self.assertNotIn("object_path", json.dumps(d)); self.assertNotIn("device_id", d)
    def test_05_pagination_and_bounds(self):
        m = self.t["maya"]; s, p1 = sessions(m, DESIGN, ELI, p_limit=2); self.assertEqual([r["session_id"] for r in p1], [SID(7), SID(6)])
        s, p2 = sessions(m, DESIGN, ELI, p_limit=2, p_before=p1[-1]["clock_in_at"]); self.assertEqual([r["session_id"] for r in p2], [SID(5), SID(14)])
        s, f = sessions(m, DESIGN, ELI, p_from="2026-03-25", p_to="2026-03-27"); self.assertEqual(sorted(r["session_id"] for r in f), [SID(2), SID(3)])
        for bad in (0, 101, -1): self.assertEqual(sessions(m, DESIGN, ELI, p_limit=bad)[0], 400)
        self.assertEqual(sessions(m, DESIGN, ELI, p_from="2026-01-01", p_to="2026-06-01")[0], 400)
        self.assertEqual(rpc(m, "mon_timesheet", p_workspace=DESIGN, p_employee=ELI, p_from="2026-01-01", p_to="2026-03-31")[0], 400)

    # ---- scoped access
    def test_10_manager_reads_only_what_the_record_workspace_allows(self):
        m = self.t["maya"]                                                               # manager of Design, employee in Support
        self.assertEqual(sessions(m, DESIGN, ANA)[0], 200); self.assertEqual(len(sessions(m, DESIGN, ANA)[1]), 2)     # Ana's Design sessions
        self.refused(sessions(m, SUPPORT, ANA), "Maya is only an employee in Support"); self.refused(sessions(m, SUPPORT, SAM), "Support's manager, through Support")
        self.refused(rpc(m, "mon_session_detail", p_session=SID(10)), "Ana's Support session"); self.refused(rpc(m, "mon_session_detail", p_session=SID(13)), "Sam's Support session")
        self.assertEqual(len(sessions(m, SUPPORT, MAYA)[1]), 1); self.assertEqual(len(sessions(m, DESIGN, MAYA)[1]), 1)       # own records in both
        self.refused(sessions(m, DESIGN, SAM), "Sam is not a member of Design"); self.refused(sessions(m, DESIGN, OLIVE), "another tenant")
    def test_11_a_manager_does_not_get_the_whole_history_of_a_shared_employee(self):
        sam = self.t["sam"]; s, rows = sessions(sam, SUPPORT, ANA); ids = {r["session_id"] for r in rows}
        self.assertEqual((s, ids), (200, {SID(10)}))                                    # only the session recorded in Support
        self.refused(sessions(sam, DESIGN, ANA), "naming Design"); self.refused(rpc(sam, "mon_session_detail", p_session=SID(8)), "Ana's Design session by id")
        self.refused(rpc(sam, "mon_session_detail", p_session=SID(1)), "Eli's Design session by id"); self.refused(rpc(sam, "mon_timesheet", p_workspace=DESIGN, p_employee=ANA, p_from="2026-03-24", p_to="2026-03-25"))
        self.assertEqual(len(sessions(sam, SUPPORT, MAYA)[1]), 1)                       # Maya's Support session, not her Design one
    def test_20_employee_reads_only_their_own(self):
        e = self.t["eli"]; s, rows = sessions(e, DESIGN, ELI); self.assertEqual((s, len(rows), all(r["is_own"] for r in rows)), (200, 8, True))
        for who, emp in (("peer Ana", ANA), ("manager Maya", MAYA)): self.refused(sessions(e, DESIGN, emp), who)
        self.refused(rpc(e, "mon_session_detail", p_session=SID(8)), "Ana's session by id"); self.refused(rpc(e, "mon_session_detail", p_session=SID(11)), "Maya's session by id")
        self.refused(rpc(e, "mon_timesheet", p_workspace=DESIGN, p_employee=ANA, p_from="2026-03-24", p_to="2026-03-25"))
        self.refused(rpc(e, "mon_workspace_context", p_workspace=SUPPORT), "Eli is not in Support"); self.refused(sessions(e, SUPPORT, ANA), "Ana through Support")
    def test_21_ana_reads_her_own_records_in_both_workspaces(self):
        a = self.t["ana"]; self.assertEqual(len(sessions(a, DESIGN, ANA)[1]), 2); self.assertEqual(len(sessions(a, SUPPORT, ANA)[1]), 1)
        self.refused(sessions(a, DESIGN, ELI), "peer"); self.refused(sessions(a, SUPPORT, SAM), "Support's manager")
    def test_30_outsiders_anonymous_and_forged_tokens(self):
        for name in ("olive", "nina"):
            t = self.t[name]
            for res in (sessions(t, DESIGN, ELI), rpc(t, "mon_session_detail", p_session=SID(1)), rpc(t, "mon_workspace_context", p_workspace=DESIGN), rpc(t, "mon_timesheet", p_workspace=DESIGN, p_employee=ELI, p_from="2026-03-24", p_to="2026-03-25")): self.refused(res, name)
        for fn, a in (("mon_workspace_context", {"p_workspace": DESIGN}), ("mon_sessions", {"p_workspace": DESIGN, "p_employee": ELI}), ("mon_session_detail", {"p_session": SID(1)}), ("mon_timesheet", {"p_workspace": DESIGN, "p_employee": ELI, "p_from": "2026-03-24", "p_to": "2026-03-25"})):
            self.refused(call("POST", "/rest/v1/rpc/" + fn, None, a), "anonymous " + fn)
        t = self.t["maya"]; bad = t[:-3] + ("AAA" if not t.endswith("AAA") else "BBB"); self.refused(sessions(bad, DESIGN, ELI), "tampered token")
        self.refused(rpc(self.t["maya"], "mon_session_detail", p_session="99999999-9999-4999-8999-999999999999"), "nonexistent id (same answer)")
    def test_40_direct_table_requests_stay_own_only(self):
        m = self.t["maya"]
        for tbl in ("work_sessions", "session_events", "telemetry_samples", "devices"):
            s, rows = call("GET", f"/rest/v1/{tbl}", m); self.assertEqual(s, 200)
            if tbl == "work_sessions": self.assertEqual({r["id"] for r in rows}, {SID(11), SID(12)}, tbl)
            if tbl == "telemetry_samples": self.assertEqual(rows, [], tbl)
            if tbl == "devices": self.assertEqual({r["hostname"] for r in rows}, {"synthetic-maya-laptop"}, tbl)
        self.assertEqual(call("GET", f"/rest/v1/work_sessions?id=eq.{SID(1)}", m), (200, []))     # Eli's session by id, directly
        self.assertEqual(call("GET", "/rest/v1/devices?hostname=eq.synthetic-eli-laptop", m), (200, []))
        self.assertEqual(call("GET", f"/rest/v1/session_events?session_id=eq.{SID(2)}", m), (200, []))
    def test_41_no_view_can_change_a_session(self):
        m = self.t["maya"]; before = call("GET", "/rest/v1/work_sessions", self.t["eli"])[1]
        self.assertEqual(call("PATCH", f"/rest/v1/work_sessions?id=eq.{SID(1)}", m, {"clock_out_at": "2026-03-24T20:00:00Z"}), (200, []))
        self.refused(call("DELETE", f"/rest/v1/work_sessions?id=eq.{SID(1)}", m)); self.refused(call("POST", "/rest/v1/session_events", m, {"session_id": SID(1), "type": "CLOCK_OUT", "at": "2026-03-24T21:00:00Z"}))
        self.refused(call("POST", "/rest/v1/work_sessions", m, {"id": "00000000-0000-4000-8000-0000000001ff", "tenant_id": "00000000-0000-4000-8000-0000000000a1", "workspace_id": DESIGN, "employee_id": ELI, "device_id": "00000000-0000-4000-8000-0000000000f1", "clock_in_at": "2026-04-02T07:00:00Z"}))
        self.assertEqual(call("GET", "/rest/v1/work_sessions", self.t["eli"])[1], before)
        self.assertEqual(call("GET", "/rest/v1/work_sessions", self.t["maya"])[1], self.snap["maya"])
        for fn in ("start_session", "clock_in", "clock_out", "resume_session", "recover_session"): self.assertEqual(rpc(m, fn)[0], 404)

if __name__ == "__main__":
    unittest.main(verbosity=2)
