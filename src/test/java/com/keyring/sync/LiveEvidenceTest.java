package com.keyring.sync;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.analysis.AnalysisEngine;
import com.keyring.analysis.AnalysisOptions;
import com.keyring.analysis.LogEvent;
import com.keyring.analysis.SourceHealth;
import com.keyring.analysis.WindowRecord;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.Json;
import com.keyring.auth.SupabaseClient;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.Observation;
import com.keyring.collect.RobotScreenshots;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.collect.TelemetrySample;
import com.keyring.testkit.FakeSupabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MOCKED: one-minute evidence batches against a fake server (client behaviour, not the hosted project). Covers: off = zero requests; consent timing; only enabled evidence in the
 * observed minute; outage with backoff and catch-up; restart; partial Storage failure; duplicate retries and the final upload; device clock skew; a schema without the batch table;
 * screenshots as a separate consent; a short session that ends before its first capture.
 */
class LiveEvidenceTest {
    @TempDir
    Path dir;

    private String savedConfig;
    private FakeSupabase fake;
    private SessionStore store;
    private AuthStore auth;
    private Outbox outbox;
    private Uploader uploader;
    private EvidenceStore evidence;
    private AgentService agent;
    private ActivitySettings consent, shotsConsent, screenshotConsent;
    private final AtomicLong now = new AtomicLong();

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
        evidence = uploader.evidence();
        consent = ActivitySettings.liveEvidence(store.dir());
        shotsConsent = ActivitySettings.liveScreenshots(store.dir());
        screenshotConsent = ActivitySettings.screenshots(store.dir(), 60, 0);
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

    private LiveEvidence live() {
        return new LiveEvidence(store, outbox, uploader, consent, shotsConsent, screenshotConsent, s -> bound(), now::get, () -> 60);
    }

    private Session start() throws Exception {
        consent.enable(System.currentTimeMillis() - 10_000);
        Session s = agent.clockIn("TEST-WS", "emp-1");
        now.set(s.clockInEpochMilli());
        return s;
    }

    private void sample(String sid, String id, long at) throws Exception {
        evidence.appendSample(new TelemetrySample(id, sid, at, 0.2, 8_000_000_000L, 5_000_000_000L, 3_000_000_000L, null));
    }

    private void probe(String sid, String id, long at) throws Exception {
        evidence.appendObservation(new Observation(id, sid, at, "network", "OK", "/proc/net/dev", Map.of("interfaces", List.of()), null));
    }

    private void shot(String sid, String id, long at) throws Exception {
        byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5};
        evidence.storeCapture(sid, new ScreenshotProvider.Capture(id, at, "display-0", 800, 600, RobotScreenshots.MIME_JPEG, jpeg, RobotScreenshots.sha256Hex(jpeg),
                ScreenshotProvider.Outcome.OK, null), "user-1/" + sid + "/" + id + ".jpg");
    }

    private void logWindow(String sid, long t0) throws Exception {
        AnalysisEngine e = new AnalysisEngine(sid, t0, 0, Set.of("user-journal"), AnalysisOptions.defaults());
        Map<String, SourceHealth> ok = Map.of("user-journal", SourceHealth.ok());
        for (long t = t0 + 5_000; t <= t0 + 50_000; t += 5_000) {
            e.tick(t, (t - t0) * 1_000_000L, ok);
        }
        e.events(List.of(new LogEvent(t0 + 2_000, "user-journal", "APP_CRASH", "error", "editor", null, "a"),
                new LogEvent(t0 + 3_000, "user-journal", "APP_CRASH", "error", "editor", null, "b")), t0 + 4_000);
        for (WindowRecord w : e.advance(t0 + 50_000)) {
            evidence.appendAnalysisWindow(sid, w.toJson());
        }
        evidence.appendAnalysisWindow(sid, e.close(t0 + 50_000, "test").toJson());
    }

    /** Closes the session at a chosen instant (the test clock), with a break inside it, exactly as the agent would have recorded it. */
    private Session finishAt(Session open, long clockOut) throws Exception {
        long t = open.clockInEpochMilli();
        List<com.keyring.agent.SessionEvent> ev = List.of(
                new com.keyring.agent.SessionEvent("e-in", "CLOCK_IN", t, null),
                new com.keyring.agent.SessionEvent("e-bs", "BREAK_START", t + 70_000, "private reason"),
                new com.keyring.agent.SessionEvent("e-rs", "RESUME", t + 100_000, null),
                new com.keyring.agent.SessionEvent("e-out", "CLOCK_OUT", clockOut, null));
        Session done = new Session(open.sessionId(), open.workspaceCode(), open.employeeId(), t, clockOut, com.keyring.agent.SessionState.CLOCKED_OUT, null, null, ev);
        store.save(done);
        outbox.snapshot(done, bound());
        return done;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> counts(Map<String, Object> batch) {
        return (Map<String, Object>) batch.get("counts");
    }

    private static Map<String, Object> row(String json) throws Exception {
        return Json.obj(Json.parse(json), "row");
    }

    private Map<Instant, Map<String, Object>> batchesByMinute() throws Exception {
        Map<Instant, Map<String, Object>> out = new java.util.TreeMap<>();
        for (String b : fake.batches.values()) {
            Map<String, Object> r = Json.obj(Json.parse(b), "batch");
            out.put(Instant.parse(Json.str(r, "minute_start")), r);
        }
        return out;
    }

    @Test
    void offByDefaultSendsNothingAtAll() throws Exception {
        Session s = agent.clockIn("TEST-WS", "emp-1");
        now.set(s.clockInEpochMilli() + 5 * 60_000);
        sample(s.sessionId(), "a", s.clockInEpochMilli() + 1_000);
        LiveEvidence l = live();
        l.tick();
        assertEquals(LiveEvidence.State.OFF, l.status().state());
        assertEquals(0, fake.requestCount);
    }

    @Test
    void aSessionStartedBeforeTheOptInIsNeverSentLive() throws Exception {
        Session s = agent.clockIn("TEST-WS", "emp-1");
        consent.enable(s.clockInEpochMilli() + 5_000);
        now.set(s.clockInEpochMilli() + 5 * 60_000);
        sample(s.sessionId(), "a", s.clockInEpochMilli() + 1_000);
        LiveEvidence l = live();
        l.tick();
        assertEquals(LiveEvidence.State.WAITING, l.status().state());
        assertTrue(l.status().detail().contains("next clock-in"));
        assertEquals(0, fake.requestCount);
    }

    @Test
    void recordsLandInTheMinuteTheyWereObservedAndOnlyCompletedMinutesAreSent() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 5_000);
        sample(sid, "s0b", m0 + 59_999);   // the last millisecond of minute 0
        sample(sid, "s1", m0 + 60_000);    // the first millisecond of minute 1
        probe(sid, "p1", m0 + 70_000);
        logWindow(sid, m0 + 61_000);
        LiveEvidence l = live();
        now.set(m0 + 59_000);              // minute 0 not yet complete
        l.tick();
        assertEquals(0, fake.batches.size(), "an incomplete minute is not sent");
        now.set(m0 + 60_000 + 4_000);      // minute 0 completed (grace passed)
        l.tick();
        Map<Instant, Map<String, Object>> b = batchesByMinute();
        assertEquals(1, b.size());
        Map<String, Object> first = b.get(Instant.ofEpochMilli(m0));
        assertNotNull(first, "the batch is keyed by the UTC minute of observation");
        assertEquals(Instant.ofEpochMilli(m0 + 60_000).toString(), Json.str(first, "minute_end"));
        assertEquals("ws-1", Json.str(first, "workspace_id"));
        assertEquals(sid, Json.str(first, "session_id"));
        assertEquals(2L, ((Number) counts(first).get("telemetry")).longValue());
        assertEquals(2, fake.telemetry.size(), "only the two samples observed inside minute 0 went up");
        for (String body : fake.telemetry.values()) {
            long at = Instant.parse(Json.str(row(body), "at")).toEpochMilli();
            assertTrue(at >= m0 && at < m0 + 60_000, "each record keeps its own observation time");
        }
        now.set(m0 + 2 * 60_000 + 4_000);
        l.tick();
        Map<Instant, Map<String, Object>> b2 = batchesByMinute();
        assertEquals(2, b2.size());
        Map<String, Object> second = b2.get(Instant.ofEpochMilli(m0 + 60_000));
        assertEquals(1L, ((Number) counts(second).get("telemetry")).longValue());
        assertEquals(1L, ((Number) counts(second).get("probes")).longValue());
        assertTrue(counts(second).containsKey("logs"), "approved log windows travel with their minute");
        assertTrue(counts(second).containsKey("findings"));
        assertFalse(fake.analysisFindings.isEmpty(), "log findings arrive in-session");
        assertTrue(fake.analysisWindows.values().stream().noneMatch(w -> w.contains("raw") || w.contains("journalctl")), "no raw journal text");
        assertEquals(LiveEvidence.State.OK, l.status().state(), l.status().detail());
        assertEquals(0, fake.shotMeta.size() + fake.objects.size(), "no screenshots without their own consent");
    }

    @Test
    void anOutageBacksOffThenCatchesUpWithoutDuplicates() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        for (int i = 0; i < 3; i++) {
            sample(sid, "s" + i, m0 + i * 60_000L + 1_000);
        }
        LiveEvidence l = live();
        fake.failWrites = true;
        now.set(m0 + 3 * 60_000 + 4_000);
        l.tick();
        assertEquals(LiveEvidence.State.OFFLINE, l.status().state());
        int during = fake.requestCount;
        now.addAndGet(1_000);
        l.tick();
        assertEquals(during, fake.requestCount, "backoff: no request before the retry time");
        fake.failWrites = false;
        now.addAndGet(10 * 60_000);
        l.tick();
        assertEquals(LiveEvidence.State.OK, l.status().state(), l.status().detail());
        assertEquals(3, fake.batches.size());
        assertEquals(3, fake.telemetry.size(), "each sample exactly once");
        int writes = fake.telemetryWrites;
        now.addAndGet(10 * 60_000);
        l.tick();
        assertEquals(writes, fake.telemetryWrites, "acknowledged minutes are not sent again");
    }

    @Test
    void aRestartResumesFromTheJournalAndADamagedJournalIsHarmless() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 1_000);
        now.set(m0 + 60_000 + 4_000);
        live().tick();
        assertEquals(1, fake.telemetryWrites);
        live().tick();
        assertEquals(1, fake.telemetryWrites, "a new process remembers what the server confirmed");
        Files.writeString(store.dir().resolve("live").resolve(sid + ".evidence.json"), "{ not json");
        now.addAndGet(10 * 60_000);
        live().tick();
        assertEquals(1, fake.telemetry.size(), "a re-send merges by id");
        assertEquals(1, fake.batches.size());
    }

    @Test
    void aPartialStorageFailureNeverAdvertisesTheImageAndRetriesCleanly() throws Exception {
        Session s = start();
        shotsConsent.enable(System.currentTimeMillis() - 10_000);
        screenshotConsent.enable(System.currentTimeMillis() - 10_000);
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 1_000);
        shot(sid, "shot-1", m0 + 2_000);
        LiveEvidence l = live();
        fake.failObjects = true;
        now.set(m0 + 60_000 + 4_000);
        l.tick();
        assertEquals(LiveEvidence.State.OFFLINE, l.status().state());
        assertTrue(fake.shotMeta.isEmpty(), "no metadata row while the object is not stored: the viewer cannot list an unusable image");
        assertTrue(fake.batches.isEmpty(), "and no batch row claims the minute arrived");
        fake.failObjects = false;
        now.addAndGet(10 * 60_000);
        l.tick();
        assertEquals(LiveEvidence.State.OK, l.status().state(), l.status().detail());
        assertEquals(1, fake.shotMeta.size());
        assertEquals(1, fake.objects.size());
        assertEquals(1, fake.batches.size());
        assertEquals(1L, ((Number) counts(batchesByMinute().values().iterator().next()).get("screenshots")).longValue());
    }

    @Test
    void screenshotsNeedTheirOwnConsentAndOnlyCoverCapturesAfterIt() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        shot(sid, "shot-1", m0 + 2_000);
        sample(sid, "s0", m0 + 1_000);
        screenshotConsent.enable(System.currentTimeMillis() - 10_000);   // the base screenshot consent alone is NOT consent to in-session upload
        LiveEvidence l = live();
        now.set(m0 + 60_000 + 4_000);
        l.tick();
        assertEquals(0, fake.objectWrites, "an after-clock-out screenshot opt-in is not consent to send during the session");
        assertEquals(1, fake.telemetry.size(), "other consented evidence still goes");
        // consent given AFTER this session started does not cover it either
        shotsConsent.enable(s.clockInEpochMilli() + 30_000);
        now.addAndGet(10 * 60_000);
        l.tick();
        assertEquals(0, fake.objectWrites);
    }

    @Test
    void theFinalUploadMergesTheSameRecordsAndFillsTheRemainingMinutesWithoutChangingTheSession() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 1_000);
        sample(sid, "s1", m0 + 61_000);
        sample(sid, "s2", m0 + 121_000);
        LiveEvidence l = live();
        uploader.setLiveEvidence(l);
        now.set(m0 + 2 * 60_000 + 4_000);
        l.tick();                       // minutes 0 and 1 live
        assertEquals(2, fake.batches.size());
        assertTrue(fake.events.values().stream().noneMatch(e -> e.contains("private reason")));
        long outAt = m0 + 3 * 60_000 + 20_000;
        Session done = finishAt(s, outAt);
        List<Uploader.Result> r = uploader.upload(null);
        assertTrue(r.get(0).uploaded(), r.get(0).message());
        assertEquals(3, fake.telemetry.size(), "no duplicates after the final upload");
        assertEquals(3, fake.batches.size(), "the final upload wrote the batch row of the minute not sent live");
        Map<String, Object> sess = Json.obj(Json.parse(fake.sessions.get(sid)), "session");
        assertEquals(Instant.ofEpochMilli(outAt).toString(), Json.str(sess, "clock_out_at"));
        assertTrue(fake.events.values().stream().anyMatch(e -> e.contains("private reason")), "the break reason arrives only with the final upload");
        assertFalse(Files.exists(store.dir().resolve("live").resolve(sid + ".evidence.json")), "journal removed after the final upload");
        int writes = fake.telemetryWrites;
        now.addAndGet(10 * 60_000);
        l.tick();
        assertEquals(writes, fake.telemetryWrites, "nothing is sent live for a session already uploaded in full");
    }

    @Test
    void aBreakAndAClockOutInTheMiddleOfAMinuteFlushTheRemainder() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 1_000);
        sample(sid, "s3", m0 + 3 * 60_000 + 5_000);   // inside the final, partial minute
        LiveEvidence l = live();
        now.set(m0 + 3 * 60_000 + 20_000);
        Session done = finishAt(s, m0 + 3 * 60_000 + 20_000);
        l.tick();                                      // the session is finished but not yet uploaded: the remainder is flushed
        Map<Instant, Map<String, Object>> b = batchesByMinute();
        assertEquals(2, b.size());
        assertNotNull(b.get(Instant.ofEpochMilli(m0 + 3 * 60_000)), "the last partial minute is flushed at clock-out");
        assertTrue(fake.events.values().stream().noneMatch(e -> e.contains("private reason")), "break reasons stay on the after-clock-out path");
        assertNotNull(done);
    }

    @Test
    void recordsWithADeviceClockOutsideTheSessionAreNotMisfiledAndStillArriveAtTheEnd() throws Exception {
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "early", m0 - 2 * 3_600_000L);   // device clock two hours behind
        sample(sid, "late", m0 + 3 * 3_600_000L);    // and one three hours ahead
        sample(sid, "ok", m0 + 1_000);
        LiveEvidence l = live();
        now.set(m0 + 60_000 + 4_000);
        l.tick();
        assertEquals(1, fake.telemetry.size(), "only the record inside the session's minutes goes live");
        agent.clockOut();
        assertTrue(uploader.upload(null).get(0).uploaded());
        assertEquals(3, fake.telemetry.size(), "the final upload still delivers everything");
    }

    @Test
    void aSchemaWithoutTheBatchTableIsReportedAndTheFinalUploadStillWorks() throws Exception {
        fake.batchesUnsupported = true;
        Session s = start();
        long m0 = LiveEvidence.minuteOf(s.clockInEpochMilli());
        String sid = s.sessionId();
        sample(sid, "s0", m0 + 1_000);
        LiveEvidence l = live();
        uploader.setLiveEvidence(l);
        now.set(m0 + 60_000 + 4_000);
        l.tick();
        assertEquals(LiveEvidence.State.UNSUPPORTED, l.status().state());
        assertTrue(l.status().detail().contains("does not support minute batches"));
        assertEquals(0, fake.telemetry.size(), "nothing is sent live to a schema that cannot index it");
        assertTrue(fake.batches.isEmpty());
        agent.clockOut();
        assertTrue(uploader.upload(null).get(0).uploaded());
        assertEquals(1, fake.telemetry.size());
        assertTrue(fake.batches.isEmpty());
    }

    @Test
    void aShortSessionThatEndsBeforeItsFirstCaptureIsNotAnError() throws Exception {
        Session s = start();
        shotsConsent.enable(System.currentTimeMillis() - 10_000);
        screenshotConsent.enable(System.currentTimeMillis() - 10_000);
        String sid = s.sessionId();
        sample(sid, "s0", s.clockInEpochMilli() + 1_000);
        LiveEvidence l = live();
        uploader.setLiveEvidence(l);
        agent.clockOut();                                   // ended after seconds, long before a 60 s capture
        now.set(s.clockInEpochMilli() + 30_000);
        l.tick();
        assertEquals(LiveEvidence.State.OK, l.status().state(), l.status().detail());
        assertTrue(uploader.upload(null).get(0).uploaded());
        assertEquals(0, fake.shotMeta.size());
        assertEquals(0, fake.objects.size());
        assertFalse(fake.batches.isEmpty() && fake.telemetry.isEmpty(), "the evidence that exists still arrived");
    }

    @Test
    void sendableMinutesFollowTheObservedClockNotTheSendTime() {
        long t0 = Instant.parse("2026-12-05T09:12:08Z").toEpochMilli();
        Session s = new Session("sid", "TEST-WS", "emp-1", t0, null, com.keyring.agent.SessionState.RUNNING, null, null);
        assertEquals(List.of(), LiveEvidence.sendableMinutes(s, t0 + 10_000));
        assertEquals(List.of(Instant.parse("2026-12-05T09:12:00Z").toEpochMilli()), LiveEvidence.sendableMinutes(s, Instant.parse("2026-12-05T09:13:04Z").toEpochMilli()));
        Session done = new Session("sid", "TEST-WS", "emp-1", t0, Instant.parse("2026-12-05T09:15:33Z").toEpochMilli(), com.keyring.agent.SessionState.CLOCKED_OUT, null, null);
        assertEquals(4, LiveEvidence.sendableMinutes(done, t0 + 999_999_999L).size(), "09:12, 09:13, 09:14 and the final partial 09:15");
        assertEquals(Instant.parse("2026-12-05T09:15:00Z").toEpochMilli(), (long) LiveEvidence.sendableMinutes(done, 0).get(3));
    }
}
