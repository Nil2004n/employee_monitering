package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure logic: idle versus active versus unknown versus unobserved, windows, replay. */
class ActivityEngineTest {
    static final long T0 = 1_796_000_040_000L; // a wall-minute boundary
    static final long MIN = 60_000, TH = 300_000, S = 2_000;

    ActivityEngine engine(long start) {
        return new ActivityEngine("s1", start, MIN, TH, S, "xprintidle");
    }

    /** Samples every 2 s from start to end with a fixed idle reading; returns the finalized windows. */
    List<ActivityWindow> run(ActivityEngine e, long from, long to, IdleSource.Reading r) {
        List<ActivityWindow> out = new ArrayList<>();
        for (long t = from; t <= to; t += S) {
            e.sample(t, t * 1_000_000L / 1_000_000L, r);
            out.addAll(e.finalizeEnded(t));
        }
        return out;
    }

    @Test
    void recentInputIsActiveAndIdleOnlyAfterTheThreshold() {
        ActivityEngine e = engine(T0);
        List<ActivityWindow> w = run(e, T0 + S, T0 + MIN, IdleSource.Reading.ok(500));
        assertEquals(1, w.size());
        assertEquals(MIN, w.get(0).activeMs());
        assertEquals(0, w.get(0).idleMs());
        assertEquals("high", w.get(0).level());
        ActivityEngine e2 = engine(T0);
        ActivityWindow idle = run(e2, T0 + S, T0 + MIN, IdleSource.Reading.ok(TH + 10)).get(0);
        assertEquals(MIN, idle.idleMs());
        assertEquals(0, idle.activeMs());
        assertEquals("none", idle.level());
    }

    @Test
    void quietButBelowThresholdIsActiveWithoutInput() {
        // idle counter keeps growing 60 s, 62 s, ... : no input in any span, still below the threshold.
        ActivityEngine e = engine(T0);
        long idle = 60_000;
        for (long t = T0 + S; t <= T0 + MIN; t += S) {
            e.sample(t, t, IdleSource.Reading.ok(idle));
            idle += S;
        }
        ActivityWindow w = e.finalizeEnded(T0 + MIN).get(0);
        assertEquals(MIN, w.activeMs());
        assertEquals(0, w.inputMs());
        assertEquals("none", w.level());
    }

    @Test
    void unsupportedDeniedAndFailedAreUnknownNeverIdle() {
        for (IdleSource.State st : List.of(IdleSource.State.UNSUPPORTED, IdleSource.State.DENIED, IdleSource.State.FAILED)) {
            ActivityWindow w = run(engine(T0), T0 + S, T0 + MIN, IdleSource.Reading.of(st, "x")).get(0);
            assertEquals(0, w.idleMs(), st.name());
            assertEquals(0, w.activeMs(), st.name());
            assertEquals(MIN, w.unknownMs(), st.name());
            assertEquals(st.name().toLowerCase(), w.sourceState());
            assertNull(w.level(), "no level without observed time");
            assertEquals(0, w.coverage());
        }
    }

    @Test
    void aGapIsUnobservedNotIdleAndNotActive() {
        ActivityEngine e = engine(T0);
        run(e, T0 + S, T0 + 20_000, IdleSource.Reading.ok(100));
        // 30 s suspend: the next reading must not claim the 30 s.
        e.sample(T0 + 50_000, T0 + 50_000, IdleSource.Reading.ok(400_000));
        List<ActivityWindow> w = e.finalizeEnded(T0 + MIN);
        assertEquals(1, w.size());
        ActivityWindow a = w.get(0);
        assertEquals(20_000 + 5_000, a.activeMs() + a.idleMs() + a.unknownMs(), "only 20 s plus one capped span");
        assertEquals(MIN - 25_000, a.unobservedMs());
    }

    @Test
    void lowCoverageGivesNoLevel() {
        ActivityEngine e = engine(T0);
        run(e, T0 + S, T0 + 20_000, IdleSource.Reading.ok(100)); // 20 s of 60 s
        ActivityWindow a = e.close(T0 + MIN, "x").get(0);
        assertNull(a.level());
        assertTrue(a.unobservedMs() >= 39_000);
    }

    @Test
    void nothingBeforeTheIntervalStartIsAttributed() {
        ActivityEngine e = engine(T0 + 30_000); // interval starts mid-minute
        List<ActivityWindow> w = run(e, T0 + 32_000, T0 + MIN, IdleSource.Reading.ok(10));
        assertEquals(1, w.size());
        assertEquals(T0 + 30_000, w.get(0).startMs());
        assertEquals(30_000, w.get(0).activeMs());
        assertTrue(w.get(0).partial(), "started mid-minute");
    }

    @Test
    void closeMakesAPartialWindowAndStopsFurtherReadings() {
        ActivityEngine e = engine(T0);
        run(e, T0 + S, T0 + 90_000, IdleSource.Reading.ok(10));
        List<ActivityWindow> last = e.close(T0 + 90_000, "break");
        assertEquals(1, last.size());
        assertEquals("break", last.get(0).endReason());
        assertTrue(last.get(0).partial());
        e.sample(T0 + 92_000, T0 + 92_000, IdleSource.Reading.ok(10));
        assertTrue(e.close(T0 + 100_000, "again").isEmpty());
    }

    @Test
    void replayProducesTheSameIds() {
        List<ActivityWindow> a = run(engine(T0), T0 + S, T0 + 3 * MIN, IdleSource.Reading.ok(10));
        List<ActivityWindow> b = run(engine(T0), T0 + S, T0 + 3 * MIN, IdleSource.Reading.ok(10));
        assertEquals(a.stream().map(ActivityWindow::id).toList(), b.stream().map(ActivityWindow::id).toList());
        assertEquals(3, a.size());
    }

    @Test
    void windowRoundTripsAndStoresOnlyNumbersAndStates() throws Exception {
        ActivityWindow w = run(engine(T0), T0 + S, T0 + MIN, IdleSource.Reading.ok(10)).get(0);
        assertEquals(w, ActivityWindow.fromJson(w.toJson()));
        assertEquals(java.util.Set.of("id", "sessionId", "start", "end", "partial", "endReason", "activeMs", "idleMs",
                "unknownMs", "inputMs", "level", "sourceState", "source", "idleThresholdMs", "sampleMs", "version"),
                com.keyring.auth.Json.obj(com.keyring.auth.Json.parse(w.toJson()), "w").keySet());
    }
}
