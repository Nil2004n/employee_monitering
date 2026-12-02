package com.keyring.collect;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.collect.probe.Probe;
import com.keyring.sync.Outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProbeEngineTest {
    @TempDir
    Path dir;

    static final class CountingProbe implements Probe {
        int reads;
        Result next = Result.ok("test", Map.of("value", 1), null);

        @Override
        public String kind() {
            return "network";
        }

        @Override
        public int intervalSec() {
            return 10;
        }

        @Override
        public Result read() {
            reads++;
            return next;
        }
    }

    private final CountingProbe probe = new CountingProbe();
    private final Deque<Runnable> queued = new ArrayDeque<>();

    private CollectorEngine engine(SessionStore store, EvidenceStore evidence) throws Exception {
        CollectorEngine engine = new CollectorEngine(store,
                s -> new Outbox.Binding(true, "t", "w", "e", null),
                () -> new Sensor.Reading(0.5, 100L, 50L, null),
                new CollectorTest.ScriptShots(), evidence,
                new CollectorEngine.Options(5, 3600, () -> 0, 0.7f, 1 << 20), () -> "u");
        engine.probes(List.of(probe), queued::add); // run by hand
        engine.start();
        return engine;
    }

    @Test
    void probesFollowSessionBoundariesAndNeverOverlap() throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        CollectorEngine engine = engine(store, evidence);
        try {
            long gen = engine.generation();
            engine.tickOnce(1_000, gen);
            assertTrue(queued.isEmpty(), "nothing while clocked out");
            AgentService agent = new AgentService(store);
            String sid = agent.clockIn("W", "e").sessionId();
            engine.tickOnce(2_000, gen);
            engine.tickOnce(30_000, gen);
            assertEquals(1, queued.size(), "a slow batch is not overlapped");
            queued.poll().run();
            assertEquals(1, evidence.pendingObservations(sid).size());

            engine.tickOnce(60_000, gen);
            agent.startBreak("tea"); // reading in flight across a break
            queued.poll().run();
            assertEquals(1, evidence.pendingObservations(sid).size(), "discarded");
            engine.tickOnce(90_000, gen);
            assertTrue(queued.isEmpty(), "nothing during a break");

            agent.resume();
            engine.tickOnce(100_000, gen);
            agent.clockOut();
            queued.poll().run();
            assertEquals(1, evidence.pendingObservations(sid).size());
        } finally {
            engine.stop();
        }
    }

    @Test
    void unchangedUnavailabilityIsStoredOnceAndReported() throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        CollectorEngine engine = engine(store, evidence);
        try {
            String sid = new AgentService(store).clockIn("W", "e").sessionId();
            probe.next = Probe.Result.unsupported("no hardware");
            for (long t = 1; t <= 5; t++) {
                engine.tickOnce(t * 20_000, engine.generation());
                queued.poll().run();
            }
            assertEquals(5, probe.reads);
            List<Observation> stored = evidence.pendingObservations(sid);
            assertEquals(1, stored.size());
            assertEquals("UNSUPPORTED", stored.get(0).status());
            assertTrue(engine.probeStates().get("network").startsWith("UNSUPPORTED"));
        } finally {
            engine.stop();
        }
    }

    @Test
    void waylandAndBlankFramesAreNeverEvidence() {
        assertNull(RobotScreenshots.sessionProblem(Map.of("XDG_SESSION_TYPE", "x11"), "Linux"));
        assertNotNull(RobotScreenshots.sessionProblem(
                Map.of("XDG_SESSION_TYPE", "wayland"), "Linux"));
        assertNotNull(RobotScreenshots.sessionProblem(
                Map.of("WAYLAND_DISPLAY", "wayland-0"), "Linux"));
        assertNull(RobotScreenshots.sessionProblem(
                Map.of("WAYLAND_DISPLAY", "x"), "Windows 11"));
        var image = new java.awt.image.BufferedImage(50, 40,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        assertTrue(RobotScreenshots.isBlank(image));
        image.setRGB(10, 10, 0xffffff);
        assertFalse(RobotScreenshots.isBlank(image));
    }
}
