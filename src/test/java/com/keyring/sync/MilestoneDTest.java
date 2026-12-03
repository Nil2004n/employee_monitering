package com.keyring.sync;

import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.ConfigException;
import com.keyring.auth.MembershipCache;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.CollectorEngine;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.JdkSensor;
import com.keyring.collect.RobotScreenshots;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.collect.Sensor;
import com.keyring.collect.TelemetrySample;
import com.keyring.testkit.FakeSupabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Milestone D: restart/recovery, failure truthfulness, upload serialization. */
class MilestoneDTest {
    @TempDir
    Path dir;

    private String savedConfigProp;

    @BeforeEach
    void saveSysProps() {
        savedConfigProp = System.getProperty("keyring.config");
    }

    @AfterEach
    void restoreSysProps() {
        if (savedConfigProp == null) {
            System.clearProperty("keyring.config");
        } else {
            System.setProperty("keyring.config", savedConfigProp);
        }
    }

    private void writeConfig(String baseUrl) throws Exception {
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, "supabase.url=" + baseUrl + "\n"
                + "supabase.anon.key=test-anon\n"
                + "auth.persist-tokens=true\n");
        System.setProperty("keyring.config", p.toString());
        SupabaseConfig.load();
    }

    private SupabaseClient clientFor(FakeSupabase fake) {
        return new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
    }

    private void seedMembership(FakeSupabase fake) {
        fake.employees.put("user-1",
                Map.of("id", "emp-1", "tenant_id", "t-1", "email", "tester@example.com"));
        fake.memberships.put("emp-1", List.of(
                Map.of("id", "ws-1", "code", "TEST-WS", "name", "Test", "tenant_id", "t-1")));
    }

    private AuthStore login(SessionStore store) throws Exception {
        AuthStore auth = new AuthStore(store, true);
        auth.save(new AuthState("user-1", "tester@example.com", "tok", "ref",
                System.currentTimeMillis() + 3_600_000L));
        return auth;
    }

    private void cacheMemberships(SessionStore store, FakeSupabase fake) throws Exception {
        List<com.keyring.auth.Membership> ms = clientFor(fake).listMemberships("tok", "user-1");
        new MembershipCache(store).save("user-1", ms);
    }

    private Outbox.Binding bound() {
        return new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null);
    }

    private String completeSession(SessionStore store, Outbox outbox) throws Exception {
        AgentService agent = new AgentService(store, ws -> {},
                done -> outbox.snapshot(done, bound()));
        String sid = agent.clockIn("TEST-WS", "emp-1").sessionId();
        agent.clockOut();
        return sid;
    }

    // ---- upload serialization ----

    @Test
    void uploadLockIsExclusive(@TempDir Path lockDir) throws Exception {
        SessionStore store = new SessionStore(lockDir);
        try (UploadLock first = UploadLock.acquire(store)) {
            assertTrue(new Outbox(store).uploadInProgress());
            UploadBusyException busy = assertThrows(UploadBusyException.class,
                    () -> UploadLock.acquire(store));
            assertTrue(busy.getMessage().contains("already running"));
        }
        assertFalse(new Outbox(store).uploadInProgress());
        try (UploadLock again = UploadLock.acquire(store)) {
            assertNotNull(again);
        }
    }

    @Test
    void concurrentUploadRefusedUsefully() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = login(store);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            completeSession(store, outbox);
            Uploader uploader = new Uploader(store, outbox, auth, cfg -> clientFor(fake));
            try (UploadLock held = UploadLock.acquire(store)) {
                UploadBusyException busy = assertThrows(UploadBusyException.class,
                        () -> uploader.upload(null));
                assertTrue(busy.getMessage().contains("another process"));
            }
            assertEquals(1, outbox.pendingCount(), "refused upload changes nothing");
        }
    }

    // ---- corrupt local state: visible, never silently deleted ----

    @Test
    void corruptSnapshotReportedAndKept() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = login(store);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            String good = completeSession(store, outbox);
            Path bad = store.dir().resolve("outbox/pending/corrupt.json");
            Files.writeString(bad, "{not json", StandardCharsets.UTF_8);

            Uploader uploader = new Uploader(store, outbox, auth, cfg -> clientFor(fake));
            List<Uploader.Result> results = uploader.upload(null);
            assertTrue(results.stream().anyMatch(r -> r.uploaded()),
                    "good session still uploads");
            assertTrue(results.stream().anyMatch(r -> !r.uploaded() && !r.skipped()
                            && r.message().contains("corrupt")),
                    "corrupt snapshot reported, not hidden");
            assertTrue(Files.exists(bad), "corrupt file kept for inspection, never deleted");
            assertTrue(outbox.isUploaded(good), "good session still confirmed");
            Outbox.Failure f = outbox.lastFailure();
            assertNotNull(f, "failure recorded for status display");
            assertTrue(f.message().contains("corrupt"));
        }
    }

    @Test
    void corruptSessionJsonSurfacesInsteadOfVanishing() throws Exception {
        SessionStore store = new SessionStore(dir);
        Files.writeString(store.dir().resolve("session.json"), "{broken",
                StandardCharsets.UTF_8);
        // Phase 2: construction succeeds so the agent can offer recovery, but
        // every operation still reports the damage and nothing overwrites it.
        AgentService agent = new AgentService(store);
        IOException e = assertThrows(IOException.class, agent::status);
        assertTrue(e.getMessage().toLowerCase().contains("corrupt"));
        assertThrows(IOException.class, () -> agent.clockIn("TEST-WS", null));
        assertEquals("{broken", Files.readString(store.dir().resolve("session.json")));

        // Explicit recovery moves it aside; the content is preserved.
        Path kept = store.quarantineIfCorrupt();
        assertEquals("{broken", Files.readString(kept));
        agent.clockIn("TEST-WS", null);
        assertNull(store.quarantineIfCorrupt(), "a readable session is left alone");
    }

    // ---- partial failure truthfulness ----

    @Test
    void partialFailureNeverClaimsTotalSuccess() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = login(store);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            String sid = completeSession(store, outbox);
            EvidenceStore evidence = new EvidenceStore(dir);
            evidence.appendSample(new TelemetrySample("s-1", sid, 1_000L, 0.2,
                    8_000_000_000L, 5_000_000_000L, 3_000_000_000L, null));

            fake.failPaths.add("/rest/v1/telemetry_samples");
            Uploader uploader = new Uploader(store, outbox, auth, cfg -> clientFor(fake));
            List<Uploader.Result> results = uploader.upload(null);
            assertTrue(results.stream().noneMatch(Uploader.Result::uploaded));
            assertNull(outbox.lastUpload(), "no success recorded after a partial failure");
            Outbox.Failure failure = outbox.lastFailure();
            assertNotNull(failure);
            assertFalse(Outbox.suggestAction(failure.message()).isBlank());

            fake.failPaths.clear();
            List<Uploader.Result> retry = uploader.upload(null);
            assertTrue(retry.stream().allMatch(Uploader.Result::uploaded));
            assertNotNull(outbox.lastUpload());
            assertNull(outbox.lastFailure(), "clean run clears the stale failure");
            assertEquals(1, fake.telemetry.size(), "single telemetry batch, no duplicates");
        }
    }

    @Test
    void suggestActionMapping() {
        assertTrue(Outbox.suggestAction("not signed in").contains("keyring login"));
        assertTrue(Outbox.suggestAction("no keyring.properties found").contains("keyring.properties"));
        assertTrue(Outbox.suggestAction("no workspace membership exists").contains("invitation"));
        assertTrue(Outbox.suggestAction("server denied (HTTP 403)").contains("sign in again"));
        assertTrue(Outbox.suggestAction("already running").contains("wait"));
        assertTrue(Outbox.suggestAction("outbox snapshot corrupt").contains("inspection"));
        assertFalse(Outbox.suggestAction("weird unknown boom").isBlank());
    }

    // ---- restart behavior ----

    @Test
    void retryAfterRestartDoesNotDuplicate() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            login(store); // persist=true: survives "restart" via auth.json
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(dir);
            String sid = completeSession(store, outbox);
            evidence.appendSample(new TelemetrySample("s-1", sid, 1_000L, 0.2,
                    8_000_000_000L, 5_000_000_000L, 3_000_000_000L, null));

            fake.failWrites = true;
            Uploader first = new Uploader(store, outbox,
                    new AuthStore(store, true), cfg -> clientFor(fake));
            List<Uploader.Result> failed = first.upload(null);
            assertTrue(failed.stream().noneMatch(Uploader.Result::uploaded));
            assertEquals(1, outbox.pendingCount());

            // New process, same home dir: fresh objects, persisted auth + evidence.
            fake.failWrites = false;
            Uploader second = new Uploader(new SessionStore(dir), new Outbox(new SessionStore(dir)),
                    new AuthStore(new SessionStore(dir), true), cfg -> clientFor(fake));
            List<Uploader.Result> retried = second.upload(null);
            assertTrue(retried.stream().allMatch(Uploader.Result::uploaded));
            assertEquals(1, fake.sessions.size(), "no duplicate session rows");
            assertEquals(1, fake.telemetry.size(), "no duplicate telemetry rows");
            assertFalse(new EvidenceStore(dir).hasSession(sid), "evidence cleared after confirm");
            assertEquals(0, new Outbox(new SessionStore(dir)).pendingCount());
        }
    }

    @Test
    void missingCredentialsAfterRestartAskForLogin() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            // Memory-only sign-in (persist=false): gone after restart.
            AuthStore auth = new AuthStore(store, false);
            auth.save(new AuthState("user-1", "tester@example.com", "tok", "ref",
                    System.currentTimeMillis() + 3_600_000L));
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            completeSession(store, outbox);

            Uploader restarted = new Uploader(new SessionStore(dir),
                    new Outbox(new SessionStore(dir)),
                    new AuthStore(new SessionStore(dir), false),
                    cfg -> clientFor(fake));
            ConfigException e = assertThrows(ConfigException.class,
                    () -> restarted.upload(null));
            assertTrue(e.getMessage().contains("not signed in"));
            assertTrue(Outbox.suggestAction(e.getMessage()).contains("keyring login"));
            assertEquals(1, new Outbox(new SessionStore(dir)).pendingCount(),
                    "pending kept across restart");
        }
    }

    @Test
    void multiplePendingSessionsSurviveRestart() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = login(store);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            AgentService agent = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, bound()));
            agent.clockIn("TEST-WS", "emp-1");
            agent.clockOut();
            agent.clockIn("TEST-WS", "emp-1");
            agent.clockOut();

            // Fresh objects, same dir = restarted app.
            Outbox restarted = new Outbox(new SessionStore(dir));
            assertEquals(2, restarted.pendingCount(), "no session clobbers another");
            Uploader uploader = new Uploader(new SessionStore(dir), restarted,
                    new AuthStore(new SessionStore(dir), true), cfg -> clientFor(fake));
            List<Uploader.Result> results = uploader.upload(null);
            assertEquals(2, results.stream().filter(Uploader.Result::uploaded).count());
            assertEquals(2, fake.sessions.size());
        }
    }

    // ---- unfinished-session recovery ----

    static class SteadySensor implements Sensor {
        @Override
        public Reading read() {
            return new Reading(0.1, 8_000_000_000L, 6_000_000_000L, null);
        }
    }

    static class OneDisplay implements ScreenshotProvider {
        int captures;
        @Override
        public Probe probe() {
            return new Probe(Outcome.OK,
                    List.of(new Display("display-0", 0, 640, 480, true)), null);
        }
        @Override
        public synchronized Capture capture(Display display) {
            captures++;
            byte[] bytes = {(byte) 0xff, (byte) 0xd8, 3, 4};
            return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                    display.id(), 640, 480, RobotScreenshots.MIME_JPEG, bytes,
                    RobotScreenshots.sha256Hex(bytes), Outcome.OK, null);
        }
    }

    private CollectorEngine engineFor(SessionStore store, OneDisplay shots) throws Exception {
        EvidenceStore evidence = new EvidenceStore(store.dir());
        CollectorEngine engine = new CollectorEngine(store, s -> bound(),
                new SteadySensor(), shots, evidence,
                new CollectorEngine.Options(3600, 10, () -> 0, 0.7f, 1 << 30),
                () -> "user-1");
        engine.start();
        return engine;
    }

    @Test
    void restartPausesCollectionUntilAcknowledged() throws Exception {
        SessionStore store = new SessionStore(dir);
        OneDisplay shots = new OneDisplay();
        // Session clocked in BEFORE this collector run (simulates a restart).
        String sid = new AgentService(store).clockIn("TEST-WS", "emp-1").sessionId();
        CollectorEngine engine = engineFor(store, shots);
        try {
            long gen = engine.generation();
            engine.tickOnce(1_000L, gen);
            engine.tickOnce(20_000L, gen);
            EvidenceStore evidence = new EvidenceStore(dir);
            assertEquals(0, evidence.sampleCount(sid), "no sampling during recovery");
            assertTrue(evidence.allShots(sid).isEmpty(), "no capture during recovery");
            var hb = CollectorEngine.readHeartbeat(dir);
            assertTrue(hb.isPresent() && hb.get().lastError() != null
                    && hb.get().lastError().contains("keyring recover"));

            // Explicit acknowledgement resumes collection; the gap stays unrecorded.
            Recovery.Notice notice = Recovery.pending(dir);
            assertNotNull(notice);
            assertEquals(sid, notice.sessionId());
            String summary = Recovery.summarize(notice, evidence);
            assertTrue(summary.contains("NOT coverage")
                    || summary.contains("No telemetry or screenshots were recorded"),
                    summary);
            assertTrue(summary.contains(sid));
            assertTrue(Recovery.acknowledge(dir), "pending notice becomes acknowledged");

            engine.tickOnce(21_000L, gen); // consumed ack: resume, clock restarts
            assertTrue(evidence.sampleCount(sid) >= 1, "sampling resumes after ack");
            assertNull(Recovery.pending(dir), "ack consumed by the collector");
            engine.tickOnce(40_000L, gen); // full interval after ack
            assertEquals(1, shots.captures, "capture schedule restarts after ack");
        } finally {
            engine.stop();
        }
    }

    @Test
    void freshClockInCollectsWithoutRecovery() throws Exception {
        SessionStore store = new SessionStore(dir);
        OneDisplay shots = new OneDisplay();
        CollectorEngine engine = engineFor(store, shots);
        try {
            // Clock-in happens AFTER this collector started: no interruption.
            String sid = new AgentService(store).clockIn("TEST-WS", "emp-1").sessionId();
            long gen = engine.generation();
            engine.tickOnce(1_000L, gen);
            assertEquals(1, new EvidenceStore(dir).sampleCount(sid));
            assertNull(Recovery.pending(dir), "no recovery marker for a fresh session");
        } finally {
            engine.stop();
        }
    }

    @Test
    void staleAckFromEarlierRunRePauses(@TempDir Path dir) throws Exception {
        SessionStore store = new SessionStore(dir);
        OneDisplay shots = new OneDisplay();
        String sid = new AgentService(store).clockIn("TEST-WS", "emp-1").sessionId();

        CollectorEngine first = engineFor(store, shots);
        long gen1 = first.generation();
        first.tickOnce(1_000L, gen1);
        assertNotNull(Recovery.pending(dir), "interruption noticed");
        first.stop(); // collector dies with the marker still pending

        // Human acknowledges while no collector runs (separate keyring recover).
        assertTrue(Recovery.acknowledge(dir));

        // A fresh collector run must NOT trust the stale ack: re-pause.
        CollectorEngine second = engineFor(store, shots);
        try {
            long gen2 = second.generation();
            second.tickOnce(2_000L, gen2);
            assertEquals(0, new EvidenceStore(dir).sampleCount(sid),
                    "stale ack from another run does not authorize collection");
            Recovery.Notice again = Recovery.pending(dir);
            assertNotNull(again);
            assertFalse(again.acknowledged(), "re-marked as pending");

            // Acknowledge again, now for this run: collection resumes.
            assertTrue(Recovery.acknowledge(dir));
            second.tickOnce(3_000L, gen2);
            assertTrue(new EvidenceStore(dir).sampleCount(sid) >= 1);
            assertNull(Recovery.pending(dir), "this run consumed its ack");
        } finally {
            second.stop();
        }
    }

    @Test
    void noteIfAbsentReplacesStaleSession() throws Exception {
        Session a = new Session("aaa", "W", null, 1_000L, null,
                com.keyring.agent.SessionState.RUNNING, null, null);
        Session b = new Session("bbb", "W", null, 2_000L, null,
                com.keyring.agent.SessionState.RUNNING, null, null);
        Recovery.noteIfAbsent(dir, a);
        assertEquals("aaa", Recovery.pending(dir).sessionId());
        Recovery.noteIfAbsent(dir, a);
        assertEquals("aaa", Recovery.pending(dir).sessionId());
        Recovery.noteIfAbsent(dir, b);
        assertEquals("bbb", Recovery.pending(dir).sessionId(), "stale session replaced");
        Recovery.clear(dir);
        assertNull(Recovery.pending(dir));
    }

    @Test
    void clockOutClearsRecovery() throws Exception {
        SessionStore store = new SessionStore(dir);
        AgentService agent = new AgentService(store);
        String sid = agent.clockIn("TEST-WS", "emp-1").sessionId();
        Recovery.noteIfAbsent(dir, agent.status());
        assertNotNull(Recovery.pending(dir));
        // Clock-out via AppContext wiring clears the marker.
        AppContext ctx = AppContext.openForTest(store, SupabaseConfig.loadIfPresent());
        ctx.agent().clockOut();
        assertNull(Recovery.pending(dir), "closed sessions carry no recovery debt");
        assertEquals(sid, ctx.agent().status().sessionId());
    }

    // ---- stale heartbeat / lock recovery ----

    @Test
    void staleHeartbeatNeverBlocksRestart(@TempDir Path home) throws Exception {
        Path hb = home.resolve("collector.json");
        Files.writeString(hb,
                "{\"running\":true,\"pid\":999999999,\"startedAt\":1,\"lastTick\":2,"
                        + "\"sessionId\":null,\"lastError\":null}",
                StandardCharsets.UTF_8);
        var read = CollectorEngine.readHeartbeat(home);
        assertTrue(read.isEmpty() || !read.get().active(),
                "dead pid must not count as a running collector");
        SessionStore store = new SessionStore(home);
        CollectorEngine engine = new CollectorEngine(store, s -> bound(),
                new SteadySensor(), new OneDisplay(), new EvidenceStore(home),
                new CollectorEngine.Options(3600, 3600, () -> 0, 0.7f, 1 << 30), () -> "user-1");
        engine.start(); // lock file present but unlocked: must succeed
        engine.stop();
    }

    @Test
    void corruptSessionSurfacesInHeartbeat(@TempDir Path home) throws Exception {
        SessionStore store = new SessionStore(home);
        Files.writeString(home.resolve("session.json"), "{broken", StandardCharsets.UTF_8);
        CollectorEngine engine = new CollectorEngine(store, s -> bound(),
                new SteadySensor(), new OneDisplay(), new EvidenceStore(home),
                new CollectorEngine.Options(3600, 3600, () -> 0, 0.7f, 1 << 30), () -> "user-1");
        engine.start();
        try {
            engine.tickOnce(1_000L, engine.generation());
            var hb = CollectorEngine.readHeartbeat(home);
            assertTrue(hb.isPresent() && hb.get().lastError() != null
                    && hb.get().lastError().contains("cannot read session"));
        } finally {
            engine.stop();
        }
    }
}
