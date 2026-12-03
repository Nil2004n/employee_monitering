package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** The documented formula, denominators, thresholds, precedence and stored inputs. Synthetic windows and policy. */
class RatingEngineTest {
    static final long MIN = 60_000;

    static RatingPolicy policy() throws Exception {
        return RatingPolicy.parse("{\"policyVersion\":\"synthetic-1\",\"source\":\"synthetic-local\",\"workspace\":\"*\","
                + "\"defaults\":{\"apps\":{\"code\":\"productive\",\"chat\":\"neutral\",\"games\":\"unproductive\",\"chromium\":\"neutral\"},"
                + "\"domains\":{\"github.com\":\"productive\",\"video.example\":\"unproductive\"}},"
                + "\"roles\":{\"designer\":{\"apps\":{\"figma\":\"productive\",\"chat\":\"productive\"},\"domains\":{}}}}");
    }

    /** One full-minute window with both signals on; apps maps id -> below-threshold ms. */
    static ActivityWindow win(Map<String, Long> apps, Map<String, Long> domains, List<String> browsers, long idle,
                              long fully, long unknown) {
        Map<String, long[]> a = new TreeMap<>();
        apps.forEach((k, v) -> a.put(k, new long[] {v, 0, 0}));
        Map<String, long[]> d = new TreeMap<>();
        domains.forEach((k, v) -> d.put(k, new long[] {v, 0, 0}));
        long below = apps.values().stream().mapToLong(Long::longValue).sum();
        return new ActivityWindow("w" + System.nanoTime(), "s", 0, MIN, false, null, true, true, below, idle, unknown, 0,
                fully, a, true, 0, d, browsers, "ok", "xprintidle", "ok", "xprop", 300_000, 2_000, ActivityWindow.VERSION);
    }

    static RatingEngine.Rating rate(List<ActivityWindow> ws, long eligible, String role) throws Exception {
        return RatingEngine.compute("s", ws, eligible, policy(), role, 1);
    }

    @Test
    void theFormulaIsProductiveOverProductivePlusNeutralPlusUnproductiveOnly() throws Exception {
        // 30 s code (productive), 10 s chat (neutral), 10 s games (unproductive), 6 s idle, 4 s unmapped app.
        ActivityWindow w = win(Map.of("code", 30_000L, "chat", 10_000L, "games", 10_000L, "mystery", 4_000L), Map.of(),
                List.of(), 6_000, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(w, w, w, w, w), 5 * MIN, "employee");
        assertTrue(r.rated(), r.reason());
        assertEquals(100.0 * 150_000 / 250_000, r.rating(), 1e-9, "100 x productive / (productive + neutral + unproductive)");
        assertEquals(150_000, r.productiveMs());
        assertEquals(50_000, r.neutralMs());
        assertEquals(50_000, r.unproductiveMs());
        assertEquals(20_000, r.uncategorizedMs(), "uncategorized time is not in the denominator");
        assertEquals(30_000, r.idleMs(), "idle time is not in the denominator");
        assertEquals(250_000, r.denominatorMs());
        assertEquals("activity-rating/1", r.formulaVersion());
        assertEquals("synthetic-1", r.policyVersion());
        assertEquals("employee", r.role());
        assertEquals(1.0, r.observationCoverage(), 1e-9);
        assertEquals(250_000.0 / 270_000, r.policyCoverage(), 1e-9);
    }

    /** One window of the given length whose categorized active time is all 'code' (productive) plus uncategorized time. */
    static ActivityWindow exact(long lengthMs, long codeMs, long mysteryMs, long fullyObservedMs) {
        Map<String, long[]> a = new TreeMap<>();
        if (codeMs > 0) {
            a.put("code", new long[] {codeMs, 0, 0});
        }
        if (mysteryMs > 0) {
            a.put("mystery", new long[] {mysteryMs, 0, 0});
        }
        return new ActivityWindow("x" + System.nanoTime(), "s", 0, lengthMs, false, null, true, true, codeMs + mysteryMs, 0, 0,
                0, fullyObservedMs, a, false, 0, new TreeMap<>(), List.of(), "ok", "xprintidle", "ok", "xprop", 300_000, 2_000,
                ActivityWindow.VERSION);
    }

    @Test
    void theEightyPercentBoundaryIsDecidedOnExactMillisecondsNotOnRoundedCoverage() throws Exception {
        // Exactly 80 % observed and exactly 80 % categorized: rated.
        RatingEngine.Rating on = rate(List.of(exact(100_000, 40_000, 10_000, 80_000)), 100_000, "employee");
        assertTrue(on.rated(), on.reason());
        assertEquals(0.8, on.observationCoverage(), 1e-12);
        assertEquals(0.8, on.policyCoverage(), 1e-12);
        // 79,999 of 100,000 observed: the coverage ROUNDS to 0.8000 for storage but is below the floor: insufficient.
        RatingEngine.Rating obs = rate(List.of(exact(100_000, 40_000, 0, 79_999)), 100_000, "employee");
        assertFalse(obs.rated());
        assertEquals(0.8000, Math.round(obs.observationCoverage() * 10_000) / 10_000.0, 1e-12, "it displays as 80.0%");
        assertTrue(obs.reason().contains("eligible running time"));
        // 39,999 categorized of 50,000 active (79.998 %): also insufficient although it rounds to 80.00 %.
        RatingEngine.Rating pol = rate(List.of(exact(100_000, 39_999, 10_001, 100_000)), 100_000, "employee");
        assertFalse(pol.rated());
        assertEquals(0.8000, Math.round(pol.policyCoverage() * 10_000) / 10_000.0, 1e-12);
        assertTrue(pol.reason().contains("categorized by the policy"));
    }

    @Test
    void breaksAndUnknownTimeAreNeverInTheDenominator() throws Exception {
        // A 10-minute session of which 2 minutes were a break: eligible running time is 8 minutes.
        ActivityWindow w = win(Map.of("code", 50_000L), Map.of(), List.of(), 0, 55_000, 5_000);
        List<ActivityWindow> ws = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ws.add(w);
        }
        RatingEngine.Rating r = rate(ws, 8 * MIN, "employee");
        assertEquals(400_000, r.denominatorMs());
        assertEquals(100.0, r.rating(), 1e-9);
        assertEquals(8 * MIN - 8 * 55_000, r.uncoveredMs());
    }

    @Test
    void lowObservationCoverageGivesInsufficientDataNotANumber() throws Exception {
        ActivityWindow w = win(Map.of("code", 50_000L), Map.of(), List.of(), 0, 55_000, 0);
        RatingEngine.Rating r = rate(List.of(w, w), 5 * MIN, "employee"); // 110 s observed of 300 s
        assertFalse(r.rated());
        assertNull(r.rating());
        assertEquals("insufficient", r.status());
        assertTrue(r.reason().contains("80% of eligible running time"));
        assertTrue(r.observationCoverage() < 0.8);
        assertTrue(r.describe().contains("insufficient data"));
        assertEquals(100_000, r.productiveMs(), "the inputs are still recorded beside the missing rating");
    }

    @Test
    void lowPolicyCoverageGivesInsufficientDataEvenWithFullObservation() throws Exception {
        ActivityWindow w = win(Map.of("code", 20_000L, "mystery", 40_000L), Map.of(), List.of(), 0, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(w), MIN, "employee");
        assertFalse(r.rated());
        assertTrue(r.reason().contains("categorized by the policy"));
        assertEquals(1.0, r.observationCoverage(), 1e-9);
        assertEquals(20_000.0 / 60_000, r.policyCoverage(), 1e-9);
    }

    @Test
    void noDenominatorAndNothingObservedAreInsufficient() throws Exception {
        ActivityWindow idleOnly = win(Map.of(), Map.of(), List.of(), 60_000, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(idleOnly), MIN, "employee");
        assertFalse(r.rated());
        assertTrue(r.reason().contains("no categorized, observed active time"));
        assertNull(r.policyCoverage(), "no active time: policy coverage is undefined, not zero");
        assertFalse(rate(List.of(), MIN, "employee").rated());
        assertFalse(rate(List.of(idleOnly), 0, "employee").rated());
    }

    @Test
    void anExplicitDomainRuleBeatsTheBrowserAppRuleAndAddsNoTime() throws Exception {
        // 60 s in chromium (neutral app rule): 30 s on github.com (productive), 20 s on video.example (unproductive),
        // 10 s on an unruled domain or no domain: those 10 s keep the browser-app rule (neutral).
        ActivityWindow w = win(Map.of("chromium", 60_000L), Map.of("github.com", 30_000L, "video.example", 20_000L,
                "news.example", 5_000L), List.of("chromium"), 0, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(w), MIN, "employee");
        assertTrue(r.rated(), r.reason());
        assertEquals(30_000, r.productiveMs());
        assertEquals(10_000, r.neutralMs(), "the 5 s unruled domain plus the 5 s without a domain stay with the app rule");
        assertEquals(20_000, r.unproductiveMs());
        assertEquals(60_000, r.denominatorMs() + r.uncategorizedMs(), "the domain refinement added no time");
        assertEquals(50.0, r.rating(), 1e-9);
    }

    @Test
    void anUnapprovedBrowserIsUncategorizedUntilADomainRuleApplies() throws Exception {
        ActivityWindow w = win(Map.of("OTHER", 60_000L), Map.of("github.com", 40_000L), List.of("OTHER"), 0, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(w), MIN, "employee");
        assertEquals(40_000, r.productiveMs());
        assertEquals(20_000, r.uncategorizedMs());
        assertFalse(r.rated(), "only 67% of active time is categorized");
    }

    @Test
    void roleOverridesBeatWorkspaceDefaultsAndAreRecorded() throws Exception {
        ActivityWindow w = win(Map.of("chat", 30_000L, "figma", 30_000L), Map.of(), List.of(), 0, 60_000, 0);
        RatingEngine.Rating plain = rate(List.of(w), MIN, "employee");
        RatingEngine.Rating designer = rate(List.of(w), MIN, "designer");
        assertEquals(0, plain.productiveMs(), "default: chat is neutral, figma has no rule");
        assertFalse(plain.rated(), "figma is uncategorized for an employee");
        assertEquals(60_000, designer.productiveMs(), "designer overrides chat and adds figma");
        assertEquals("designer", designer.role());
        assertEquals(100.0, designer.rating(), 1e-9);
    }

    @Test
    void everythingIsUncategorizedWithoutARuleThereIsNoBuiltInList() throws Exception {
        RatingPolicy empty = RatingPolicy.parse("{\"policyVersion\":\"empty-1\",\"source\":\"synthetic-local\"}");
        ActivityWindow w = win(Map.of("code", 60_000L, "games", 10_000L), Map.of("github.com", 10_000L), List.of("chromium"),
                0, 70_000, 0);
        RatingEngine.Rating r = RatingEngine.compute("s", List.of(w), 70_000, empty, "employee", 1);
        assertEquals(0, r.denominatorMs());
        assertEquals(70_000, r.uncategorizedMs());
        assertFalse(r.rated());
    }

    @Test
    void windowsWithoutBothSignalsAreNotRated() throws Exception {
        ActivityWindow w = win(Map.of("code", 60_000L), Map.of(), List.of(), 0, 60_000, 0);
        ActivityWindow noApps = new ActivityWindow(w.id(), "s", 0, MIN, false, null, true, false, 60_000, 0, 0, 0, 60_000,
                Map.of(), false, 0, Map.of(), List.of(), "ok", "x", "off", "off", 300_000, 2_000, ActivityWindow.VERSION);
        RatingEngine.Rating r = rate(List.of(noApps), MIN, "employee");
        assertEquals(0, r.observedMs());
        assertFalse(r.rated());
    }

    @Test
    void runningTimeExcludesBreaks() {
        com.keyring.agent.Session s = new com.keyring.agent.Session("s", "W", "e", 1_000, 1_000 + 10 * MIN,
                com.keyring.agent.SessionState.CLOCKED_OUT, null, null, List.of(
                new com.keyring.agent.SessionEvent("1", "CLOCK_IN", 1_000, null),
                new com.keyring.agent.SessionEvent("2", "BREAK_START", 1_000 + 3 * MIN, "tea"),
                new com.keyring.agent.SessionEvent("3", "RESUME", 1_000 + 5 * MIN, null),
                new com.keyring.agent.SessionEvent("4", "CLOCK_OUT", 1_000 + 10 * MIN, null)));
        assertEquals(8 * MIN, RatingEngine.runningMs(s));
    }

    @Test
    void theRecordRoundTripsAndIsLabelledAsAnActivityBasedRating() throws Exception {
        ActivityWindow w = win(Map.of("code", 60_000L), Map.of(), List.of(), 0, 60_000, 0);
        RatingEngine.Rating r = rate(List.of(w), MIN, "employee");
        assertEquals(r.toJson(), RatingEngine.Rating.fromJson(r.toJson()).toJson());
        assertTrue(r.toJson().contains("\"label\":\"activity-based rating\""));
        assertTrue(r.describe().contains("not output, not performance"));
        assertFalse(r.toJson().toLowerCase().contains("rank"));
    }
}
