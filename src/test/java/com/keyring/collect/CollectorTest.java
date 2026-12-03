package com.keyring.collect;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.sync.Outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CollectorTest {

    static class ScriptSensor implements Sensor {
        Reading next = new Reading(0.25, 8_000_000_000L, 6_000_000_000L, null);
        int calls;
        @Override
        public Reading read() {
            calls++;
            return next;
        }
    }

    static class ScriptShots implements ScreenshotProvider {
        Probe probe = new Probe(Outcome.OK,
                List.of(new Display("display-0", 0, 800, 600, true)), null);
        Capture next;
        byte[] bytes = {(byte) 0xff, (byte) 0xd8, 3, 4};
        int captures;
        final AtomicInteger concurrent = new AtomicInteger(0);
        int maxConcurrent;
        @Override
        public Probe probe() {
            return probe;
        }
        @Override
        public synchronized Capture capture(Display display) {
            captures++;
            int c = concurrent.incrementAndGet();
            maxConcurrent = Math.max(maxConcurrent, c);
            try {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (next != null) {
                    return next;
                }
                return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                        display.id(), display.widthPx(), display.heightPx(),
                        RobotScreenshots.MIME_JPEG, bytes,
                        RobotScreenshots.sha256Hex(bytes), Outcome.OK, null);
            } finally {
                concurrent.decrementAndGet();
            }
        }
    }

    static class Rig {
        CollectorEngine engine;
        EvidenceStore evidence;
        ScriptSensor sensor;
        ScriptShots shots;
        long gen;
        void tick(long now) {
            engine.tickOnce(now, gen);
        }
    }

    private static Outbox.Binding bound() {
        return new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null);
    }

    private Rig rig(SessionStore store, Outbox.Binding binding,
                    ScriptSensor sensor, ScriptShots shots,
                    int shotSec, long maxBytes) throws Exception {
        Rig r = new Rig();
        r.sensor = sensor;
        r.shots = shots;
        r.evidence = new EvidenceStore(store.dir());
        CollectorEngine.Options options = new CollectorEngine.Options(
                3600, shotSec, () -> 0, 0.7f, maxBytes);
        r.engine = new CollectorEngine(store, s -> binding, sensor, shots, r.evidence,
                options, () -> "user-1");
        r.engine.start(); // leadership only; ticks are driven manually below
        r.gen = r.engine.generation();
        return r;
    }

    private static String activeSession(SessionStore store) throws Exception {
        return new AgentService(store).clockIn("TEST-WS", "emp-1").sessionId();
    }

    @Test
    void samplesOnlyWhenRunning(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 3600, 1 << 30);

        r.tick(1_000L); // idle: nothing
        assertEquals(0, r.sensor.calls);

        String sid = activeSession(store);
        r.tick(2_000L);
        assertEquals(1, r.evidence.sampleCount(sid));

        AgentService agent = new AgentService(store);
        agent.startBreak("Lunch");
        r.tick(3_000L); // break: no sampling
        assertEquals(1, r.evidence.sampleCount(sid));

        agent.resume();
        r.tick(4_000L);
        assertEquals(2, r.evidence.sampleCount(sid));

        agent.clockOut();
        r.tick(5_000L); // stopped: no sampling
        assertEquals(2, r.evidence.sampleCount(sid));
        r.engine.stop();
    }

    @Test
    void unboundSessionsNeverCollect(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, Outbox.Binding.unbound(), new ScriptSensor(),
                new ScriptShots(), 3600, 1 << 30);
        String sid = activeSession(store);
        r.tick(1_000L);
        assertEquals(0, r.sensor.calls);
        assertEquals(0, r.evidence.sampleCount(sid));
        var hb = CollectorEngine.readHeartbeat(dir);
        assertTrue(hb.isPresent());
        assertTrue(hb.get().lastError() != null && hb.get().lastError().contains("unbound"));
        r.engine.stop();
    }

    @Test
    void unavailableReadingsStoredAsNullNeverZero(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        ScriptSensor sensor = new ScriptSensor();
        sensor.next = new Sensor.Reading(null, null, null, "sensor offline");
        Rig r = rig(store, bound(), sensor, new ScriptShots(), 3600, 1 << 30);
        String sid = activeSession(store);
        r.tick(1_000L);
        List<TelemetrySample> samples = r.evidence.pendingSamples(sid);
        assertEquals(1, samples.size());
        assertNull(samples.get(0).cpuPct());
        assertNull(samples.get(0).memUsedBytes());
        assertNotNull(samples.get(0).error());
        r.engine.stop();
    }

    @Test
    void usedMemoryIsTotalMinusAvailable(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 3600, 1 << 30);
        String sid = activeSession(store);
        r.tick(1_000L);
        TelemetrySample s = r.evidence.pendingSamples(sid).get(0);
        assertEquals(0.25, s.cpuLoad01());
        assertEquals(25.0, s.cpuPct());
        assertEquals(2_000_000_000L, s.memUsedBytes());
        r.engine.stop();
    }

    @Test
    void shotTimerResetsOnBreakAndResume(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 10, 1 << 30);
        String sid = activeSession(store);
        AgentService agent = new AgentService(store);

        r.tick(1_000L); // entry: clock starts, no capture
        assertEquals(0, r.shots.captures);
        r.tick(6_000L); // 5s < 10s
        assertEquals(0, r.shots.captures);
        r.tick(12_000L); // 11s >= 10s
        assertEquals(1, r.shots.captures);

        agent.startBreak("Lunch");
        r.tick(13_000L); // break: cancelled
        assertEquals(1, r.shots.captures);
        agent.resume();
        r.tick(14_000L); // re-entry: clock restarts
        assertEquals(1, r.shots.captures);
        r.tick(20_000L); // 6s since resume
        assertEquals(1, r.shots.captures);
        r.tick(25_000L); // 11s since resume
        assertEquals(2, r.shots.captures);
        assertEquals(2, r.evidence.allShots(sid).size());
        r.engine.stop();
    }

    @Test
    void clockOutCancelsScheduledCaptures(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 10, 1 << 30);
        activeSession(store);
        new AgentService(store).clockOut();
        r.tick(1_000L);
        r.tick(20_000L); // would have captured if still running
        assertEquals(0, r.shots.captures);
        r.engine.stop();
    }

    @Test
    void staleGenerationTicksAreIgnored(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 3600, 1 << 30);
        String sid = activeSession(store);
        r.engine.tickOnce(1_000L, r.gen + 99); // not the current generation
        assertEquals(0, r.sensor.calls);
        assertEquals(0, r.evidence.sampleCount(sid));
        r.engine.stop();
    }

    @Test
    void stoppedMidCaptureDiscardsResult(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScriptShots shots = new ScriptShots() {
            @Override
            public synchronized Capture capture(Display display) {
                captures++;
                entered.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                byte[] b = {9};
                return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                        display.id(), 800, 600, RobotScreenshots.MIME_JPEG, b,
                        RobotScreenshots.sha256Hex(b), Outcome.OK, null);
            }
        };
        Rig r = rig(store, bound(), new ScriptSensor(), shots, 10, 1 << 30);
        String sid = activeSession(store);
        try {
            r.tick(1_000L); // entry tick: sets the clock
            Thread t = new Thread(() -> r.engine.tickOnce(12_000L, r.gen));
            t.start();
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            r.engine.stop(); // generation+1 while capture is in flight
            release.countDown();
            t.join(10_000);
            assertTrue(r.evidence.allShots(sid).isEmpty(),
                    "post-cutoff capture must be discarded");
        } finally {
            release.countDown();
            r.engine.stop();
        }
    }

    @Test
    void deniedAndUnsupportedRecordedWithoutFiles(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        ScriptShots shots = new ScriptShots();
        shots.probe = new ScreenshotProvider.Probe(
                ScreenshotProvider.Outcome.DENIED, List.of(), "no permission");
        Rig r = rig(store, bound(), new ScriptSensor(), shots, 10, 1 << 30);
        activeSession(store);
        r.tick(1_000L);
        r.tick(20_000L); // shot due, denied
        String sid = new AgentService(store).status().sessionId();
        assertTrue(r.evidence.allShots(sid).isEmpty(), "denied captures store nothing");
        var hb = CollectorEngine.readHeartbeat(dir);
        assertTrue(hb.isPresent() && hb.get().lastError().contains("denied"));

        shots.probe = new ScreenshotProvider.Probe(
                ScreenshotProvider.Outcome.UNSUPPORTED, List.of(), "headless");
        r.tick(40_000L);
        hb = CollectorEngine.readHeartbeat(dir);
        assertTrue(hb.isPresent() && hb.get().lastError().contains("unsupported"));
        r.engine.stop();
    }

    @Test
    void storageLimitSkipsCapturesWithVisibleError(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 10, 10L);
        activeSession(store);
        r.tick(1_000L);
        r.tick(20_000L); // shot due but over the cap
        String sid = new AgentService(store).status().sessionId();
        assertTrue(r.evidence.allShots(sid).isEmpty(), "over-cap captures store nothing");
        var hb = CollectorEngine.readHeartbeat(dir);
        assertTrue(hb.isPresent() && hb.get().lastError().contains("evidence limit"));
        r.engine.stop();
    }

    @Test
    void secondCollectorRefusedWhileFirstRuns(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig first = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 3600, 1 << 30);
        try {
            EvidenceStore evidence = new EvidenceStore(dir);
            CollectorEngine.Options options = new CollectorEngine.Options(
                    3600, 3600, () -> 0, 0.7f, 1 << 30);
            CollectorEngine second = new CollectorEngine(store, s -> bound(),
                    new ScriptSensor(), new ScriptShots(), evidence, options, () -> "user-1");
            CollectorBusyException busy = assertThrows(
                    CollectorBusyException.class, second::start);
            assertTrue(busy.getMessage().contains("already running"));
        } finally {
            first.engine.stop();
        }
    }

    @Test
    void capturesNeverOverlap(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        Rig r = rig(store, bound(), new ScriptSensor(), new ScriptShots(), 1, 1 << 30);
        activeSession(store);
        long t = 1_000L;
        for (int i = 0; i < 20; i++) {
            r.tick(t);
            t += 2_000L;
        }
        assertTrue(r.shots.captures > 0);
        assertEquals(1, r.shots.maxConcurrent, "at most one capture in flight");
        r.engine.stop();
    }

    @Test
    void robotProviderReportsHeadsAndBounds() {
        RobotScreenshots robot = new RobotScreenshots(0.7f);
        ScreenshotProvider.Probe probe = robot.probe();
        assertNotNull(probe.status());
        if (probe.status() == ScreenshotProvider.Outcome.OK) {
            assertFalse(probe.displays().isEmpty());
            ScreenshotProvider.Display d = probe.displays().get(0);
            assertTrue(d.widthPx() > 0 && d.heightPx() > 0);
        } else {
            // Headless CI: must say so explicitly, never fake a display.
            assertEquals(ScreenshotProvider.Outcome.UNSUPPORTED, probe.status());
            assertTrue(probe.displays().isEmpty());
        }
    }

    @Test
    void robotRejectsBadQuality() {
        assertThrows(IllegalArgumentException.class, () -> new RobotScreenshots(0f));
        assertThrows(IllegalArgumentException.class, () -> new RobotScreenshots(1.5f));
    }

    // ---- Phase 2: breaks and clock-out during an in-flight reading ----

    private void inFlight(Path dir, boolean clockOut) throws Exception {
        SessionStore store = new SessionStore(dir);
        AgentService agent = new AgentService(store);
        ScriptShots shots = new ScriptShots() {
            @Override
            public synchronized Capture capture(Display display) {
                Capture result = super.capture(display);
                try {
                    if (clockOut) {
                        agent.clockOut();
                    } else {
                        agent.startBreak("mid-capture");
                        agent.resume(); // RUNNING again, but a different interval
                    }
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return result;
            }
        };
        Rig r = rig(store, bound(), new ScriptSensor(), shots, 1, 1 << 30);
        String sid = activeSession(store);
        r.tick(1_000L);
        r.tick(5_000L); // capture due: the session changes while it is taken
        assertEquals(1, shots.captures);
        assertTrue(r.evidence.allShots(sid).isEmpty(), "in-flight capture discarded");
        r.engine.stop();
    }

    @Test
    void captureFinishingAfterClockOutIsDiscarded(@TempDir Path dir) throws Exception {
        inFlight(dir, true);
    }

    @Test
    void captureSpanningABreakIsDiscarded(@TempDir Path dir) throws Exception {
        inFlight(dir, false);
    }
}
