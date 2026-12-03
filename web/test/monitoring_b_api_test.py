#!/usr/bin/env python3
"""HTTP-level tests for CPU/RAM series, probe observations and device context (Phase 3b increments B and C), as ordinary identities through the local
demo gateway. The database decides every refusal. Needs web/dev/up.sh. Synthetic data only."""
import json, unittest
from monitoring_api_test import call, login, rpc, DESIGN, SUPPORT, ELI, ANA, SAM, SID

class B(unittest.TestCase):
    @classmethod
    def setUpClass(cls): cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")

    def test_01_series_with_honest_gaps(self):
        s, d = rpc(self.t["maya"], "mon_telemetry", p_session=SID(2), p_buckets=96); self.assertEqual(s, 200)
        self.assertEqual((d["state"], d["sample_count"], d["bucket_ms"], d["cpu_unavailable_samples"], d["head_gap_ms"], d["tail_gap_ms"]), ("ok", 375, 360000, 11, 0, 2160000))
        self.assertEqual(sum(p["n"] for p in d["points"]), 375)                                   # every sample accounted for, none invented
        starts = {p["t"][11:16] for p in d["points"]}                                             # UTC wall times are rendered in the server zone; compare instants instead
        from datetime import datetime
        inst = {datetime.fromisoformat(p["t"]).strftime("%H:%M") for p in d["points"]}
        for hole in ("09:18", "09:24", "09:30", "09:36"): self.assertNotIn(hole, inst, "the 09:15-09:44 hole must be absent, not zero")
        self.assertEqual([b["kind"] for b in d["breaks"]], ["break"])
        nulls = [p for p in d["points"] if p["cpu_n"] == 0]; self.assertTrue(nulls and all(p["cpu_avg"] is None for p in nulls))   # unavailable CPU is null, never 0
        self.assertTrue(all(p["cpu_avg"] is None or p["cpu_avg"] > 0 for p in d["points"]))
        self.assertFalse(d["is_own"]); self.assertEqual(rpc(self.t["eli"], "mon_telemetry", p_session=SID(2))[1]["is_own"], True)
    def test_02_no_records_and_open_session(self):
        self.assertEqual(rpc(self.t["maya"], "mon_telemetry", p_session=SID(5))[1]["state"], "no_records")         # the unfinished session has no samples: a gap, not zero
        d = rpc(self.t["maya"], "mon_telemetry", p_session=SID(1))[1]; self.assertEqual((d["sample_count"], d["head_gap_ms"]), (30, 0)); self.assertGreater(d["tail_gap_ms"], 7 * 3600000)
    def test_03_bounds(self):
        for n in (0, 241, -1): self.assertEqual(rpc(self.t["maya"], "mon_telemetry", p_session=SID(2), p_buckets=n)[0], 400)
        for n in (0, 101): self.assertEqual(rpc(self.t["maya"], "mon_observations", p_session=SID(2), p_limit=n)[0], 400)
    def test_04_probe_detail_is_minimised_for_managers(self):
        s, obs = rpc(self.t["maya"], "mon_observations", p_session=SID(2), p_limit=50); self.assertEqual((s, len(obs)), (200, 7))
        txt = json.dumps(obs)
        for leak in ("synthetic-editor", "synthetic-browser", "private-browser", "52.52", "13.405", "established_tcp"): self.assertNotIn(leak, txt, leak)
        p = [o for o in obs if o["kind"] == "processes"][0]["summary"]; self.assertIn("own_process_count", p); self.assertIn("top_cpu_pct_of_one_core", p)
        self.assertEqual([o["summary"] for o in obs if o["kind"] == "location"], [{}])
        s, own = rpc(self.t["eli"], "mon_observations", p_session=SID(2), p_limit=50); otxt = json.dumps(own)
        for seen in ("synthetic-editor", "private-browser", "52.52"): self.assertIn(seen, otxt, seen)
        self.assertEqual({o["status"] for o in obs}, {"OK", "UNSUPPORTED", "FAILED"})
    def test_05_stale_unsupported_failed_are_distinct(self):
        s, d = rpc(self.t["maya"], "mon_probe_summary", p_session=SID(2)); self.assertEqual(s, 200)
        self.assertEqual((d["processes"]["ok"], d["processes"]["tail_gap_ms"]), (3, 5700000))              # last OK reading 14:30, clock-out 16:05
        self.assertEqual((d["gpu"]["unsupported"], d["gpu"]["last_ok_at"], d["gpu"]["tail_gap_ms"]), (1, None, None))
        self.assertEqual((d["network"]["ok"], d["network"]["failed"]), (1, 1))
        s, p1 = rpc(self.t["maya"], "mon_observations", p_session=SID(2), p_limit=3); s, p2 = rpc(self.t["maya"], "mon_observations", p_session=SID(2), p_limit=3, p_before=p1[-1]["at"])
        self.assertEqual(len(p1) + len(p2), 6); self.assertTrue(all(a["at"] > b["at"] for a, b in zip(p1 + p2, (p1 + p2)[1:])))
    def test_06_device_context_is_limited_to_the_workspace(self):
        s, d = rpc(self.t["maya"], "mon_devices", p_workspace=DESIGN, p_employee=ELI); self.assertEqual({(x["hostname"], x["sessions"]) for x in d}, {("synthetic-eli-laptop", 7), ("synthetic-eli-desktop", 1)})
        s, d = rpc(self.t["maya"], "mon_devices", p_workspace=DESIGN, p_employee=ANA); self.assertEqual({x["hostname"] for x in d}, {"synthetic-ana-desktop"})     # not her Support laptop
        s, d = rpc(self.t["sam"], "mon_devices", p_workspace=SUPPORT, p_employee=ANA); self.assertEqual({x["hostname"] for x in d}, {"synthetic-ana-laptop"})        # not her Design desktop
        self.refused(rpc(self.t["sam"], "mon_devices", p_workspace=DESIGN, p_employee=ANA), "Sam is not in Design"); self.refused(rpc(self.t["eli"], "mon_devices", p_workspace=DESIGN, p_employee=ANA), "peer")
        self.assertEqual(call("GET", "/rest/v1/devices", self.t["maya"])[1], [{**r} for r in call("GET", "/rest/v1/devices", self.t["maya"])[1]]); self.assertEqual({r["hostname"] for r in call("GET", "/rest/v1/devices", self.t["maya"])[1]}, {"synthetic-maya-laptop"})
    def test_07_scoped_access_for_every_identity(self):
        for fn, a in (("mon_telemetry", {"p_session": SID(2)}), ("mon_observations", {"p_session": SID(2)}), ("mon_probe_summary", {"p_session": SID(2)})):
            for who in ("ana", "sam", "olive", "nina"): self.refused(rpc(self.t[who], fn, **a), f"{who} {fn}")            # peer, other-workspace manager, other tenant, no employee
            self.refused(call("POST", "/rest/v1/rpc/" + fn, None, a), "anonymous " + fn)
            self.refused(rpc(self.t["maya"], fn, p_session=SID(10)), "Maya (employee in Support) -> Ana's Support session")      # manager rights do not carry into Support
            self.refused(rpc(self.t["maya"], fn, p_session="99999999-9999-4999-8999-999999999999"), "nonexistent")
        self.assertEqual(rpc(self.t["sam"], "mon_telemetry", p_session=SID(10))[1]["state"], "no_records")                   # Sam manages Support: allowed, and honestly empty
        for tbl in ("telemetry_samples", "observations"):
            self.assertEqual(call("GET", f"/rest/v1/{tbl}?session_id=eq.{SID(2)}", self.t["maya"]), (200, []), tbl)           # direct table access still own-only
        self.refused(call("POST", "/rest/v1/observations", self.t["maya"], {"id": "00000000-0000-4000-8000-0000000001ff", "session_id": SID(2), "at": "2026-03-25T10:00:00Z", "kind": "gpu", "status": "OK"}))

if __name__ == "__main__":
    unittest.main(verbosity=2)
