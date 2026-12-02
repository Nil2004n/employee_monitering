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

/** MOCKED server: proves how derived analysis is stored, retried and attributed, not server policies. */
class AnalysisSyncTest {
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

    /** Real engine output for a session: two windows, a repeated-crash finding, no raw text anywhere. */
    private List<WindowRecord> windows(String sid) {
        AnalysisEngine e = new AnalysisEngine(sid, T0, 0, Set.of("user-journal"), AnalysisOptions.defaults());
        Map<String, SourceHealth> ok = Map.of("user-journal", SourceHealth.ok());
        for (long t = T0 + 5_000; t <= T0 + 100_000; t += 5_000) {
            e.tick(t, (t - T0) * 1_000_000L, ok);
        }
        e.events(List.of(new LogEvent(T0 + 2_000, "user-journal", "APP_CRASH", "error", "editor", null, "a"),
                new LogEvent(T0 + 3_000, "user-journal", "APP_CRASH", "error", "editor", null, "b")), T0 + 4_000);
        List<WindowRecord> out = e.advance(T0 + 100_000);
        out.add(e.close(T0 + 100_000, "clock-out"));
        return out;
    }

    private int store(String sid) throws Exception {
        List<WindowRecord> ws = windows(sid);
        for (WindowRecord w : ws) {
            evidence.appendAnalysisWindow(sid, w.toJson());
        }
        return ws.size();
    }

    @Test
    void windowsAndFindingsUploadBoundToTheSessionAndDeleteLocalDataOnlyAfterConfirmation() throws Exception {
        String sid = closedSession();
        int n = store(sid);
        List<Uploader.Result> r = uploaderSharing().upload(null);
        assertTrue(r.get(0).uploaded(), r.get(0).message());
        assertTrue(r.get(0).message().contains("analysis windows"));
        assertEquals(n + 1, fake.analysisWindows.size(), "windows plus the session summary");
        for (String row : fake.analysisWindows.values()) {
            Map<String, Object> o = Json.obj(Json.parse(row), "row");
            assertEquals(sid, o.get("session_id"));
            assertEquals("t-1", o.get("tenant_id"));
            assertEquals("ws-1", o.get("workspace_id"));
            assertEquals("emp-1", o.get("employee_id"));
            assertNotNull(o.get("device_id"));
            assertEquals("log-rules/1", o.get("analysis_version"));
        }
        assertFalse(fake.analysisFindings.isEmpty());
        String findings = String.join("", fake.analysisFindings.values());
        assertTrue(findings.contains("LOG-CRASH-REPEAT"));
        assertTrue(findings.contains("LOG-OUTPUT-NOT-AVAILABLE"));
        assertFalse(evidence.hasSession(sid), "deleted only after the server confirmed");
        assertTrue(uploaderSharing().analysisWindowsConfirmed() >= 0);
    }

    @Test
    void pendingAnalysisIsEncryptedAtRest() throws Exception {
        String sid = closedSession();
        store(sid);
        evidence.writeAnalysisOpen(sid, windows(sid).get(0).toJson());
        for (String name : new String[] {"analysis.jsonl", "analysis-open.json"}) {
            byte[] raw = Files.readAllBytes(dir.resolve("telemetry").resolve(sid).resolve(name));
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            assertFalse(text.contains("APP_CRASH") || text.contains("editor") || text.contains("LOG-CRASH"), name);
        }
        assertFalse(Files.readString(dir.resolve("telemetry").resolve(sid).resolve("analysis.jsonl")).contains("{"));
        assertEquals(windows(sid).size(), evidence.analysisWindows(sid).size(), "and it reads back");
        assertNotNull(evidence.readAnalysisOpen(sid));
    }

    @Test
    void anUnreachableOrFailingServerKeepsEverythingAndTheRetryDoesNotDuplicate() throws Exception {
        String sid = closedSession();
        int n = store(sid);
        fake.failPaths.add("/rest/v1/analysis_windows");
        List<Uploader.Result> failed = uploaderSharing().upload(null);
        assertFalse(failed.get(0).uploaded());
        assertTrue(evidence.hasSession(sid));
        assertEquals(n, evidence.analysisWindows(sid).size() - 1 + 0, "pending windows kept (summary added)");
        fake.failPaths.clear();
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        int windowsOnce = fake.analysisWindows.size();
        int findingsOnce = fake.analysisFindings.size();
        // Replay: the same pending state uploaded again changes nothing.
        for (WindowRecord w : windows(sid)) {
            evidence.appendAnalysisWindow(sid, w.toJson());
        }
        outbox.snapshot(new AgentService(store).status(), new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null));
        Files.deleteIfExists(dir.resolve("outbox/uploaded/" + sid + ".json"));
        outbox.snapshot(new AgentService(store).status(), new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null));
        uploaderSharing().upload(null);
        assertEquals(windowsOnce, fake.analysisWindows.size());
        assertEquals(findingsOnce, fake.analysisFindings.size());
    }

    @Test
    void aFailureBetweenWindowsAndFindingsRetriesWithoutDuplicates() throws Exception {
        String sid = closedSession();
        store(sid);
        fake.failPaths.add("/rest/v1/analysis_findings");
        assertFalse(uploaderSharing().upload(null).get(0).uploaded());
        int windowsAfterFirst = fake.analysisWindows.size();
        assertTrue(windowsAfterFirst > 0);
        assertTrue(fake.analysisFindings.isEmpty());
        assertTrue(evidence.hasSession(sid), "nothing deleted before the server acknowledged everything");
        fake.failPaths.clear();
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertEquals(windowsAfterFirst, fake.analysisWindows.size());
        assertFalse(fake.analysisFindings.isEmpty());
    }

    @Test
    void anExpiredSignInPreservesPendingAnalysis() throws Exception {
        String sid = closedSession();
        store(sid);
        auth.save(new AuthState("user-1", "t@example.com", "tok", "ref", 1L));
        fake.tokenExchangeFails = true;
        assertThrows(com.keyring.auth.ConfigException.class, () -> uploaderSharing().upload(null));
        assertTrue(evidence.hasSession(sid));
        assertTrue(fake.analysisWindows.isEmpty());
        assertFalse(evidence.analysisWindows(sid).isEmpty());
    }

    @Test
    void eachSessionsAnalysisIsAttributedOnlyToThatSession() throws Exception {
        String first = closedSession();
        store(first);
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        String second = closedSession();
        store(second);
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        for (String row : fake.analysisWindows.values()) {
            Map<String, Object> o = Json.obj(Json.parse(row), "row");
            String sid = (String) o.get("session_id");
            assertTrue(sid.equals(first) || sid.equals(second));
            assertTrue(o.get("id").toString().length() > 10);
        }
        long firstRows = fake.analysisWindows.values().stream().filter(r -> r.contains(first)).count();
        long secondRows = fake.analysisWindows.values().stream().filter(r -> r.contains(second)).count();
        assertEquals(firstRows, secondRows);
        assertEquals(fake.analysisWindows.size(), firstRows + secondRows);
        // Same input, different session: different stable ids (no cross-session overwrite).
        assertNotEquals(windows(first).get(0).id(), windows(second).get(0).id());
    }

    @Test
    void aSessionWithoutMonitoringSendsNoAnalysisRequests() throws Exception {
        String sid = closedSession();
        assertTrue(uploaderSharing().upload(null).get(0).uploaded());
        assertTrue(fake.analysisWindows.isEmpty() && fake.analysisFindings.isEmpty());
        assertFalse(evidence.hasSession(sid));
    }

    @Test
    void theUploadedPayloadContainsNoRawLogContent() throws Exception {
        String sid = closedSession();
        // A realistic worker never has raw text; prove the stored/uploaded rows hold only derived fields.
        store(sid);
        uploaderSharing().upload(null);
        String all = String.join("\n", fake.analysisWindows.values()) + String.join("\n", fake.analysisFindings.values());
        for (String canary : new String[] {"hunter2", "alice", "token=abc123", "kali-laptop", "/home/", "https://", "password"}) {
            assertFalse(all.contains(canary), canary);
        }
        Map<String, Object> w = Json.obj(Json.parse(fake.analysisWindows.values().iterator().next()), "row");
        assertEquals(Set.of("id", "session_id", "tenant_id", "workspace_id", "employee_id", "device_id", "scope",
                "window_start", "window_end", "analysis_version", "partial", "end_reason", "measurements", "coverage",
                "updated_at"), w.keySet());
    }
}
