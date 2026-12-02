package com.keyring.collect;

import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionEvent;
import com.keyring.agent.SessionState;
import com.keyring.agent.SessionStore;
import com.keyring.secure.DataProtector;
import com.keyring.sync.AppContext;
import com.keyring.sync.Outbox;
import com.keyring.sync.Recovery;
import com.keyring.testkit.FakeVault;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Interruptions, clock changes, disk exhaustion and unavailable keys. */
class RecoveryBoundaryTest {
    @TempDir
    Path dir;

    private final CollectorTest.ScriptShots shots = new CollectorTest.ScriptShots();

    private CollectorEngine engine(SessionStore store, EvidenceStore evidence, int shotSec)
            throws Exception {
        CollectorEngine engine = new CollectorEngine(store,
                s -> new Outbox.Binding(true, "t", "w", "e", null),
                () -> new Sensor.Reading(0.5, 100L, 50L, null), shots, evidence,
                new CollectorEngine.Options(5, shotSec, () -> 0, 0.7f, 1 << 20), () -> "u");
        engine.start();
        return engine;
    }

    @Test
    void silenceBetweenTicksRequiresAcknowledgementAndIsRecordedOnTheSession()
            throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        CollectorEngine engine = engine(store, evidence, 3600);
        try {
            String sid = new AgentService(store).clockIn("W", "e").sessionId();
            long gen = engine.generation();
            long t = System.currentTimeMillis();
            engine.tickOnce(t, gen);
            engine.tickOnce(t + 3_600_000, gen); // suspended for an hour
            assertEquals(1, evidence.sampleCount(sid));
            assertTrue(engine.awaitingRecovery());
            engine.tickOnce(t + 3_605_000, gen);
            assertEquals(1, evidence.sampleCount(sid));

            assertTrue(Recovery.acknowledge(dir));
            engine.tickOnce(t + 3_610_000, gen);
            assertEquals(2, evidence.sampleCount(sid));
            List<SessionEvent> events = new AgentService(store).status().events();
            SessionEvent ack = events.get(events.size() - 1);
            assertEquals("RECOVERY_ACK", ack.type());
            assertTrue(ack.reason().contains(java.time.Instant.ofEpochMilli(t).toString()));
        } finally {
            engine.stop();
        }
    }

    @Test
    void clockSetBackwardsDoesNotStallCapturesOrReverseEvents() throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        CollectorEngine engine = engine(store, evidence, 10);
        try {
            AgentService agent = new AgentService(store);
            agent.clockIn("W", "e");
            long gen = engine.generation();
            engine.tickOnce(10_000_000, gen);
            engine.tickOnce(1_000_000, gen); // clock moved back
            engine.tickOnce(1_010_000, gen);
            assertEquals(1, shots.captures);
        } finally {
            engine.stop();
        }
        // A session whose last event lies in the "future" of the device clock.
        long future = System.currentTimeMillis() + 3_600_000;
        store.save(new Session("s", "W", null, future, null, SessionState.RUNNING, null, null,
                List.of(new SessionEvent("e1", "CLOCK_IN", future, null))));
        Session out = new AgentService(store).clockOut();
        assertEquals(future, out.clockOutEpochMilli());
        assertTrue(out.events().get(1).reason().contains("clock moved backwards"));
    }

    @Test
    void fullDiskStopsEvidenceButNotClockOut() throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        CollectorEngine engine = engine(store, evidence, 3600);
        try {
            AgentService agent = new AgentService(store);
            String sid = agent.clockIn("W", "e").sessionId();
            engine.diskLimits(100, () -> 99L);
            engine.tickOnce(1_000, engine.generation());
            assertEquals(0, evidence.sampleCount(sid));
            assertTrue(engine.lastError().contains("disk almost full"));
            engine.diskLimits(0, () -> 99L);
            Files.writeString(dir.resolve("telemetry"), "a file where a directory must go");
            engine.tickOnce(6_000, engine.generation());
            assertTrue(engine.lastError().contains("cannot store"));
            assertEquals(SessionState.CLOCKED_OUT, agent.clockOut().state());
        } finally {
            engine.stop();
        }
    }

    @Test
    void samplesRespectTheStorageCap() throws Exception {
        SessionStore store = new SessionStore(dir);
        EvidenceStore evidence = new EvidenceStore(dir);
        Files.createDirectories(dir.resolve("screenshots/old"));
        Files.write(dir.resolve("screenshots/old/big.jpg"), new byte[1 << 20]);
        CollectorEngine engine = engine(store, evidence, 3600);
        try {
            String sid = new AgentService(store).clockIn("W", "e").sessionId();
            engine.tickOnce(1_000, engine.generation());
            assertEquals(0, evidence.sampleCount(sid));
            assertTrue(engine.lastError().contains("limit reached"));
        } finally {
            engine.stop();
        }
    }

    @Test
    void lockedKeyringMeansNoCaptureAtAll() throws Exception {
        SessionStore store = new SessionStore(dir);
        FakeVault vault = new FakeVault();
        vault.locked = true;
        CollectorEngine engine = engine(store,
                new EvidenceStore(dir, new DataProtector(vault, dir)), 10);
        try {
            new AgentService(store).clockIn("W", "e");
            engine.tickOnce(1_000, engine.generation());
            engine.tickOnce(20_000, engine.generation());
            assertEquals(0, shots.captures, "nothing is read that cannot be protected");
            assertTrue(engine.lastError().contains("locked"));
        } finally {
            engine.stop();
        }
    }

    @Test
    void closedSessionIsNeverOverwrittenBeforeItIsQueued() throws Exception {
        SessionStore store = new SessionStore(dir);
        AppContext ctx = AppContext.open(store, null);
        Files.writeString(dir.resolve("outbox"), "blocks the outbox directory");
        String first = ctx.agent().clockIn("W", null).sessionId();
        ctx.agent().clockOut(); // succeeds although queuing fails
        assertThrows(com.keyring.agent.AgentException.class, () -> ctx.agent().clockIn("W", null));
        assertEquals(first, ctx.agent().status().sessionId());
        Files.delete(dir.resolve("outbox"));
        ctx.agent().clockIn("W", null);
        assertEquals(first, ctx.outbox().pending().get(0).session().sessionId());
    }

    @Test
    void preLoginAndOtherEmployeesSessionsAreNeverBoundToTheCurrentLogin() throws Exception {
        AppContext ctx = AppContext.open(new SessionStore(dir), null);
        ctx.auth().save(new com.keyring.auth.AuthState("u", null, "t", "r", 9_999_999_999_999L));
        ctx.memberships().save("u", List.of(
                new com.keyring.auth.Membership("emp-B", "t", "w", "W", "W", null)));
        for (String stamped : new String[] {null, "emp-A"}) {
            Session s = new Session("s", "W", stamped, 1L, null, SessionState.RUNNING,
                    null, null);
            assertFalse(ctx.bindingFor(s).bound(), "stamped " + stamped);
        }
    }

    @Test
    void interruptedReplacementLeavesTheOldSessionReadable() throws IOException {
        SessionStore store = new SessionStore(dir);
        Session s = new Session("s", "W", null, 1L, null, SessionState.RUNNING, null, null);
        store.save(s);
        Files.writeString(dir.resolve(".session.json123.tmp"), "{\"partial");
        assertEquals("s", store.load().sessionId());
        store.save(s);
        assertEquals("s", store.load().sessionId());
    }
}
