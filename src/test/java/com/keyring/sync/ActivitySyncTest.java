package com.keyring.sync;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.analysis.AnalysisEngine;
import com.keyring.analysis.AnalysisOptions;
import com.keyring.analysis.LogEvent;
import com.keyring.analysis.SourceHealth;
import com.keyring.analysis.WindowRecord;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.Json;
import com.keyring.auth.MembershipCache;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.secure.DataProtector;
import com.keyring.testkit.FakeSupabase;
import com.keyring.testkit.FakeVault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED server: proves how activity windows are stored, retried and attributed, not server policies. */
class ActivitySyncTest {
    @TempDir
    Path dir;

    private static final long T0 = 1_796_000_020_000L;
    private String savedConfigProp;
    private FakeSupabase fake;
    private SessionStore store;
    private Outbox outbox;
    private AuthStore auth;
    private EvidenceStore evidence;
    private final FakeVault vault = new FakeVault();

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
        evidence = new EvidenceStore(dir, new DataProtector(vault, dir));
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
        Uploader u = new Uploader(store, outbox, auth,
                cfg -> new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient()));
        return u;
    }

    private Uploader uploaderSharing() throws Exception {
        Uploader u = uploader();
        var m = Uploader.class.getDeclaredMethod("useEvidence", EvidenceStore.class);
        m.setAccessible(true);
        m.invoke(u, evidence);
        return u;
    }

    private String closedSession() throws Exception {
        AgentService agent = new AgentService(store, ws -> { },
                done -> outbox.snapshot(done, new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null)));
        String sid = agent.clockIn("TEST-WS", "emp-1").sessionId();
        agent.clockOut();
        return sid;
    }

    private static final long M = 60_000;

    private List<com.keyring.activity.ActivityWindow> windows(String sid) {
        long start = T0 / M * M;
        com.keyring.activity.ActivityEngine e = new com.keyring.activity.ActivityEngine(sid, start, M, 300_000, 2_000, "xprintidle", "xprop", true, true);
        List<com.keyring.activity.ActivityWindow> out = new java.util.ArrayList<>();
        for (long t = start + 2_000; t <= start + 3 * M; t += 2_000) {
            e.sample(t, t, com.keyring.activity.IdleSource.Reading.ok(500), com.keyring.activity.AppSource.Reading.ok("firefox"));
            out.addAll(e.finalizeEnded(t));
        }
        return out;
    }

    private int store(String sid) throws Exception {
        List<com.keyring.activity.ActivityWindow> ws = windows(sid);
        for (com.keyring.activity.ActivityWindow w : ws) {
            evidence.appendActivityWindow(sid, w.toJson());
        }
        return ws.size();
    }

    @Test
    void activityUploadsBoundToTheSessionAndLocalDataIsDeletedOnlyAfterConfirmation() throws Exception {
        String sid = closedSession();
        int n = store(sid);
        List<Uploader.Result> r = uploaderSharing().upload(null);
        assertTrue(r.get(0).uploaded(), r.get(0).message());
        assertTrue(r.get(0).message().contains("activity windows"));
        assertEquals(n, fake.activityWindows.size());
        for (String row : fake.activityWindows.values()) {
            Map<String, Object> o = Json.obj(Json.parse(row), "row");
            assertEquals(sid, o.get("session_id"));
            assertEquals("t-1", o.get("tenant_id"));
            assertEquals("ws-1", o.get("workspace_id"));
            assertEquals("emp-1", o.get("employee_id"));
            assertNotNull(o.get("device_id"));
            assertEquals("activity/3", o.get("activity_version"));
            assertTrue(o.get("app_ms").toString().contains("firefox"));
        }
        assertFalse(evidence.hasSession(sid));
    }

    @Test
    void theUploadedFieldsAreExactlyTheDocumentedOnesAndHoldNoContent() throws Exception {
        String sid = closedSession();
        store(sid);
        uploaderSharing().upload(null);
        Map<String, Object> w = Json.obj(Json.parse(fake.activityWindows.values().iterator().next()), "row");
        assertEquals(Set.of("id", "session_id", "tenant_id", "workspace_id", "employee_id", "device_id",
                "window_start", "window_end", "partial", "end_reason", "idle_enabled", "apps_enabled", "below_threshold_ms",
                "idle_ms", "unknown_ms", "unobserved_ms", "app_unknown_ms", "fully_observed_ms", "app_ms", "source",
                "source_state", "app_source", "app_source_state", "idle_threshold_ms", "sample_ms",
                "activity_version", "updated_at", "domains_enabled", "browser_domain_unavailable_ms", "domain_ms", "browser_apps"), w.keySet());
        String all = String.join("\n", fake.activityWindows.values());
        for (String canary : new String[] {"hunter2", "alice", "token=", "/home/", "https://", "password", "kali-laptop"}) {
            assertFalse(all.contains(canary), canary);
        }
    }

    @Test
    void pendingActivityIsEncryptedAtRest() throws Exception {
        String sid = closedSession();
        store(sid);
        String raw = new String(Files.readAllBytes(dir.resolve("telemetry").resolve(sid).resolve("activity.jsonl")),
                StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("belowThresholdMs") || raw.contains("firefox") || raw.contains("{"), "sealed, not plain JSON");
        assertEquals(windows(sid).size(), evidence.activityWindows(sid).size(), "and it reads back");
    }

    @Test
    void aFailedUploadKeepsEverythingAndTheRetryAndReplayDoNotDuplicate() throws Exception {
        String sid = closedSession();
        int n = store(sid);
        fake.failPaths.add("/rest/v1/activity_windows");
        assertFalse(uploaderSharing().upload(null).get(0).uploaded());
        assertTrue(evidence.hasSession(sid));
        assertEquals(n, evidence.activityWindows(sid).size());
        fake.failPaths.clear();
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertEquals(n, fake.activityWindows.size());
        // Replay: the same windows (same stable ids) become pending again and are uploaded again.
        for (com.keyring.activity.ActivityWindow w : windows(sid)) {
            evidence.appendActivityWindow(sid, w.toJson());
        }
        Files.deleteIfExists(dir.resolve("outbox/uploaded/" + sid + ".json"));
        outbox.snapshot(new AgentService(store).status(), new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null));
        uploaderSharing().upload(null);
        assertEquals(n, fake.activityWindows.size(), "replay overwrites by id; nothing is double-counted");
    }

    @Test
    void aSessionWithoutActivityMonitoringSendsNoActivityRequests() throws Exception {
        String sid = closedSession();
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertTrue(fake.activityWindows.isEmpty());
        assertFalse(evidence.hasSession(sid));
    }

    @Test
    void theRatingUploadsWithItsInputsAndVersionsAndNoPolicyContent() throws Exception {
        String sid = closedSession();
        store(sid);
        long start = 1_796_000_040_000L;
        var rating = com.keyring.activity.RatingEngine.compute(sid, windows(sid), 3 * 60_000L,
                com.keyring.activity.RatingPolicy.parse("{\"policyVersion\":\"synthetic-1\",\"source\":\"synthetic-local\","
                        + "\"defaults\":{\"apps\":{\"firefox\":\"productive\"}}}"), "employee", start);
        evidence.writeRating(sid, rating.toJson());
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertEquals(1, fake.activityRatings.size());
        Map<String, Object> o = Json.obj(Json.parse(fake.activityRatings.values().iterator().next()), "row");
        assertEquals(Set.of("id", "session_id", "tenant_id", "workspace_id", "employee_id", "device_id", "label",
                "formula_version", "policy_version", "policy_source", "role", "status", "rating", "reason", "productive_ms",
                "neutral_ms", "unproductive_ms", "uncategorized_ms", "idle_ms", "uncovered_ms", "eligible_running_ms",
                "observed_ms", "observation_coverage", "policy_coverage", "min_observation_coverage",
                "min_policy_coverage", "computed_at", "updated_at"), o.keySet());
        assertEquals("activity-based rating", o.get("label"));
        assertEquals("activity-rating/1", o.get("formula_version"));
        assertEquals("synthetic-1", o.get("policy_version"));
        assertEquals("emp-1", o.get("employee_id"));
        assertFalse(fake.activityRatings.values().toString().contains("firefox"), "the policy and app names are not uploaded");
        assertFalse(evidence.hasSession(sid));
    }

    @Test
    void aSessionWithoutARatingSendsNoRatingRequest() throws Exception {
        String sid = closedSession();
        store(sid);
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertTrue(fake.activityRatings.isEmpty());
    }
}
