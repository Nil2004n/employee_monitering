package com.keyring.analysis;

import com.keyring.collect.TelemetrySample;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AnalysisEngineTest {
    static final long T0 = 1_796_000_020_000L; // 40 s into a minute of the synthetic clock (window ends 20 s later)
    static final long MIN = 60_000;
    static final long BASE = (T0 / MIN) * MIN;
    static final Map<String, SourceHealth> OK = Map.of("user-journal", SourceHealth.ok());

    private final AnalysisOptions opts = AnalysisOptions.defaults();

    private AnalysisEngine engine() {
        return new AnalysisEngine("sess-1", T0, 0, Set.of("user-journal"), opts);
    }

    private static LogEvent ev(String cat, long at, String who, String dedup) {
        return new LogEvent(at, "user-journal", cat, "error", who, null, dedup);
    }

    private static TelemetrySample mem(long at, double usedPct) {
        return new TelemetrySample("s" + at, "sess-1", at, 0.1, 1000L, 1000L - (long) (usedPct * 10), (long) (usedPct * 10), null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> counts(WindowRecord w) {
        return (Map<String, Integer>) w.measurements().get("events");
    }

    /** Runs the clock forward in 5 s polls, all sources healthy. */
    private static void run(AnalysisEngine e, long from, long to) {
        for (long t = from + 5_000; t <= to; t += 5_000) {
            e.tick(t, (t - T0) * 1_000_000L, OK);
        }
    }

    @Test
    void windowsAreAlignedAndIdsAreStable() {
        AnalysisEngine e = engine();
        run(e, T0, BASE + MIN + 5_000);
        List<WindowRecord> done = e.advance(BASE + MIN + 5_000);
        assertEquals(1, done.size());
        assertEquals(T0, done.get(0).start());
        assertEquals(BASE + MIN, done.get(0).end());
        assertFalse(done.get(0).partial());
        AnalysisEngine again = engine();
        run(again, T0, BASE + MIN + 5_000);
        assertEquals(done.get(0).id(), again.advance(BASE + MIN + 5_000).get(0).id(), "same input, same id");
        assertEquals(BASE + MIN, e.windowStart());
    }

    @Test
    void duplicatesAndReplaysAreCountedOnce() {
        AnalysisEngine e = engine();
        LogEvent crash = ev("APP_CRASH", T0 + 1000, "app", "k1");
        e.events(List.of(crash, crash), T0 + 2000);
        e.events(List.of(crash), T0 + 3000); // checkpoint replay
        WindowRecord w = e.live(T0 + 5000, "x");
        assertEquals(1, counts(w).get("APP_CRASH"));
        assertEquals(2, w.measurements().get("duplicate_events"));
    }

    @Test
    void aFailedSaveIsRolledBackSoTheReReadEventsCountOnce() {
        AnalysisEngine e = engine();
        Object mark = e.mark();
        e.events(List.of(ev("APP_CRASH", T0 + 1000, "app", "k1")), T0 + 2000);
        e.sample(mem(T0 + 1000, 95));
        e.rollback(mark);
        assertNull(counts(e.live(T0 + 3000, "x")).get("APP_CRASH"));
        e.events(List.of(ev("APP_CRASH", T0 + 1000, "app", "k1")), T0 + 4000); // read again
        assertEquals(1, counts(e.live(T0 + 5000, "x")).get("APP_CRASH"));
        assertEquals(0, e.live(T0 + 5000, "x").measurements().get("duplicate_events"));
    }

    @Test
    void lateAndFutureEventsAreHandledExplicitly() {
        AnalysisEngine e = engine();
        run(e, T0, BASE + MIN + 10_000);
        e.advance(BASE + MIN + 10_000); // now in the second window
        e.events(List.of(ev("APP_ERROR", BASE + 30_000, "a", "late"), // belongs to the closed window
                ev("APP_ERROR", BASE + MIN + 3_600_000, "a", "future")), BASE + MIN + 10_000); // clock far ahead
        WindowRecord w = e.live(BASE + MIN + 10_000, "x");
        assertEquals(2, counts(w).get("APP_ERROR"), "neither is lost");
        assertEquals(1, w.measurements().get("late_events"));
        assertEquals(1, w.measurements().get("clock_skew_events"));
    }

    @Test
    void overlappingBlockerIntervalsAreCountedOnce() {
        AnalysisEngine e = engine();
        // Out-of-order arrival gives overlapping intervals [3,8] and [6,16] (seconds after T0).
        e.events(List.of(ev("CONNECTIVITY_LOSS", T0 + 3_000, null, "a"), ev("CONNECTIVITY_RESTORED", T0 + 8_000, null, "b"),
                ev("CONNECTIVITY_LOSS", T0 + 6_000, null, "c"), ev("CONNECTIVITY_RESTORED", T0 + 16_000, null, "d")), T0 + 17_000);
        WindowRecord w = e.live(T0 + 18_000, "x");
        assertEquals(13_000L, w.measurements().get("blocker_ms"), "3..8 and 6..16 merge to 3..16, not 5+10");
        assertEquals(1, ((List<?>) w.measurements().get("blocker_intervals")).size());
    }

    @Test
    void aConnectivityLossSpanningWindowsIsClippedToEach() {
        AnalysisEngine e = engine();
        e.events(List.of(ev("CONNECTIVITY_LOSS", BASE + 50_000, null, "a")), BASE + 51_000);
        run(e, T0, BASE + MIN + 5_000);
        WindowRecord first = e.advance(BASE + MIN + 5_000).get(0);
        assertEquals(10_000L, first.measurements().get("blocker_ms"));
        assertEquals(true, first.measurements().get("blocker_open"));
        e.events(List.of(ev("CONNECTIVITY_RESTORED", BASE + MIN + 15_000, null, "b")), BASE + MIN + 16_000);
        WindowRecord second = e.live(BASE + MIN + 20_000, "x");
        assertEquals(15_000L, second.measurements().get("blocker_ms"), "only this window's part");
    }

    @Test
    void anUnavailableSourceIsNeverShownAsZeroErrors() {
        AnalysisEngine e = engine();
        Map<String, SourceHealth> bad = Map.of("user-journal", new SourceHealth(SourceHealth.State.PERMISSION_DENIED, "x"));
        for (long t = T0 + 5_000; t <= BASE + MIN; t += 5_000) {
            e.tick(t, (t - T0) * 1_000_000L, bad);
        }
        WindowRecord w = e.advance(BASE + MIN).get(0);
        assertEquals(0.0, w.coverage().get("ratio"));
        assertEquals(false, w.coverage().get("complete"));
        List<String> rules = w.findings().stream().map(Finding::ruleId).toList();
        assertTrue(rules.contains("LOG-SOURCE-UNAVAILABLE"));
        assertTrue(rules.contains("LOG-COVERAGE-INCOMPLETE"));
        assertTrue(w.findings().stream().allMatch(f -> f.evidenceQuality().equals("insufficient")));
    }

    @Test
    void aQuietHealthySourceIsCompleteWithNoFindings() {
        AnalysisEngine e = engine();
        run(e, T0, BASE + MIN);
        WindowRecord w = e.advance(BASE + MIN).get(0);
        assertEquals(1.0, w.coverage().get("ratio"));
        assertEquals(true, w.coverage().get("complete"));
        assertTrue(w.findings().isEmpty(), "no events is not a failure and not a finding");
    }

    @Test
    void aSuspendOrClockJumpIsACoverageGapNotAnInference() {
        AnalysisEngine e = engine();
        run(e, T0, T0 + 10_000);
        // 20 minutes of wall-clock time pass while the monotonic clock advances 5 s (suspend).
        e.tick(T0 + 10_000 + 1_200_000, (T0 + 15_000 - T0) * 1_000_000L, OK);
        WindowRecord w = e.live(T0 + 1_210_000, "x");
        assertEquals(false, w.coverage().get("complete"));
        assertTrue(w.coverage().get("gap_reasons").toString().contains("suspended"));
    }

    @Test
    void repeatedCrashesOfAnApprovedAppFireButASingleCrashDoesNot() {
        AnalysisEngine e = engine();
        run(e, T0, T0 + 30_000);
        e.events(List.of(ev("APP_CRASH", T0 + 10_000, "editor", "c1")), T0 + 11_000);
        assertTrue(e.live(T0 + 12_000, "x").findings().stream().noneMatch(f -> f.ruleId().equals("LOG-CRASH-REPEAT")));
        e.events(List.of(ev("APP_CRASH", T0 + 20_000, "editor", "c2")), T0 + 21_000);
        Finding f = e.live(T0 + 22_000, "x").findings().stream().filter(x -> x.ruleId().equals("LOG-CRASH-REPEAT")).findFirst().orElseThrow();
        assertEquals("observation", f.kind());
        assertEquals("editor", f.identifier());
        assertEquals(2, f.evidence().get("crashes_in_last_10_min"));
        assertEquals(WindowRecord.VERSION, f.analysisVersion());
        assertNotNull(f.coverage().get("ratio"));
        assertTrue(f.limitations().contains("not their cause"));
        assertTrue(f.explanation().contains("editor"));
    }

    @Test
    void pressureAndErrorsAreLabelledAsCoincidenceNotCause() {
        AnalysisEngine e = engine();
        run(e, T0, T0 + 30_000);
        for (int i = 0; i < 4; i++) {
            e.sample(mem(T0 + 1000L * i, 95));
        }
        e.events(List.of(ev("APP_ERROR", T0 + 5_000, "editor", "e1")), T0 + 6_000);
        List<Finding> fs = e.live(T0 + 8_000, "x").findings();
        assertTrue(fs.stream().anyMatch(f -> f.ruleId().equals("LOG-RESOURCE-PRESSURE") && f.kind().equals("observation")));
        Finding c = fs.stream().filter(f -> f.ruleId().equals("LOG-PRESSURE-WITH-ERRORS")).findFirst().orElseThrow();
        assertEquals("interpretation", c.kind());
        assertTrue(c.explanation().contains("coincided"));
        assertTrue(c.limitations().contains("not proof"));
    }

    @Test
    void lowCpuAndMissingLogsProduceNoProductivityConclusions() {
        AnalysisEngine e = engine();
        run(e, T0, BASE + MIN);
        for (int i = 0; i < 10; i++) {
            e.sample(new TelemetrySample("c" + i, "sess-1", T0 + 1000L * i, 0.001, 1000L, 900L, 100L, null));
        }
        WindowRecord w = e.advance(BASE + MIN).get(0);
        String all = w.toJson().toLowerCase();
        for (String banned : new String[] {"productiv", "idle", "inactiv", "lazy", "slack", "misconduct", "score", "rank", "performance rating"}) {
            assertFalse(all.contains(banned), banned);
        }
        assertTrue(w.findings().isEmpty());
        assertEquals(10, ((Map<?, ?>) w.measurements().get("resources")).get("samples"));
    }

    @Test
    void anEventStormIsBoundedAndTheDropIsCounted() {
        AnalysisOptions small = new AnalysisOptions(60_000, 5_000, 5_000, 500, 5, 90, 3, 600_000, 32, 4096, 100);
        AnalysisEngine e = new AnalysisEngine("sess-1", T0, 0, Set.of("user-journal"), small);
        java.util.ArrayList<LogEvent> storm = new java.util.ArrayList<>();
        for (int i = 0; i < 250; i++) {
            storm.add(ev("APP_ERROR", T0 + 100, "a", "s" + i));
        }
        e.events(storm, T0 + 200);
        WindowRecord w = e.live(T0 + 300, "x");
        assertEquals(100, counts(w).get("APP_ERROR"));
        assertEquals(150, w.measurements().get("dropped_events"));
        assertTrue(w.findings().stream().anyMatch(f -> f.ruleId().equals("LOG-DROPPED-EVENTS")));
    }

    @Test
    void identifiersAreCappedPerWindow() {
        AnalysisOptions small = new AnalysisOptions(60_000, 5_000, 5_000, 500, 5, 90, 3, 600_000, 2, 4096, 5000);
        AnalysisEngine e = new AnalysisEngine("sess-1", T0, 0, Set.of("user-journal"), small);
        e.events(List.of(ev("APP_ERROR", T0, "a", "1"), ev("APP_ERROR", T0, "b", "2"), ev("APP_ERROR", T0, "c", "3")), T0 + 10);
        WindowRecord w = e.live(T0 + 20, "x");
        assertEquals(2, ((Map<?, ?>) w.measurements().get("apps")).size());
        assertEquals(1, w.measurements().get("identifiers_truncated"));
        assertEquals(3, counts(w).get("APP_ERROR"), "the total still counts");
    }

    @Test
    void theSessionSummaryStatesThatOutputEvidenceIsNotAvailable() {
        AnalysisEngine e = engine();
        run(e, T0, BASE + 2 * MIN);
        List<WindowRecord> ws = e.advance(BASE + 2 * MIN);
        WindowRecord summary = AnalysisSummary.build("sess-1", ws);
        assertEquals("session", summary.scope());
        Finding f = summary.findings().stream().filter(x -> x.ruleId().equals("LOG-OUTPUT-NOT-AVAILABLE")).findFirst().orElseThrow();
        assertTrue(f.explanation().startsWith("Insufficient evidence to assess task efficiency"));
        assertEquals("interpretation", f.kind());
        assertEquals("output", f.dimension());
    }

    @Test
    void jsonRoundTripsWithoutLoss() throws Exception {
        AnalysisEngine e = engine();
        run(e, T0, T0 + 30_000);
        e.events(List.of(ev("APP_CRASH", T0 + 1000, "editor", "a"), ev("APP_CRASH", T0 + 2000, "editor", "b")), T0 + 3000);
        WindowRecord w = e.live(T0 + 31_000, "x");
        WindowRecord back = WindowRecord.fromJson(w.toJson());
        assertEquals(w.id(), back.id());
        assertEquals(w.toJson(), back.toJson());
    }
}
