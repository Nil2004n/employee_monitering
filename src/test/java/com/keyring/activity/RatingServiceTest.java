package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.collect.EvidenceStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Computed at clock-out from stored windows; no policy means no rating; nothing reaches the findings. */
class RatingServiceTest {
    @TempDir
    Path dir;

    static final String POLICY = "{\"policyVersion\":\"synthetic-1\",\"source\":\"synthetic-local\",\"workspace\":\"W\","
            + "\"defaults\":{\"apps\":{\"code\":\"productive\"}}}";

    String sessionWithWindows(EvidenceStore ev) throws Exception {
        AgentService agent = new AgentService(new SessionStore(dir));
        String sid = agent.clockIn("W", "emp").sessionId();
        Thread.sleep(30);
        var done = agent.clockOut();
        long start = done.clockInEpochMilli();
        long end = done.clockOutEpochMilli();
        ActivityWindow w = new ActivityWindow("w1", sid, start, end, true, "clock-out", true, true, end - start, 0, 0, 0,
                end - start, new java.util.TreeMap<>(Map.of("code", new long[] {end - start, 0, 0})), false, 0,
                new java.util.TreeMap<>(), List.of(), "ok", "xprintidle", "ok", "xprop", 300_000, 2_000, ActivityWindow.VERSION);
        ev.appendActivityWindow(sid, w.toJson());
        return sid;
    }

    @Test
    void withoutAPolicyNoRatingIsGenerated() throws Exception {
        EvidenceStore ev = new EvidenceStore(dir);
        String sid = sessionWithWindows(ev);
        var done = new AgentService(new SessionStore(dir)).status();
        assertNull(new RatingService(dir, ev, "employee").finalizeSession(done));
        assertNull(ev.readRating(sid));
        assertNull(ev.readLastRating());
    }

    @Test
    void aPolicyForAnotherWorkspaceOrAnInvalidOneGeneratesNothing() throws Exception {
        EvidenceStore ev = new EvidenceStore(dir);
        String sid = sessionWithWindows(ev);
        var done = new AgentService(new SessionStore(dir)).status();
        Files.writeString(RatingService.policyFile(dir), POLICY.replace("\"workspace\":\"W\"", "\"workspace\":\"OTHER\""));
        assertNull(new RatingService(dir, ev, "employee").finalizeSession(done));
        Files.writeString(RatingService.policyFile(dir), "{broken");
        assertNull(new RatingService(dir, ev, "employee").finalizeSession(done));
        assertNull(ev.readRating(sid));
    }

    @Test
    void aMatchingPolicyStoresTheRatingWithItsInputsAndVersions() throws Exception {
        EvidenceStore ev = new EvidenceStore(dir);
        String sid = sessionWithWindows(ev);
        var done = new AgentService(new SessionStore(dir)).status();
        Files.writeString(RatingService.policyFile(dir), POLICY);
        RatingEngine.Rating r = new RatingService(dir, ev, "employee").finalizeSession(done);
        assertNotNull(r);
        assertEquals("synthetic-1", r.policyVersion());
        assertEquals("activity-rating/1", r.formulaVersion());
        assertEquals(RatingEngine.Rating.fromJson(ev.readRating(sid)).toJson(), r.toJson());
        assertNotNull(ev.readLastRating());
        assertFalse(r.toJson().contains("code"), "no application name is stored in the rating record");
        // a session with a window set that is far too short for the eligible time is "insufficient", never a number
        assertTrue(r.rated() || r.rating() == null);
    }

    @Test
    void aSessionWithNoWindowsGetsNoRating() throws Exception {
        EvidenceStore ev = new EvidenceStore(dir);
        AgentService agent = new AgentService(new SessionStore(dir));
        agent.clockIn("W", "emp");
        var done = agent.clockOut();
        Files.writeString(RatingService.policyFile(dir), POLICY);
        assertNull(new RatingService(dir, ev, "employee").finalizeSession(done));
    }
}
