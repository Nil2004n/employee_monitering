package com.keyring.sync;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.Json;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MOCKED: live updates (slice 1) against a fake server; proves client behaviour, not the hosted project. Off by default and zero requests when off;
 * only start, break, resume and finish (never a reason); applies from the NEXT clock-in; offline buffering with backoff; no duplicates, also across the
 * final after-clock-out upload; the live path never regresses a session that was uploaded in full.
 */
class LiveSyncTest {
    @TempDir
    Path dir;

    private String savedConfig;
    private FakeSupabase fake;
    private SessionStore store;
    private AuthStore auth;
    private Outbox outbox;
    private Uploader uploader;
    private AgentService agent;
    private ActivitySettings consent;
    private final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);

    @BeforeEach
    void setUp() throws Exception {
        savedConfig = System.getProperty("keyring.config");
        fake = new FakeSupabase();
        Path props = dir.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=" + fake.baseUrl() + "\nsupabase.anon.key=test-anon\nauth.persist-tokens=false\n");
        System.setProperty("keyring.config", props.toString());
        fake.employees.put("user-1", Map.of("id", "emp-1", "tenant_id", "t-1", "email", "tester@example.com"));
        fake.memberships.put("emp-1", List.of(Map.of("id", "ws-1", "code", "TEST-WS", "name", "Test", "tenant_id", "t-1")));
        store = new SessionStore(Files.createDirectories(dir.resolve("profile")));
        auth = new AuthStore(store, false);
        auth.save(new AuthState("user-1", "tester@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        outbox = new Outbox(store);
        agent = new AgentService(store, ws -> { }, done -> outbox.snapshot(done, bound()));
        uploader = new Uploader(store, outbox, auth, cfg -> new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient()));
        consent = ActivitySettings.live(store.dir());
    }

    @AfterEach
    void tearDown() {
        fake.close();
        if (savedConfig == null) {
            System.clearProperty("keyring.config");
        } else {
            System.setProperty("keyring.config", savedConfig);
        }
    }

    private static Outbox.Binding bound() {
        return new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null);
    }

    private LiveSync live() {
        return new LiveSync(store, outbox, uploader, consent, s -> bound(), nanos::get);
    }

    private static Map<String, Object> row(String json) throws Exception {
        return Json.obj(Json.parse(json), "row");
    }

    private void backoffPassed() {
        nanos.addAndGet(10 * 60 * 1_000_000_000L);
    }

    @Test
    void offByDefaultSendsNothingAtAll() throws Exception {
        LiveSync live = live();
        agent.clockIn("TEST-WS", "emp-1");
        agent.startBreak("Lunch");
        live.tick();
        assertEquals(LiveSync.State.OFF, live.status().state());
        assertEquals(0, fake.requestCount, "with live updates off the agent must not contact the server for them");
        assertTrue(fake.sessions.isEmpty() && fake.events.isEmpty());
    }

    @Test
    void appliesOnlyFromTheNextClockIn() throws Exception {
        LiveSync live = live();
        Session s = agent.clockIn("TEST-WS", "emp-1");
        consent.enable(s.clockInEpochMilli() + 5_000);   // turned on AFTER this session started
        live.tick();
        assertEquals(LiveSync.State.WAITING, live.status().state());
        assertTrue(live.status().detail().contains("next clock-in"));
        assertEquals(0, fake.requestCount, "a session that started before the opt-in is never sent live");
        agent.clockOut();
        live.tick();
        assertEquals(0, fake.requestCount);
        // the next session is live
        consent.enable(System.currentTimeMillis() - 1);
        Session next = agent.clockIn("TEST-WS", "emp-1");
        live.tick();
        assertEquals(LiveSync.State.OK, live.status().state(), live.status().detail());
        assertTrue(fake.sessions.containsKey(next.sessionId()));
    }

    @Test
    void sendsOnlyTheFourEventsAndNeverAReason() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync live = live();
        Session s = agent.clockIn("TEST-WS", "emp-1");
        live.tick();
        assertEquals(1, fake.events.size());
        Map<String, Object> open = Json.obj(Json.parse(fake.sessions.get(s.sessionId())), "session");
        assertNull(Json.str(open, "clock_out_at"), "an open session has no clock-out, and none is invented");
        assertEquals("ws-1", Json.str(open, "workspace_id"));
        agent.startBreak("Doctor appointment about my knee");
        live.tick();
        agent.resume();
        live.tick();
        agent.clockOut();
        live.tick();
        assertEquals(4, fake.events.size());
        for (String body : fake.events.values()) {
            Map<String, Object> e = row(body);
            assertTrue(List.of("CLOCK_IN", "BREAK_START", "RESUME", "CLOCK_OUT").contains(Json.str(e, "type")));
            assertNull(Json.str(e, "reason"), "the free-text reason is not sent live");
            assertFalse(body.contains("Doctor") || body.contains("knee"));
        }
        assertNotNull(Json.str(Json.obj(Json.parse(fake.sessions.get(s.sessionId())), "session"), "clock_out_at"), "finish carries the clock-out");
        assertEquals(0, fake.telemetryWrites);
        assertEquals(0, fake.shotMetaWrites);
        assertEquals(0, fake.objectWrites);
        assertTrue(fake.observations.isEmpty() && fake.activityWindows.isEmpty() && fake.analysisWindows.isEmpty(), "nothing else goes up live");
        assertEquals(LiveSync.State.OK, live.status().state());
        assertEquals(0, live.status().waiting());
    }

    @Test
    void offlineEventsWaitAndGoUpOnceWithBackoffAndNoDuplicates() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync live = live();
        agent.clockIn("TEST-WS", "emp-1");
        fake.failWrites = true;   // the server is unreachable / failing
        live.tick();
        assertEquals(LiveSync.State.OFFLINE, live.status().state());
        assertEquals(1, live.status().waiting());
        int during = fake.requestCount;
        live.tick();
        live.tick();
        assertEquals(during, fake.requestCount, "backoff: no hammering while it is failing");
        agent.startBreak("x");
        agent.resume();
        fake.failWrites = false;
        backoffPassed();
        live.tick();
        assertEquals(LiveSync.State.OK, live.status().state(), live.status().detail());
        assertEquals(3, fake.events.size(), "all three waiting events arrived, once each");
        int eventsWrites = fake.eventWrites;
        live.tick();
        live.tick();
        assertEquals(eventsWrites, fake.eventWrites, "nothing is re-sent once acknowledged");
    }

    @Test
    void aRestartResumesWithoutResendingAndADamagedJournalIsHarmless() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync first = live();
        Session s = agent.clockIn("TEST-WS", "emp-1");
        first.tick();
        assertEquals(1, fake.eventWrites);
        LiveSync restarted = live();   // a new process, same profile
        restarted.tick();
        assertEquals(1, fake.eventWrites, "the journal remembers what the server confirmed");
        // a damaged journal is ignored: events are re-sent, and the upsert merges them into the same rows
        Path journal = store.dir().resolve("live").resolve(s.sessionId() + ".json");
        assertTrue(Files.isRegularFile(journal));
        Files.writeString(journal, "{ not json");
        live().tick();
        assertEquals(1, fake.events.size(), "no duplicate rows");
    }

    @Test
    void theFinalUploadMergesAndAddsReasonsAndTheLivePathNeverRegressesIt() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync live = live();
        Session s = agent.clockIn("TEST-WS", "emp-1");
        live.tick();
        agent.startBreak("Lunch");
        live.tick();
        agent.resume();
        agent.clockOut();
        live.tick();
        assertEquals(4, fake.events.size());
        assertTrue(fake.events.values().stream().noneMatch(b -> b.contains("Lunch")));
        // the normal after-clock-out upload sends the same ids again: they merge, and the reason arrives
        List<Uploader.Result> results = uploader.upload(null);
        assertTrue(results.get(0).uploaded(), results.get(0).message());
        assertEquals(4, fake.events.size(), "no duplicates after the final upload");
        assertEquals(1, fake.events.values().stream().filter(b -> b.contains("BREAK_START") && b.contains("Lunch")).count(), "the break reason is added by the final upload");
        String closed = fake.sessions.get(s.sessionId());
        int sessionWrites = fake.sessionWrites, eventWrites = fake.eventWrites;
        live.tick();
        live.tick();
        assertEquals(sessionWrites, fake.sessionWrites, "a session uploaded in full is left alone: its clock-out cannot be overwritten by an open copy");
        assertEquals(eventWrites, fake.eventWrites);
        assertEquals(closed, fake.sessions.get(s.sessionId()));
        assertFalse(Files.exists(store.dir().resolve("live").resolve(s.sessionId() + ".json")), "its journal is removed");
    }

    @Test
    void ifTheFinalUploadWinsTheRaceTheLateLiveSendIsSkipped() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync live = live();
        agent.clockIn("TEST-WS", "emp-1");
        fake.failWrites = true;   // live sends fail all session long
        live.tick();
        agent.clockOut();
        fake.failWrites = false;
        assertTrue(uploader.upload(null).get(0).uploaded());
        int before = fake.requestCount;
        backoffPassed();
        live.tick();
        assertEquals(before, fake.requestCount, "no request at all for an already-uploaded session");
        assertEquals(2, fake.events.size());
    }

    @Test
    void turningItOffStopsSendingAtOnceAndTheFinalUploadStillHasEverything() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        LiveSync live = live();
        agent.clockIn("TEST-WS", "emp-1");
        live.tick();
        assertEquals(1, fake.events.size());
        consent.disable();
        agent.startBreak("b");
        int requests = fake.requestCount;
        live.tick();
        assertEquals(LiveSync.State.OFF, live.status().state());
        assertEquals(requests, fake.requestCount, "no further live sends once it is off");
        agent.resume();
        agent.clockOut();
        assertTrue(uploader.upload(null).get(0).uploaded());
        assertEquals(4, fake.events.size(), "the normal upload still delivers the whole session");
    }

    @Test
    void notSignedInIsReportedAndSendsNothing() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        agent.clockIn("TEST-WS", "emp-1");
        AuthStore nobody = new AuthStore(new SessionStore(Files.createDirectories(dir.resolve("other"))), false);
        LiveSync live = new LiveSync(store, outbox, new Uploader(store, outbox, nobody, cfg -> new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient())),
                consent, s -> bound(), nanos::get);
        live.tick();
        assertEquals(LiveSync.State.AUTH, live.status().state());
        assertEquals(0, fake.eventWrites);
    }

    @Test
    void anUnboundSessionWaits() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        agent.clockIn("TEST-WS", "emp-1");
        LiveSync live = new LiveSync(store, outbox, uploader, consent, s -> Outbox.Binding.unbound(), nanos::get);
        live.tick();
        assertEquals(LiveSync.State.WAITING, live.status().state());
        assertEquals(0, fake.requestCount);
    }
}
