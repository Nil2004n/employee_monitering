#!/usr/bin/env python3
"""HTTP-level tests for screenshots (metadata AND the private objects), log findings, app/domain activity and the rating (Phase 3b increments D to F),
as ordinary identities through the local demo gateway. Object requests go to the gateway's LOCAL Storage emulation, which asks the database's row-level
security on storage.objects as the caller (the same decision Storage makes); it is not the hosted Storage service. Needs web/dev/up.sh. Synthetic data only."""
import json, unittest, urllib.error, urllib.request
from monitoring_api_test import call, login, rpc, BASE, DESIGN, SUPPORT, ELI, ANA, SID

SHOT = lambda n: f"00000000-0000-4000-8000-0000000002{n:02d}"
ELI_AUTH, ANA_AUTH = "00000000-0000-4000-8000-0000000000d2", "00000000-0000-4000-8000-0000000000d3"
OBJ = lambda auth, sess, n: f"{auth}/{SID(sess)}/{SHOT(n)}.png"

def get_object(tok, path):
    h = {"apikey": "local-demo-publishable-key"}
    if tok: h["Authorization"] = "Bearer " + tok
    req = urllib.request.Request(f"{BASE}/storage/v1/object/authenticated/evidence/{path}", headers=h)
    try:
        with urllib.request.urlopen(req, timeout=20) as r: return r.status, r.headers.get("content-type"), r.read()
    except urllib.error.HTTPError as e: return e.code, e.headers.get("content-type"), e.read()

class Evidence(unittest.TestCase):
    @classmethod
    def setUpClass(cls): cls.t = {n: login(n) for n in ("maya", "eli", "ana", "sam", "olive", "nina")}
    def refused(self, res, who=""): self.assertIn(res[0], (401, 403), f"{who}: {res}")
    def png(self, res, who=""): self.assertEqual((res[0], res[1], res[2][:8]), (200, "image/png", b"\x89PNG\r\n\x1a\n"), who)
    def hidden(self, res, who=""): self.assertIn(res[0], (401, 404), f"{who}: {res[0]}"); self.assertNotEqual(res[2][:4], b"\x89PNG", who)

    def test_01_screenshot_metadata_is_attributed_only_and_has_no_paths(self):
        s, d = rpc(self.t["maya"], "mon_screenshots", p_session=SID(1)); self.assertEqual(s, 200)
        self.assertEqual((len(d["items"]), d["excluded_unattributed"], d["more"], d["is_own"]), (6, 2, False, False))
        txt = json.dumps(d); self.assertNotIn("object_path", txt); self.assertNotIn(ELI_AUTH, txt)
        self.assertEqual({i["id"] for i in d["items"]}, {SHOT(n) for n in range(1, 7)})        # 07 (no workspace) and 08 (another workspace) are never listed
        s, p1 = rpc(self.t["maya"], "mon_screenshots", p_session=SID(1), p_limit=4); self.assertEqual((len(p1["items"]), p1["more"]), (4, True))
        s, p2 = rpc(self.t["maya"], "mon_screenshots", p_session=SID(1), p_limit=4, p_before=p1["items"][-1]["at"]); self.assertEqual((len(p2["items"]), p2["more"]), (2, False))
        for bad in (0, 49): self.assertEqual(rpc(self.t["maya"], "mon_screenshots", p_session=SID(1), p_limit=bad)[0], 400)
    def test_02_the_reference_is_given_only_for_attributed_readable_screenshots(self):
        s, ref = rpc(self.t["maya"], "mon_screenshot_ref", p_screenshot=SHOT(1)); self.assertEqual((s, ref["object_path"]), (200, OBJ(ELI_AUTH, 1, 1)))
        for n, why in ((7, "no workspace binding"), (8, "another workspace"), (11, "Ana's Support session")): self.refused(rpc(self.t["maya"], "mon_screenshot_ref", p_screenshot=SHOT(n)), why)
        self.refused(rpc(self.t["maya"], "mon_screenshot_ref", p_screenshot="99999999-9999-4999-8999-999999999999"), "nonexistent")
        self.assertEqual(rpc(self.t["sam"], "mon_screenshot_ref", p_screenshot=SHOT(11))[0], 200)      # Sam manages Support
    def test_03_the_objects_are_authorized_separately_from_the_metadata(self):
        m = self.t["maya"]
        self.png(get_object(m, OBJ(ELI_AUTH, 1, 1)), "Maya, attributed object, without ever calling the metadata API")
        self.hidden(get_object(m, OBJ(ELI_AUTH, 1, 7)), "Maya, object whose screenshot has no workspace")
        self.hidden(get_object(m, OBJ(ELI_AUTH, 1, 8)), "Maya, object whose screenshot names another workspace")
        self.hidden(get_object(m, OBJ(ANA_AUTH, 10, 11)), "Maya, Ana's Support object (Maya is only an employee there)")
        self.png(get_object(self.t["sam"], OBJ(ANA_AUTH, 10, 11)), "Sam, Ana's Support object")
        self.hidden(get_object(self.t["sam"], OBJ(ELI_AUTH, 1, 1)), "Sam, an object of a Design session")
        self.png(get_object(self.t["eli"], OBJ(ELI_AUTH, 1, 1)), "Eli, own object"); self.png(get_object(self.t["eli"], OBJ(ELI_AUTH, 1, 7)), "Eli, own object even though it is not attributed")
        self.hidden(get_object(self.t["ana"], OBJ(ELI_AUTH, 1, 1)), "peer"); self.hidden(get_object(self.t["olive"], OBJ(ELI_AUTH, 1, 1)), "other tenant"); self.hidden(get_object(self.t["nina"], OBJ(ELI_AUTH, 1, 1)), "no employee")
        self.hidden(get_object(None, OBJ(ELI_AUTH, 1, 1)), "anonymous")
        for bad in ("../../etc/passwd", f"{ELI_AUTH}/{SID(1)}/x.png", "00000000-0000-4000-8000-0000000000d2/..%2f..%2f"): self.hidden(get_object(m, bad), bad)
    def test_04_findings(self):
        s, d = rpc(self.t["maya"], "mon_findings", p_session=SID(6)); self.assertEqual(s, 200)
        self.assertEqual((d["state"], len(d["findings"]), d["windows"]["window_count"], d["windows"]["coverage_min"], d["windows"]["complete_windows"]), ("findings", 4, 3, 0.42, 2))
        self.assertEqual(d["windows"]["sources"], {"user-journal": {"AVAILABLE": 2, "UNAVAILABLE": 1}})
        self.assertEqual({(f["kind"], f["dimension"]) for f in d["findings"]}, {("observation", "device_efficiency"), ("interpretation", "device_efficiency"), ("observation", "monitoring_quality"), ("interpretation", "output")})
        self.assertEqual({f["evidence_quality"] for f in d["findings"]}, {"sufficient", "limited", "insufficient"})
        self.assertEqual(rpc(self.t["maya"], "mon_findings", p_session=SID(2))[1]["state"], "no_findings"); self.assertEqual(rpc(self.t["maya"], "mon_findings", p_session=SID(5))[1]["state"], "no_records")
        for bad in (0, 101): self.assertEqual(rpc(self.t["maya"], "mon_findings", p_session=SID(6), p_limit=bad)[0], 400)
    def test_05_activity_and_rating(self):
        s, a = rpc(self.t["maya"], "mon_activity", p_session=SID(9)); self.assertEqual(s, 200); t = a["totals"]
        self.assertEqual((t["windows"], t["below_threshold_ms"], t["idle_ms"], t["fully_observed_ms"], t["domains_enabled"]), (240, 13200000, 1200000, 14400000, True))
        self.assertEqual((a["apps"][0]["name"], a["apps"][0]["below_threshold_ms"]), ("notepad", 7200000)); self.assertEqual((a["domains"][0]["name"], a["domains"][0]["below_threshold_ms"]), ("example.org", 2880000))
        self.assertEqual(rpc(self.t["maya"], "mon_activity", p_session=SID(1))[1]["totals"]["windows"], 30); self.assertEqual(rpc(self.t["maya"], "mon_activity", p_session=SID(2))[1]["state"], "no_records")
        s, r = rpc(self.t["maya"], "mon_rating", p_session=SID(9)); self.assertEqual((r["state"], r["rating"], r["formula_version"], r["policy_version"], r["observation_coverage"], r["policy_coverage"]), ("rated", 66.667, "activity-rating/1", "demo-policy-1", 1.0, 0.8182))
        s, r = rpc(self.t["maya"], "mon_rating", p_session=SID(1)); self.assertEqual((r["state"], r["rating"], r["observation_coverage"]), ("insufficient", None, 0.0625)); self.assertIn("80%", r["reason"])
        self.assertEqual(rpc(self.t["maya"], "mon_rating", p_session=SID(2))[1]["state"], "no_rating")                  # a missing rating is not zero
    def test_06_scoped_access_for_every_identity(self):
        calls = [("mon_screenshots", {"p_session": SID(1)}), ("mon_findings", {"p_session": SID(6)}), ("mon_activity", {"p_session": SID(9)}), ("mon_rating", {"p_session": SID(9)}), ("mon_screenshot_ref", {"p_screenshot": SHOT(1)})]
        for fn, a in calls:
            for who in ("sam", "olive", "nina"): self.refused(rpc(self.t[who], fn, **a), f"{who} {fn}")                 # other-workspace manager, other tenant, no employee
            self.refused(call("POST", "/rest/v1/rpc/" + fn, None, a), "anonymous " + fn)
        for fn, a in (("mon_screenshots", {"p_session": SID(1)}), ("mon_findings", {"p_session": SID(1)}), ("mon_activity", {"p_session": SID(9)}), ("mon_rating", {"p_session": SID(9)})):
            self.refused(rpc(self.t["eli" if a["p_session"] == SID(9) else "ana"], fn, **a), "peer " + fn)               # Ana reading Eli's, Eli reading Ana's
        for fn, a in (("mon_screenshots", {"p_session": SID(10)}), ("mon_findings", {"p_session": SID(10)}), ("mon_activity", {"p_session": SID(10)}), ("mon_rating", {"p_session": SID(10)})):
            self.refused(rpc(self.t["maya"], fn, **a), "Maya (manager of Design only) -> Ana's Support session " + fn)
        self.assertEqual(rpc(self.t["sam"], "mon_screenshots", p_session=SID(10))[1]["items"][0]["id"], SHOT(11))
        self.assertEqual(rpc(self.t["eli"], "mon_screenshots", p_session=SID(1))[1]["is_own"], True)
    def test_07_direct_table_requests_stay_own_only(self):
        for tbl in ("screenshots", "analysis_windows", "analysis_findings", "activity_windows", "activity_ratings"):
            self.assertEqual(call("GET", f"/rest/v1/{tbl}", self.t["maya"]), (200, []), tbl)                                # Maya has no evidence of her own in the seed
        s, rows = call("GET", "/rest/v1/screenshots", self.t["eli"]); self.assertEqual((s, len(rows)), (200, 8))            # Eli owns all eight, including the two unattributed ones
        self.refused(call("POST", "/rest/v1/screenshots", self.t["maya"], {"id": "00000000-0000-4000-8000-0000000002ff", "session_id": SID(1), "at": "2026-03-24T09:00:00Z", "object_path": "x", "width_px": 1, "height_px": 1, "bytes": 1}), "forged insert")
        self.assertEqual(call("PATCH", f"/rest/v1/screenshots?id=eq.{SHOT(1)}", self.t["maya"], {"bytes": 1}), (200, []))

if __name__ == "__main__":
    unittest.main(verbosity=2)
