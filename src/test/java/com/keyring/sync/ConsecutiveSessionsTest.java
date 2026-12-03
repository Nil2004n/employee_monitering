package com.keyring.sync;

import com.keyring.activity.RatingEngine;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionEvent;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.Json;
import com.keyring.auth.MembershipCache;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.testkit.FakeSupabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression: a new session used to start with the previous session's events, so its upload re-sent the old event
 * ids under the new session id and its eligible running time included the previous session. Two consecutive sessions
 * on one profile, each with a break and a resume, must stay completely separate.
 */
class ConsecutiveSessionsTest {
    @TempDir
    Path dir;

    private String savedConfigProp;
    private FakeSupabase fake;
    private SessionStore store;
    private Outbox outbox;
    private AuthStore auth;

    @BeforeEach
    void setUp() throws Exception {
        savedConfigProp = System.getProperty("keyring.config");
        fake = new FakeSupabase();
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, "supabase.url=" + fake.baseUrl() + "\nsupabase.anon.key=test-anon\n");
        System.setProperty("keyring.config", p.toString());
        SupabaseConfig.load();
        fake.employees.put("user-1", Map.of("id", "emp-1", "tenant_id", "t-1", "email", "t@example.com"));
        fake.memberships.put("emp-1", List.of(Map.of("id", "ws-1", "code", "TEST-WS", "name", "T", "tenant_id", "t-1")));
        store = new SessionStore(dir);
        auth = new AuthStore(store, false);
        auth.save(new AuthState("user-1", "t@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        new MembershipCache(store).save("user-1", new SupabaseClient(fake.baseUrl(), "test-anon",
                HttpClient.newHttpClient()).listMemberships("tok", "user-1"));
        outbox = new Outbox(store);
    }

    @AfterEach
    void tearDown() {
        fake.close();
        if (savedConfigProp == null) {
            System.clearProperty("keyring.config");
        } else {
            System.setProperty("keyring.config", savedConfigProp);
        }
    }

    private Uploader uploader() {
        return new Uploader(store, outbox, auth,
                cfg -> new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient()));
    }

    private static void pause() throws InterruptedException {
        Thread.sleep(40);
    }

    /** Clock in, work, break, work, clock out; returns the closed session. */
    private Session runSession(AgentService agent) throws Exception {
        agent.clockIn("TEST-WS", "emp-1");
        pause();
        agent.startBreak("Lunch");
        pause();
        agent.resume();
        pause();
        return agent.clockOut();
    }

    private Path pendingFile(String sid) {
        return dir.resolve("outbox").resolve("pending").resolve(sid + ".json");
    }

    @Test
    void eachSessionOwnsOnlyItsOwnEventsAndUploadsStayWithTheirSession() throws Exception {
        AgentService agent = new AgentService(store, ws -> { },
                done -> outbox.snapshot(done, new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null)));
        Session s1 = runSession(agent);
        byte[] s1Snapshot = Files.readAllBytes(pendingFile(s1.sessionId()));
        pause();
        Session s2 = runSession(agent);

        // 1. The new session starts with its own CLOCK_IN only, and the ids are disjoint.
        assertNotEquals(s1.sessionId(), s2.sessionId());
        assertEquals(List.of("CLOCK_IN", "BREAK_START", "RESUME", "CLOCK_OUT"),
                s1.events().stream().map(SessionEvent::type).toList());
        assertEquals(List.of("CLOCK_IN", "BREAK_START", "RESUME", "CLOCK_OUT"),
                s2.events().stream().map(SessionEvent::type).toList());
        Set<String> ids1 = new HashSet<>();
        s1.events().forEach(e -> ids1.add(e.id()));
        Set<String> ids2 = new HashSet<>();
        s2.events().forEach(e -> ids2.add(e.id()));
        assertEquals(4, ids1.size());
        assertEquals(4, ids2.size());
        assertTrue(java.util.Collections.disjoint(ids1, ids2), "event ids must not be shared between sessions");
        assertTrue(s2.events().get(0).atEpochMilli() >= s1.clockOutEpochMilli(), "nothing of session 1 inside session 2");

        // 2. The previous closed session and its queued snapshot are unchanged by the next clock-in.
        assertArrayEquals(s1Snapshot, Files.readAllBytes(pendingFile(s1.sessionId())));

        // 3. Eligible running time is each session's own, minus its break.
        long run1 = (s1.events().get(1).atEpochMilli() - s1.events().get(0).atEpochMilli())
                + (s1.events().get(3).atEpochMilli() - s1.events().get(2).atEpochMilli());
        long run2 = (s2.events().get(1).atEpochMilli() - s2.events().get(0).atEpochMilli())
                + (s2.events().get(3).atEpochMilli() - s2.events().get(2).atEpochMilli());
        assertEquals(run1, RatingEngine.runningMs(s1));
        assertEquals(run2, RatingEngine.runningMs(s2));
        assertTrue(RatingEngine.runningMs(s2) < s2.clockOutEpochMilli() - s2.clockInEpochMilli(), "the break is excluded");
        assertTrue(RatingEngine.runningMs(s2) < run1 + run2 && run2 > 0, "session 1 is not counted in session 2");

        // 4. Upload: every event row references the session it was created in.
        List<Uploader.Result> results = uploader().upload(null);
        assertEquals(2, results.size());
        for (Uploader.Result r : results) {
            assertTrue(r.uploaded(), r.message());
        }
        assertEquals(8, fake.events.size(), "4 events per session, none duplicated or re-pointed");
        Map<String, String> sessionOfEvent = new LinkedHashMap<>();
        for (String row : fake.events.values()) {
            Map<String, Object> o = Json.obj(Json.parse(row), "row");
            sessionOfEvent.put(String.valueOf(o.get("id")), String.valueOf(o.get("session_id")));
        }
        for (String id : ids1) {
            assertEquals(s1.sessionId(), sessionOfEvent.get(id));
        }
        for (String id : ids2) {
            assertEquals(s2.sessionId(), sessionOfEvent.get(id));
        }
        assertEquals(2, fake.sessions.size());

        // 5. Replaying session 2 does not touch session 1's rows.
        Map<String, String> before = new LinkedHashMap<>(fake.events);
        String s1Row = fake.sessions.get(s1.sessionId());
        Files.deleteIfExists(dir.resolve("outbox/uploaded/" + s2.sessionId() + ".json"));
        outbox.snapshot(new AgentService(store).status(), new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null));
        assertTrue(uploader().upload(null).stream().anyMatch(Uploader.Result::uploaded));
        assertEquals(before, fake.events, "replay changes no event row");
        assertEquals(s1Row, fake.sessions.get(s1.sessionId()));
        assertEquals(8, fake.events.size());
        assertEquals(new ArrayList<>(before.keySet()), new ArrayList<>(fake.events.keySet()));
    }
}
