package com.keyring.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AgentServiceTest {

    private AgentService agent(@TempDir Path dir) throws Exception {
        return new AgentService(new SessionStore(dir));
    }

    @Test
    void clockInCreatesStableIdAndPersists(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        Session s = a.clockIn("TEST-WS", null);
        assertNotNull(s.sessionId());
        assertEquals("TEST-WS", s.workspaceCode());
        assertEquals(SessionState.RUNNING, s.state());
        assertNull(s.clockOutEpochMilli());

        // New instance (e.g. other frontend) sees the same session.
        AgentService b = new AgentService(new SessionStore(dir));
        assertEquals(s.sessionId(), b.status().sessionId());
    }

    @Test
    void duplicateClockInRejected(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        Session first = a.clockIn("TEST-WS", null);
        AgentException e = assertThrows(AgentException.class,
                () -> a.clockIn("TEST-WS", null));
        assertTrue(e.getMessage().contains("already clocked in"));
        assertEquals(first.sessionId(), a.status().sessionId());
    }

    @Test
    void clockOutIsIdempotent(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("TEST-WS", null);
        Session once = a.clockOut();
        assertNotNull(once.clockOutEpochMilli());
        Session twice = a.clockOut();
        assertEquals(once.sessionId(), twice.sessionId());
        assertEquals(once.clockOutEpochMilli(), twice.clockOutEpochMilli(),
                "repeated clock-out must not create a duplicate end record");
    }

    @Test
    void theBreakStateAndItsEventShareOneTimestamp(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("TEST-WS", null);
        for (int i = 0; i < 50; i++) {
            Session br = a.startBreak("tea " + i);
            SessionEvent ev = br.events().get(br.events().size() - 1);
            assertEquals("BREAK_START", ev.type());
            assertEquals(br.breakStartEpochMilli(), ev.atEpochMilli(), "one instant, not two clock reads");
            a.resume();
        }
    }

    @Test
    void breakPausesCollectionAndResumeRestarts(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("TEST-WS", null);
        assertFalse(a.status().isCollectionPaused());

        Session br = a.startBreak("Lunch");
        assertEquals(SessionState.ON_BREAK, br.state());
        assertEquals("Lunch", br.breakReason());
        assertTrue(br.isCollectionPaused());

        Session re = a.resume();
        assertEquals(SessionState.RUNNING, re.state());
        assertFalse(re.isCollectionPaused());
        assertEquals(br.sessionId(), re.sessionId(), "break/resume keep the same session");
    }

    @Test
    void breakRequiresReasonAndValidState(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        assertThrows(AgentException.class, () -> a.startBreak("Lunch"),
                "cannot break with no active session");
        a.clockIn("TEST-WS", null);
        assertThrows(AgentException.class, () -> a.startBreak("  "),
                "break reason is required");
        assertThrows(AgentException.class, a::resume,
                "cannot resume while running");
        a.startBreak("Lunch");
        assertThrows(AgentException.class, () -> a.startBreak("Again"),
                "cannot break twice");
    }

    @Test
    void openSessionSurvivesRestartWithoutInventedStopTime(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        Session s = a.clockIn("TEST-WS", null);

        // Simulate restart (or the other frontend): new service, same store.
        AgentService restarted = new AgentService(new SessionStore(dir));
        Session rec = restarted.status();
        assertEquals(s.sessionId(), rec.sessionId());
        assertTrue(rec.isActive());
        assertNull(rec.clockOutEpochMilli(), "must not invent a missing stop time");
    }

    @Test
    void clockInRequiresWorkspace(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        assertThrows(AgentException.class, () -> a.clockIn("  ", null));
    }

    /** Regression: brackets, braces, quotes and newlines once corrupted session.json. */
    @org.junit.jupiter.api.Test
    void freeTextBreakReasonSurvivesPersistence(@org.junit.jupiter.api.io.TempDir
            java.nio.file.Path dir) throws Exception {
        AgentService agent = new AgentService(new SessionStore(dir));
        agent.clockIn("TEST-WS", null);
        String reason = "lunch [short] } { \"quoted\" \\ tab\there\nsecond line";
        agent.startBreak(reason);
        Session reloaded = new AgentService(new SessionStore(dir)).status();
        assertEquals(reason, reloaded.breakReason());
        assertEquals(reason, reloaded.events().get(1).reason());
        agent.resume();
        assertEquals(3, new AgentService(new SessionStore(dir)).status().events().size());
    }

    @org.junit.jupiter.api.Test
    void telemetryErrorTextCannotBreakTheLineFormat() {
        com.keyring.collect.TelemetrySample sample = new com.keyring.collect.TelemetrySample(
                "id", "sid", 1L, null, null, null, null, "bad \"thing\"\n} [x]");
        String line = sample.toJsonLine();
        assertFalse(line.contains("\n"));
        assertEquals(sample.error(),
                com.keyring.collect.TelemetrySample.fromJsonLine(line).error());
    }
}
