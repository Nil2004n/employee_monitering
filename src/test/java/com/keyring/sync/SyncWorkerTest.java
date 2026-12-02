package com.keyring.sync;

import com.keyring.agent.AgentException;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.collect.TelemetrySample;
import com.keyring.testkit.FakeSupabase;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED server. Scheduling is driven with a fake monotonic clock. */
class SyncWorkerTest {
    @TempDir
    Path dir;

    private FakeSupabase fake;
    private String savedConfig;
    private final AtomicLong nanos = new AtomicLong();
    private static final SyncWorker.Policy POLICY = new SyncWorker.Policy(
            Duration.ofMillis(50), Duration.ofSeconds(5), Duration.ofMinutes(5),
            Duration.ofHours(6));

    @BeforeEach
    void start() throws Exception {
        savedConfig = System.getProperty("keyring.config");
        fake = new FakeSupabase();
        fake.employees.put("user-1",
                Map.of("id", "emp-1", "tenant_id", "t-1", "email", "t@example.com"));
        fake.memberships.put("emp-1", List.of(
                Map.of("id", "ws-1", "code", "TEST-WS", "name", "Test", "tenant_id", "t-1")));
    }

    @AfterEach
    void stop() {
        fake.close();
        if (savedConfig == null) {
            System.clearProperty("keyring.config");
        } else {
            System.setProperty("keyring.config", savedConfig);
        }
    }

    private AppContext context(String url) throws Exception {
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, "supabase.url=" + url + "\nsupabase.anon.key=test-anon\n"
                + "auth.persist-tokens=true\n");
        System.setProperty("keyring.config", p.toString());
        return AppContext.open(new SessionStore(dir), SupabaseConfig.load());
    }

    private static void signIn(AppContext ctx, long expiresIn) throws Exception {
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref",
                System.currentTimeMillis() + expiresIn));
        ctx.memberships().save("user-1", List.of(
                new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
    }

    private static String closedSession(AppContext ctx) throws Exception {
        String sid = ctx.agent().clockIn("TEST-WS", ctx.employeeFor("TEST-WS")).sessionId();
        ctx.evidence().appendSample(new TelemetrySample(UUID.randomUUID().toString(), sid,
                System.currentTimeMillis(), 0.5, 100L, 50L, 50L, null));
        byte[] jpg = {1, 2, 3};
        ctx.evidence().storeCapture(sid, new ScreenshotProvider.Capture(
                UUID.randomUUID().toString(), System.currentTimeMillis(), "display-0", 10, 10,
                "image/jpeg", jpg, "hash", ScreenshotProvider.Outcome.OK, null),
                "user-1/" + sid + "/x.jpg");
        ctx.agent().clockOut();
        return sid;
    }

    private SyncWorker worker(AppContext ctx, double random) {
        return new SyncWorker(ctx, POLICY, () -> random, nanos::get);
    }

    private void advance(Duration d) {
        nanos.addAndGet(d.toNanos());
    }

    @Test
    void retriesAfterConnectivityReturnsWithoutDuplicates() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        String sid = closedSession(ctx);
        fake.failObjects = true; // boundaries succeed, evidence fails
        SyncWorker w = worker(ctx, 0.5);
        w.runDue();
        assertEquals(SyncWorker.State.RETRYING, w.state());
        assertTrue(ctx.outbox().isPartial(sid), "times confirmed, evidence pending");
        assertFalse(ctx.outbox().isUploaded(sid));
        assertTrue(ctx.evidence().hasSession(sid), "nothing deleted before acknowledgement");

        int writes = fake.sessionWrites;
        w.runDue();
        assertEquals(writes, fake.sessionWrites, "no attempt during backoff");

        fake.failObjects = false;
        advance(Duration.ofMinutes(5));
        w.runDue();
        assertEquals(SyncWorker.State.IDLE, w.state());
        assertTrue(ctx.outbox().isUploaded(sid));
        assertFalse(ctx.outbox().isPartial(sid));
        assertFalse(ctx.evidence().hasSession(sid));
        assertEquals(1, fake.sessions.size());
        assertEquals(1, fake.telemetry.size());
        assertEquals(1, fake.objects.size());
        assertEquals(1, fake.shotMeta.size());
    }

    @Test
    void backoffGrowsIsJitteredAndBounded() throws Exception {
        AppContext ctx = context("http://127.0.0.1:1"); // nothing listens: offline
        signIn(ctx, 3_600_000);
        closedSession(ctx);
        SyncWorker low = worker(ctx, 0.0);
        long previous = 0;
        for (int i = 0; i < 12; i++) {
            low.runDue();
            assertEquals(SyncWorker.State.OFFLINE, low.state());
            long wait = low.delayRemainingMillis();
            assertTrue(wait >= previous, "never shrinks");
            assertTrue(wait <= Duration.ofMinutes(5).toMillis());
            previous = wait;
            advance(Duration.ofMillis(wait));
        }
        assertEquals(150_000, previous, "half the cap at minimum jitter");
        SyncWorker high = worker(ctx, 0.999);
        high.runDue();
        assertTrue(high.delayRemainingMillis() > 4_000, "first delay is near base");
        assertEquals(1, ctx.outbox().pendingCount(), "restart or failure keeps the record");
    }

    @Test
    void rejectedRefreshStopsRetryingUntilTheEmployeeSignsIn() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, -1_000); // expired: needs refresh
        String sid = closedSession(ctx);
        fake.tokenExchangeFails = true;
        SyncWorker w = worker(ctx, 0.5);
        w.runDue();
        assertEquals(SyncWorker.State.AUTH_REQUIRED, w.state());
        assertNotNull(ctx.auth().current(), "identity kept for attribution");
        for (int i = 0; i < 5; i++) {
            advance(Duration.ofHours(1));
            w.runDue();
        }
        assertEquals(SyncWorker.State.AUTH_REQUIRED, w.state());
        assertEquals(0, fake.sessionWrites);

        fake.tokenExchangeFails = false;
        signIn(ctx, 3_600_000); // the explicit sign-in
        w.runDue();
        assertTrue(ctx.outbox().isUploaded(sid));
    }

    @Test
    void networkLossIsNotAnExpiredSignIn() throws Exception {
        AppContext ctx = context("http://127.0.0.1:1");
        signIn(ctx, -1_000);
        closedSession(ctx);
        SyncWorker w = worker(ctx, 0.5);
        w.runDue();
        assertEquals(SyncWorker.State.OFFLINE, w.state());
        assertFalse(ctx.auth().signInNeeded());
    }

    @Test
    void sessionClosedAfterSignInLapsedStillUploads() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        String sid = ctx.agent().clockIn("TEST-WS", "emp-1").sessionId();
        ctx.auth().clear(); // signed out before clock-out: snapshot is unbound
        ctx.agent().clockOut();
        signIn(ctx, 3_600_000);
        worker(ctx, 0.5).runDue();
        assertTrue(ctx.outbox().isUploaded(sid));
    }

    @Test
    void boundariesOfEverySessionGoBeforeAnyEvidence() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        closedSession(ctx);
        closedSession(ctx);
        fake.failObjects = true;
        worker(ctx, 0.5).runDue();
        assertEquals(2, fake.sessions.size(), "a stuck screenshot starves no session record");
    }

    @Test
    void duplicateAndOutOfOrderUploadsDoNotDuplicateRows() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        String first = closedSession(ctx);
        String second = closedSession(ctx);
        Path snapshot = dir.resolve("outbox/pending/" + first + ".json");
        byte[] copy = Files.readAllBytes(snapshot);
        SyncWorker w = worker(ctx, 0.5);
        w.syncNow(second); // newer one first
        w.syncNow(first);
        int events = fake.events.size();
        Files.write(snapshot, copy); // e.g. crash before the move was durable
        Files.delete(dir.resolve("outbox/uploaded/" + first + ".json"));
        w.syncNow(null);
        assertEquals(2, fake.sessions.size());
        assertEquals(events, fake.events.size());
        assertEquals(2, fake.telemetry.size());
    }

    @Test
    void offlineAuthorizationExpiresAndSurvivesClockRollback() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        Session open = ctx.agent().clockIn("TEST-WS", "emp-1");
        assertTrue(ctx.collectionBinding(open).bound());
        Path cache = dir.resolve("membership.json");
        String json = Files.readString(cache);
        for (long shift : new long[] {-8, +3}) { // 8 days old; clock set back 3 days
            long at = System.currentTimeMillis() + Duration.ofDays(shift).toMillis();
            Files.writeString(cache, json.replaceFirst("\"fetchedAt\":\\d+", "\"fetchedAt\":" + at));
            assertFalse(ctx.collectionBinding(open).bound());
            assertTrue(ctx.bindingFor(open).bound(), "recorded work stays attributable");
        }
        ctx.agent().clockOut();
        assertThrows(AgentException.class, () -> ctx.agent().clockIn("TEST-WS", "emp-1"));
        worker(ctx, 0.5).runDue(); // back online: server confirms membership again
        ctx.agent().clockIn("TEST-WS", "emp-1");
    }

    @Test
    void serverRevocationIsLearnedOnline() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        closedSession(ctx);
        fake.memberships.clear();
        SyncWorker w = worker(ctx, 0.5);
        w.runDue();
        assertEquals(SyncWorker.State.BLOCKED, w.state());
        assertTrue(ctx.memberships().load("user-1").isEmpty());
        assertEquals(1, ctx.outbox().pendingCount());
    }

    @Test
    void closeInterruptsAHangingUploadAndKeepsItPending() throws Exception {
        try (java.net.ServerSocket blackHole = new java.net.ServerSocket(0)) {
            AppContext ctx = context("http://127.0.0.1:" + blackHole.getLocalPort());
            signIn(ctx, 3_600_000);
            String sid = closedSession(ctx);
            SyncWorker w = new SyncWorker(ctx, POLICY);
            w.start();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (w.state() != SyncWorker.State.SYNCING && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(SyncWorker.State.SYNCING, w.state());
            long began = System.nanoTime();
            ctx.agent().clockIn("TEST-WS", "emp-1");
            ctx.agent().clockOut();
            assertTrue(System.nanoTime() - began < 2_000_000_000L, "clock-out never waits");
            began = System.nanoTime();
            w.close();
            assertTrue(System.nanoTime() - began < 8_000_000_000L);
            assertFalse(ctx.outbox().isUploaded(sid));
            assertTrue(new EvidenceStore(dir).hasSession(sid));
        }
    }

    @Test
    void observationsUploadAndAMissingTableKeepsTheSessionPartial() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        String sid = ctx.agent().clockIn("TEST-WS", "emp-1").sessionId();
        ctx.evidence().appendObservation(com.keyring.collect.Observation.fromJsonLine(
                "{\"id\":\"o1\",\"sessionId\":\"" + sid + "\",\"at\":1,\"kind\":\"network\","
                        + "\"status\":\"OK\",\"data\":{\"interfaces\":[]}}"));
        ctx.agent().clockOut();
        fake.failPaths.add("/rest/v1/observations");
        SyncWorker w = worker(ctx, 0.5);
        w.runDue();
        assertTrue(ctx.outbox().isPartial(sid));
        assertEquals(1, ctx.evidence().pendingObservations(sid).size(), "kept until confirmed");
        fake.failPaths.clear();
        advance(Duration.ofMinutes(5));
        w.runDue();
        assertTrue(ctx.outbox().isUploaded(sid));
        assertEquals(1, fake.observations.size());
        assertTrue(fake.observations.get("o1").contains("interfaces"));
    }

    @Test
    void anEmptyWorkspaceListIsRecheckedSoonNotAfterHours() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000);
        ctx.memberships().save("user-1", List.of()); // checked just before the workspace was granted
        Path cache = dir.resolve("membership.json");
        String json = Files.readString(cache);
        SyncWorker w = worker(ctx, 0.5);

        long oneMinute = System.currentTimeMillis() - Duration.ofMinutes(1).toMillis();
        Files.writeString(cache, json.replaceFirst("\"fetchedAt\":\\d+", "\"fetchedAt\":" + oneMinute));
        w.runDue();
        assertTrue(ctx.memberships().load("user-1").isEmpty(), "too soon to ask again");

        long tenMinutes = System.currentTimeMillis() - Duration.ofMinutes(10).toMillis();
        Files.writeString(cache, json.replaceFirst("\"fetchedAt\":\\d+", "\"fetchedAt\":" + tenMinutes));
        w.runDue();
        assertEquals("TEST-WS", ctx.memberships().load("user-1").get(0).workspaceCode());
    }

    @Test
    void aNonEmptyListKeepsTheLongInterval() throws Exception {
        AppContext ctx = context(fake.baseUrl());
        signIn(ctx, 3_600_000); // one workspace cached
        Path cache = dir.resolve("membership.json");
        String json = Files.readString(cache);
        long tenMinutes = System.currentTimeMillis() - Duration.ofMinutes(10).toMillis();
        Files.writeString(cache, json.replaceFirst("\"fetchedAt\":\\d+", "\"fetchedAt\":" + tenMinutes));
        fake.memberships.clear(); // would empty the cache if it were asked
        worker(ctx, 0.5).runDue();
        assertEquals(1, ctx.memberships().load("user-1").size());
    }
}
