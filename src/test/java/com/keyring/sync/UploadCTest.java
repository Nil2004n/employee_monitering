package com.keyring.sync;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthStore;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Json;
import com.keyring.auth.MembershipCache;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED: proves client upload behavior, not server RLS. See docs/history/status.md. */
class UploadCTest {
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

    private SupabaseConfig writeConfig(String baseUrl) throws Exception {
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, "supabase.url=" + baseUrl + "\n"
                + "supabase.anon.key=test-anon\n"
                + "auth.persist-tokens=false\n");
        System.setProperty("keyring.config", p.toString());
        return SupabaseConfig.load();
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

    private AuthStore login(SessionStore store, FakeSupabase fake) throws Exception {
        AuthStore auth = new AuthStore(store, false);
        auth.save(new com.keyring.auth.AuthState("user-1", "tester@example.com", "tok", "ref",
                System.currentTimeMillis() + 3_600_000L));
        new MembershipCache(store).save("user-1", clientFor(fake).listMemberships("tok", "user-1"));
        return auth;
    }

    private Outbox.Binding bound() {
        return new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null);
    }

    private Uploader uploader(SessionStore store, Outbox outbox, AuthStore auth, FakeSupabase fake) {
        return new Uploader(store, outbox, auth, cfg -> clientFor(fake));
    }

    private String completeSession(SessionStore store, Outbox outbox) throws Exception {
        AgentService agent = new AgentService(store, ws -> {},
                done -> outbox.snapshot(done, bound()));
        String sid = agent.clockIn("TEST-WS", "emp-1").sessionId();
        agent.clockOut();
        return sid;
    }

    private byte[] jpegBytes() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5};
    }

    private void addSample(EvidenceStore evidence, String sid, String id) throws Exception {
        evidence.appendSample(new TelemetrySample(id, sid, 1_000L, 0.2,
                8_000_000_000L, 5_000_000_000L, 3_000_000_000L, null));
    }

    private void addShot(EvidenceStore evidence, String sid, String shotId) throws Exception {
        byte[] jpeg = jpegBytes();
        evidence.storeCapture(sid, new ScreenshotProvider.Capture(shotId, 2_000L,
                "display-0", 800, 600, RobotScreenshots.MIME_JPEG, jpeg,
                RobotScreenshots.sha256Hex(jpeg), ScreenshotProvider.Outcome.OK, null),
                "user-1/" + sid + "/" + shotId + ".jpg");
    }

    @Test
    void telemetryBatchUploadedWithUnits() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addSample(evidence, sid, "s-1");
            addSample(evidence, sid, "s-2");

            List<Uploader.Result> results = uploader(store, outbox, auth, fake).upload(null);
            assertEquals(1, results.size());
            assertTrue(results.get(0).uploaded(), results.get(0).message());

            assertEquals(2, fake.telemetry.size());
            Map<String, Object> row = Json.obj(
                    Json.parse(fake.telemetry.get("s-1")), "row");
            assertEquals(sid, Json.str(row, "session_id"));
            assertEquals(20.0, ((Number) row.get("cpu_pct")).doubleValue());
            assertEquals(3_000_000_000L, ((Number) row.get("mem_used_bytes")).longValue());
            assertEquals(8_000_000_000L, ((Number) row.get("mem_total_bytes")).longValue());
            assertFalse(evidence.hasSession(sid), "evidence cleared after confirmed upload");
            assertTrue(outbox.isUploaded(sid));
        }
    }

    @Test
    void screenshotObjectAndMetadataUploaded() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-1");

            List<Uploader.Result> results = uploader(store, outbox, auth, fake).upload(null);
            assertTrue(results.get(0).uploaded(), results.get(0).message());

            String key = "user-1/" + sid + "/shot-1.jpg";
            assertArrayEquals(jpegBytes(), fake.objects.get(key));
            assertEquals(1, fake.shotMeta.size());
            Map<String, Object> meta = Json.obj(
                    Json.parse(fake.shotMeta.get("shot-1")), "meta");
            assertEquals("t-1", Json.str(meta, "tenant_id"));
            assertEquals("ws-1", Json.str(meta, "workspace_id"));
            assertEquals("emp-1", Json.str(meta, "employee_id"));
            assertEquals("display-0", Json.str(meta, "display_id"));
            assertEquals("image/jpeg", Json.str(meta, "mime_type"));
            assertEquals(800, ((Number) meta.get("width_px")).intValue());
            assertEquals(600, ((Number) meta.get("height_px")).intValue());
            assertEquals(key, Json.str(meta, "object_path"));
            assertNotNull(Json.str(meta, "sha256"));
        }
    }

    @Test
    void metadataFailureKeepsBothForRetry() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-1");

            fake.failPaths.add("/rest/v1/screenshots");
            Uploader up = uploader(store, outbox, auth, fake);
            List<Uploader.Result> failed = up.upload(null);
            assertFalse(failed.get(0).uploaded());
            // Object landed (upsert-safe), metadata did not: both kept.
            assertEquals(1, fake.objects.size());
            assertTrue(fake.shotMeta.isEmpty());
            assertEquals(1, outbox.pendingCount());
            assertTrue(evidence.hasSession(sid));

            fake.failPaths.clear();
            int objectsBefore = fake.objectWrites;
            List<Uploader.Result> retried = up.upload(null);
            assertTrue(retried.get(0).uploaded(), retried.get(0).message());
            assertEquals(1, fake.shotMeta.size(), "no duplicate metadata");
            assertEquals(1, fake.objects.size(), "same path re-PUT, not duplicated");
            assertEquals(objectsBefore + 1, fake.objectWrites, "retry re-sends the object");
            assertFalse(evidence.hasSession(sid));
        }
    }

    @Test
    void objectFailureKeepsPending() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-1");

            fake.failObjects = true;
            List<Uploader.Result> failed = uploader(store, outbox, auth, fake).upload(null);
            assertFalse(failed.get(0).uploaded());
            assertTrue(fake.shotMeta.isEmpty(), "no metadata without the object");
            assertEquals(1, outbox.pendingCount());
            assertEquals(1, evidence.pendingShots(sid).size());
            assertEquals("failed", evidence.allShots(sid).get(0).uploadState());
        }
    }

    @Test
    void telemetryFailureKeepsEverything() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addSample(evidence, sid, "s-1");

            fake.failPaths.add("/rest/v1/telemetry_samples");
            List<Uploader.Result> failed = uploader(store, outbox, auth, fake).upload(null);
            assertFalse(failed.get(0).uploaded());
            assertEquals(1, outbox.pendingCount());
            assertTrue(evidence.hasSession(sid));
            assertFalse(outbox.isUploaded(sid));
        }
    }

    @Test
    void unboundSessionEvidenceNeverUploaded() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            // Recorded before sign-in: same unbound treatment as the session itself.
            AgentService anon = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, Outbox.Binding.unbound()));
            anon.clockIn("TEST-WS", null);
            String sid = anon.clockOut().sessionId();
            addSample(evidence, sid, "s-1");

            List<Uploader.Result> results = uploader(store, outbox, auth, fake).upload(null);
            assertEquals(1, results.size());
            assertTrue(results.get(0).skipped());
            assertTrue(fake.telemetry.isEmpty());
            assertTrue(evidence.hasSession(sid), "kept locally");
        }
    }

    @Test
    void deniedTelemetrySurfacesAndKeepsPending() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addSample(evidence, sid, "s-1");

            fake.denyWrites = true; // e.g. another employee's session
            List<Uploader.Result> failed = uploader(store, outbox, auth, fake).upload(null);
            assertFalse(failed.get(0).uploaded());
            assertTrue(failed.get(0).message().contains("denied"));
            assertEquals(1, outbox.pendingCount());
        }
    }

    @Test
    void onlySessionFilter() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String first = completeSession(store, outbox);
            String second = completeSession(store, outbox);
            addSample(evidence, first, "s-1");
            addSample(evidence, second, "s-2");

            List<Uploader.Result> results =
                    uploader(store, outbox, auth, fake).upload(second);
            assertEquals(1, results.size());
            assertTrue(results.get(0).uploaded());
            assertEquals(1, fake.telemetry.size());
            assertTrue(fake.telemetry.containsKey("s-2"));
            assertEquals(1, outbox.pendingCount());
        }
    }

    @Test
    void corruptedRemoteBytesDetectedOnRetrieval() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-1");

            SupabaseClient client = clientFor(fake);
            byte[] bytes = evidence.readShotBytes(sid, "shot-1");
            client.uploadObject("tok", "user-1/" + sid + "/shot-1.jpg", bytes, "image/jpeg");
            fake.objects.put("user-1/" + sid + "/shot-1.jpg", new byte[]{0x00});
            byte[] back = client.downloadObject("tok", "user-1/" + sid + "/shot-1.jpg");
            assertFalse(RobotScreenshots.sha256Hex(back)
                    .equals(evidence.findShot("shot-1").sha256()));
        }
    }

    // ---- B1: a missing local screenshot must not hold the session's evidence queue forever ----

    private Path shotFile(String sid, String shotId) {
        return dir.resolve("screenshots").resolve(sid).resolve(shotId + ".jpg");
    }

    @Test
    void aMissingScreenshotIsTerminalAndTheValidOneStillUploads() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-good");
            addShot(evidence, sid, "shot-gone");
            Files.delete(shotFile(sid, "shot-gone"));

            Uploader up = uploader(store, outbox, auth, fake);
            List<Uploader.Result> first = up.upload(null);
            assertTrue(first.get(0).uploaded(), first.get(0).message());
            assertTrue(first.get(0).message().contains("1 screenshot(s) could NOT be uploaded"), first.get(0).message());
            assertEquals(1, fake.shotMeta.size(), "only the valid screenshot has metadata");
            assertTrue(fake.shotMeta.containsKey("shot-good"));
            assertFalse(fake.shotMeta.containsKey("shot-gone"), "the missing one is never claimed as uploaded");
            assertTrue(outbox.isUploaded(sid), "the session completes");
            assertFalse(evidence.hasSession(sid), "no indefinite local store is left behind");

            int objects = fake.objectWrites;
            List<Uploader.Result> second = up.upload(null);
            assertEquals(objects, fake.objectWrites, "nothing is re-sent on a second pass");
            assertEquals(1, fake.shotMeta.size());
            assertTrue(second.isEmpty() || second.get(0).skipped() || second.get(0).uploaded());
        }
    }

    @Test
    void theMissingShotIsRecordedAsUnrecoverableNotDoneAndNotPending() throws Exception {
        Path home = dir;
        EvidenceStore evidence = new EvidenceStore(home);
        addShot(evidence, "sess-1", "shot-gone");
        Files.delete(shotFile("sess-1", "shot-gone"));
        assertThrows(EvidenceStore.UnrecoverableShotException.class, () -> evidence.readShotBytes("sess-1", "shot-gone"));
        evidence.markShot("sess-1", "shot-gone", EvidenceStore.UNRECOVERABLE, "local image missing");
        assertTrue(evidence.pendingShots("sess-1").isEmpty(), "a terminal shot is not retried");
        assertEquals(EvidenceStore.UNRECOVERABLE, evidence.allShots("sess-1").get(0).uploadState());
    }

    @Test
    void aTransientReadErrorStaysRetryableAndNothingIsCleanedUp() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-1");
            // Unreadable for now (permission), NOT missing and NOT provably damaged: must stay retryable.
            Path img = shotFile(sid, "shot-1");
            org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    && !"root".equals(System.getProperty("user.name")));
            Files.setPosixFilePermissions(img, java.util.Set.of());

            Uploader up = uploader(store, outbox, auth, fake);
            List<Uploader.Result> r = up.upload(null);
            assertFalse(r.get(0).uploaded(), "an unreadable-for-now image keeps the session pending");
            assertTrue(evidence.hasSession(sid), "no premature cleanup");
            assertEquals(1, evidence.pendingShots(sid).size(), "still retryable");
            assertEquals(1, outbox.pendingCount());

            Files.setPosixFilePermissions(img, java.util.Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
            List<Uploader.Result> ok = up.upload(null);
            assertTrue(ok.get(0).uploaded(), ok.get(0).message());
            assertEquals(1, fake.shotMeta.size());
        }
    }

    @Test
    void aMinuteBatchNeverClaimsAnUnrecoverableScreenshot() throws Exception {
        Path home = dir;
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(home);
            AuthStore auth = login(store, fake);
            Outbox outbox = new Outbox(store);
            EvidenceStore evidence = new EvidenceStore(home);
            String sid = completeSession(store, outbox);
            addShot(evidence, sid, "shot-gone");
            evidence.markShot(sid, "shot-gone", EvidenceStore.UNRECOVERABLE, "local image missing");
            Uploader up = uploader(store, outbox, auth, fake);
            assertTrue(up.minuteCounts(sid, 0L, 60_000L).isEmpty(), "counts exclude it");
        }
    }
}
