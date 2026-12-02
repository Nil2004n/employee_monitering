package com.keyring.daemon;

import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.collect.CollectorBusyException;
import com.keyring.collect.CollectorEngine;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.collect.Sensor;
import com.keyring.sync.AppContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Real socket, real scheduler, synthetic sensor and display. */
class AgentDaemonTest {

    static final Sensor SENSOR = () -> new Sensor.Reading(0.5, 8_000L, 4_000L, null);
    static final ScreenshotProvider NO_SCREEN = new ScreenshotProvider() {
        @Override
        public Probe probe() {
            return new Probe(Outcome.UNSUPPORTED, List.of(), "synthetic");
        }

        @Override
        public Capture capture(Display display) {
            throw new AssertionError("no display to capture");
        }
    };

    private static AppContext context(Path home) throws Exception {
        AppContext ctx = AppContext.open(new SessionStore(home), null);
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref",
                System.currentTimeMillis() + 3_600_000L));
        ctx.memberships().save("user-1", List.of(
                new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
        return ctx;
    }

    static AgentDaemon.EngineFactory engines() {
        return ctx -> new CollectorEngine(ctx.store(), ctx::bindingFor, SENSOR, NO_SCREEN,
                ctx.evidence(), new CollectorEngine.Options(1, 3600, () -> 0, 0.7f, 1 << 30),
                () -> "user-1");
    }

    private static int samples(Path home, String sessionId) {
        try {
            return new EvidenceStore(home).sampleCount(sessionId);
        } catch (Exception e) {
            return -1; // mid-write read; poll again
        }
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for " + what);
            Thread.sleep(100);
        }
    }

    private static String clockIn(Path home) throws Exception {
        AgentClient.Reply reply = new AgentClient(home)
                .call("clock-in", Map.of("workspace", "TEST-WS"));
        assertTrue(reply.ok(), reply.message());
        return (String) new AgentClient(home).call("status").data().get("sessionId");
    }

    @Test
    void collectionContinuesAfterClientsDisconnect(@TempDir Path home) throws Exception {
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            String sid = clockIn(home); // each call is a client that connects and leaves
            await("first sample", () -> samples(home, sid) >= 1);
            int seen = samples(home, sid);
            await("more samples with no client attached", () -> samples(home, sid) >= seen + 2);
            // A "reopened" frontend sees the same session and a live collector.
            Map<String, Object> status = new AgentClient(home).call("status").data();
            assertEquals(sid, status.get("sessionId"));
            assertEquals(true, status.get("collectorActive"));
            assertEquals(false, status.get("recoveryNeeded"));
        }
    }

    @Test
    void reconnectingClientsAddNoSchedulers(@TempDir Path home) throws Exception {
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            String sid = clockIn(home);
            for (int i = 0; i < 30; i++) {
                assertTrue(new AgentClient(home).call("status").ok());
            }
            await("sample", () -> samples(home, sid) >= 1);
            int before = samples(home, sid);
            Thread.sleep(3_000);
            assertTrue(samples(home, sid) - before <= 4, "one 1s scheduler, not many");
        }
    }

    @Test
    void secondAgentAndSecondCollectorAreRefused(@TempDir Path home) throws Exception {
        AppContext ctx = context(home);
        try (AgentDaemon d = AgentDaemon.start(ctx, engines())) {
            assertThrows(AgentDaemon.AlreadyRunning.class,
                    () -> AgentDaemon.start(context(home), engines()));
            assertThrows(CollectorBusyException.class,
                    () -> engines().create(ctx).start());
            assertTrue(new AgentClient(home).isRunning(), "refusals leave the first agent serving");
        }
        // A foreground diagnostic collector blocks the agent, and releases cleanly.
        CollectorEngine foreground = engines().create(ctx);
        foreground.start();
        try {
            assertThrows(CollectorBusyException.class,
                    () -> AgentDaemon.start(context(home), engines()));
        } finally {
            foreground.stop();
        }
        AgentDaemon.start(context(home), engines()).close();
    }

    @Test
    void restartedAgentWaitsForExplicitRecovery(@TempDir Path home) throws Exception {
        String sid;
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            sid = clockIn(home);
            await("sample", () -> samples(home, sid) >= 1);
        }
        int atShutdown = samples(home, sid);
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            AgentClient client = new AgentClient(home);
            assertEquals(true, client.call("status").data().get("recoveryNeeded"));
            Thread.sleep(2_500);
            assertEquals(atShutdown, samples(home, sid), "no silent resume, no filled gap");

            AgentClient.Reply ack = client.call("recover");
            assertTrue(ack.ok(), ack.message());
            await("collection after acknowledgement", () -> samples(home, sid) > atShutdown);
            assertEquals(false, client.call("status").data().get("recoveryNeeded"));
        }
    }

    @Test
    void acknowledgementDuringBreakIsHonoured(@TempDir Path home) throws Exception {
        String sid;
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            sid = clockIn(home);
            assertTrue(new AgentClient(home).call("break", Map.of("reason", "lunch")).ok());
        }
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            AgentClient client = new AgentClient(home);
            assertEquals(true, client.call("status").data().get("recoveryNeeded"));
            assertTrue(client.call("recover").ok());
            int before = samples(home, sid);
            assertTrue(client.call("resume").ok());
            await("collection after resume", () -> samples(home, sid) > before);
        }
    }

    @Test
    void breakAndClockOutStopCollection(@TempDir Path home) throws Exception {
        try (AgentDaemon d = AgentDaemon.start(context(home), engines())) {
            AgentClient client = new AgentClient(home);
            String sid = clockIn(home);
            await("sample", () -> samples(home, sid) >= 1);
            assertTrue(client.call("break", Map.of("reason", "tea")).ok());
            int onBreak = samples(home, sid);
            Thread.sleep(2_200);
            assertEquals(onBreak, samples(home, sid));
            assertTrue(client.call("resume").ok());
            await("resume", () -> samples(home, sid) > onBreak);
            assertTrue(client.call("clock-out").ok());
            int out = samples(home, sid);
            Thread.sleep(2_200);
            assertEquals(out, samples(home, sid));
        }
    }

    @Test
    void errorsKeepExitCodesAndShutdownStopsTheAgent(@TempDir Path home) throws Exception {
        AgentDaemon d = AgentDaemon.start(context(home), engines());
        try {
            AgentClient client = new AgentClient(home);
            assertEquals(3, client.call("resume").code());
            assertEquals(2, client.call("nonsense").code());
            Path socket = AgentSocket.path(home);
            if (socket.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions
                        .toString(Files.getPosixFilePermissions(socket)));
            }
            assertTrue(client.call("shutdown").ok());
            d.awaitShutdown();
        } finally {
            d.close();
        }
        assertThrows(AgentClient.NotRunning.class, () -> new AgentClient(home).call("ping"));
        assertFalse(com.keyring.util.ProcessLock.isHeld(home.resolve("collector.lock")));
    }

    @Test
    void longProfilePathsUseThePrivateRuntimeDirectory(@TempDir Path dir) throws Exception {
        Path deep = dir.resolve("a".repeat(120));
        Path socket = AgentSocket.path(deep, dir.toString());
        assertEquals(dir, socket.getParent());
        assertThrows(java.io.IOException.class, () -> AgentSocket.path(deep, null));
    }
}
