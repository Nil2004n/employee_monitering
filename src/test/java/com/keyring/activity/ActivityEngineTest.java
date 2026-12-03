package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure logic: idle versus active versus unknown versus unobserved, app attribution, windows, replay. */
class ActivityEngineTest {
    static final long T0 = 1_796_000_040_000L; // a wall-minute boundary
    static final long MIN = 60_000, TH = 300_000, S = 2_000;

    ActivityEngine engine(long start) {
        return new ActivityEngine("s1", start, MIN, TH, S, "xprintidle", "xprop", true, true);
    }

    ActivityEngine idleOnly(long start) {
        return new ActivityEngine("s1", start, MIN, TH, S, "xprintidle", "off", true, false);
    }

    static final AppSource.Reading FF = AppSource.Reading.ok("firefox");

    List<ActivityWindow> run(ActivityEngine e, long from, long to, IdleSource.Reading r, AppSource.Reading a) {
        List<ActivityWindow> out = new ArrayList<>();
        for (long t = from; t <= to; t += S) {
            e.sample(t, t, r, a);
            out.addAll(e.finalizeEnded(t));
        }
        return out;
    }

    @Test
    void belowTheThresholdIsActiveAtOrAboveIsIdleAndRecencyIsTheObservedShare() {
        ActivityWindow act = run(idleOnly(T0), T0 + S, T0 + MIN, IdleSource.Reading.ok(500), null).get(0);
        assertEquals(MIN, act.belowThresholdMs());
        assertEquals(0, act.idleMs());
        assertEquals(1.0, act.belowThresholdShare());
        ActivityWindow idle = run(idleOnly(T0), T0 + S, T0 + MIN, IdleSource.Reading.ok(TH), null).get(0);
        assertEquals(MIN, idle.idleMs());
        assertEquals(0.0, idle.belowThresholdShare());
        // half and half
        ActivityEngine e = idleOnly(T0);
        run(e, T0 + S, T0 + 30_000, IdleSource.Reading.ok(10), null);
        List<ActivityWindow> w = run(e, T0 + 32_000, T0 + MIN, IdleSource.Reading.ok(TH + 1), null);
        assertEquals(0.5, w.get(0).belowThresholdShare(), 0.001);
    }

    @Test
    void nothingObservedHasNoRecencyShareRatherThanZero() {
        ActivityWindow w = run(idleOnly(T0), T0 + S, T0 + MIN,
                IdleSource.Reading.of(IdleSource.State.FAILED, "x"), null).get(0);
        assertNull(w.belowThresholdShare());
    }

    @Test
    void unsupportedDeniedAndFailedAreUnknownNeverIdle() {
        for (IdleSource.State st : List.of(IdleSource.State.UNSUPPORTED, IdleSource.State.DENIED, IdleSource.State.FAILED)) {
            ActivityWindow w = run(idleOnly(T0), T0 + S, T0 + MIN, IdleSource.Reading.of(st, "x"), null).get(0);
            assertEquals(0, w.idleMs(), st.name());
            assertEquals(0, w.belowThresholdMs(), st.name());
            assertEquals(MIN, w.unknownMs(), st.name());
            assertEquals(st.name().toLowerCase(), w.sourceState());
            assertEquals(0, w.coverage());
        }
    }

    @Test
    void aGapIsNotAttributedAndNeverExtendsThePreviousReading() {
        ActivityEngine e = idleOnly(T0);
        run(e, T0 + S, T0 + 20_000, IdleSource.Reading.ok(100), null);
        e.sample(T0 + 50_000, T0 + 50_000, IdleSource.Reading.ok(400_000), null); // 30 s suspend
        ActivityWindow a = e.finalizeEnded(T0 + MIN).get(0);
        assertEquals(25_000, a.belowThresholdMs() + a.idleMs() + a.unknownMs(), "20 s plus one capped span, not the 30 s gap");
        assertEquals(MIN - 25_000, a.unobservedMs(), "the rest is unknown (unobserved)");
    }

    @Test
    void appTimeIsAttributedOncePerSpanAndSplitByTheIdleClass() {
        ActivityEngine e = engine(T0);
        run(e, T0 + S, T0 + 30_000, IdleSource.Reading.ok(10), FF);                    // 30 s active in firefox
        List<ActivityWindow> w = run(e, T0 + 32_000, T0 + MIN, IdleSource.Reading.ok(TH + 5),
                AppSource.Reading.ok("code"));                                          // 30 s idle in code
        ActivityWindow a = w.get(0);
        assertArrayEquals(new long[] {30_000, 0, 0}, a.apps().get("firefox"));
        assertArrayEquals(new long[] {0, 30_000, 0}, a.apps().get("code"));
        long appTotal = a.apps().values().stream().mapToLong(v -> v[0] + v[1] + v[2]).sum();
        assertEquals(a.belowThresholdMs() + a.idleMs(), appTotal, "app time refines the same spans; it never adds time");
        assertEquals(MIN, a.fullyObservedMs());
    }

    @Test
    void anUnreadableForegroundAppIsAppUnknownNotAnApp() {
        ActivityWindow w = run(engine(T0), T0 + S, T0 + MIN, IdleSource.Reading.ok(10),
                AppSource.Reading.of(IdleSource.State.UNSUPPORTED, "no wm")).get(0);
        assertTrue(w.apps().isEmpty());
        assertEquals(MIN, w.appUnknownMs());
        assertEquals(MIN, w.belowThresholdMs(), "idle accounting is independent");
        assertEquals(0, w.fullyObservedMs(), "not every enabled signal was read");
        assertEquals("unsupported", w.appSourceState());
    }

    @Test
    void appsWithAnUnknownIdleSignalAreUnclassifiedNotActive() {
        ActivityWindow w = run(engine(T0), T0 + S, T0 + MIN, IdleSource.Reading.of(IdleSource.State.FAILED, "x"), FF).get(0);
        assertArrayEquals(new long[] {0, 0, MIN}, w.apps().get("firefox"));
    }

    @Test
    void appsAloneAreUnclassifiedAndIdleAccountingStaysOff() {
        ActivityEngine e = new ActivityEngine("s1", T0, MIN, TH, S, "off", "xprop", false, true);
        ActivityWindow w = run(e, T0 + S, T0 + MIN, null, FF).get(0);
        assertEquals(0, w.belowThresholdMs() + w.idleMs() + w.unknownMs());
        assertEquals("off", w.sourceState());
        assertArrayEquals(new long[] {0, 0, MIN}, w.apps().get("firefox"));
        assertEquals(0, w.unobservedMs());
    }

    @Test
    void theAppMapIsBoundedPerWindow() {
        ActivityEngine e = engine(T0);
        long t = T0;
        for (int i = 0; i < 30; i++) {
            t += S;
            e.sample(t, t, IdleSource.Reading.ok(10), AppSource.Reading.ok("app" + i));
        }
        ActivityWindow w = e.close(t, "x").get(0);
        assertEquals(ActivityEngine.MAX_APPS_PER_WINDOW + 1, w.apps().size(), "20 named plus OTHER");
        assertTrue(w.apps().containsKey(ActivityWindow.OTHER));
    }

    @Test
    void nothingBeforeTheIntervalStartIsAttributed() {
        ActivityWindow w = run(idleOnly(T0 + 30_000), T0 + 32_000, T0 + MIN, IdleSource.Reading.ok(10), null).get(0);
        assertEquals(T0 + 30_000, w.startMs());
        assertEquals(30_000, w.belowThresholdMs());
        assertTrue(w.partial(), "started mid-minute");
    }

    @Test
    void closeMakesAPartialWindowAndStopsFurtherReadings() {
        ActivityEngine e = engine(T0);
        run(e, T0 + S, T0 + 90_000, IdleSource.Reading.ok(10), FF);
        List<ActivityWindow> last = e.close(T0 + 90_000, "break");
        assertEquals(1, last.size());
        assertEquals("break", last.get(0).endReason());
        assertTrue(last.get(0).partial());
        e.sample(T0 + 92_000, T0 + 92_000, IdleSource.Reading.ok(10), FF);
        assertTrue(e.close(T0 + 100_000, "again").isEmpty());
    }

    @Test
    void replayProducesTheSameIds() {
        List<ActivityWindow> a = run(engine(T0), T0 + S, T0 + 3 * MIN, IdleSource.Reading.ok(10), FF);
        List<ActivityWindow> b = run(engine(T0), T0 + S, T0 + 3 * MIN, IdleSource.Reading.ok(10), FF);
        assertEquals(a.stream().map(ActivityWindow::id).toList(), b.stream().map(ActivityWindow::id).toList());
        assertEquals(3, a.size());
    }

    @Test
    void windowRoundTripsAndStoresOnlyNumbersIdsAndStates() throws Exception {
        ActivityWindow w = run(engine(T0), T0 + S, T0 + MIN, IdleSource.Reading.ok(10), FF).get(0);
        ActivityWindow back = ActivityWindow.fromJson(w.toJson());
        assertEquals(w.toJson(), back.toJson());
        assertEquals(java.util.Set.of("id", "sessionId", "start", "end", "partial", "endReason", "idleEnabled",
                "appsEnabled", "belowThresholdMs", "idleMs", "unknownMs", "appUnknownMs", "fullyObservedMs", "apps",
                "domainsEnabled", "domainUnavailableMs", "domains", "browserApps", "sourceState",
                "source", "appSourceState", "appSource", "idleThresholdMs", "sampleMs", "version"),
                com.keyring.auth.Json.obj(com.keyring.auth.Json.parse(w.toJson()), "w").keySet());
    }
}
