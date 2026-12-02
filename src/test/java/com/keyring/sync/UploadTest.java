package com.keyring.sync;

import com.keyring.agent.AgentException;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Json;
import com.keyring.auth.Membership;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED: proves client upload behavior against a fake server, not live Supabase. */
class UploadTest {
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

    private AuthState login(SessionStore store, AuthStore auth) throws Exception {
        AuthState state = new AuthState("user-1", "tester@example.com", "tok", "ref",
                System.currentTimeMillis() + 3_600_000L);
        auth.save(state);
        return state;
    }

    private List<Membership> cacheMemberships(SessionStore store, FakeSupabase fake) throws Exception {
        List<Membership> ms = clientFor(fake).listMemberships("tok", "user-1");
        new MembershipCache(store).save("user-1", ms);
        return ms;
    }

    private Outbox.Binding bound() {
        return new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null);
    }

    @Test
    void uploadCompletedSessionWithBoundaries() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = new AuthStore(store, false);
            login(store, auth);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            AgentService agent = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, bound()));

            Session s = agent.clockIn("TEST-WS", "emp-1");
            agent.startBreak("Lunch");
            agent.resume();
            agent.clockOut();
            assertEquals(1, outbox.pendingCount());

            Uploader uploader = new Uploader(store, outbox, auth,
                    cfg -> clientFor(fake));
            List<Uploader.Result> results = uploader.upload(null);
            assertEquals(1, results.size());
            assertTrue(results.get(0).uploaded(), results.get(0).message());
            assertEquals(0, outbox.pendingCount());
            assertTrue(outbox.isUploaded(s.sessionId()));
            assertNotNull(outbox.lastUpload());

            // Payload correctness: stable IDs, real boundaries, break events.
            assertEquals(1, fake.sessions.size());
            Map<String, Object> row = Json.obj(
                    Json.parse(fake.sessions.get(s.sessionId())), "session");
            assertEquals("t-1", Json.str(row, "tenant_id"));
            assertEquals("ws-1", Json.str(row, "workspace_id"));
            assertEquals("emp-1", Json.str(row, "employee_id"));
            assertNotNull(Json.str(row, "device_id"));
            assertNotNull(Json.str(row, "clock_in_at"));
            assertNotNull(Json.str(row, "clock_out_at"));
            assertEquals(1, fake.devices.size());
            assertEquals(4, fake.events.size()); // CLOCK_IN, BREAK_START, RESUME, CLOCK_OUT
            long breaks = fake.events.values().stream()
                    .filter(b -> b.contains("BREAK_START") && b.contains("Lunch")).count();
            assertEquals(1, breaks, "break reason must travel with the event");

            // Retry: nothing pending, no duplicate rows or writes.
            int writes = fake.sessionWrites;
            List<Uploader.Result> again = uploader.upload(null);
            assertTrue(again.isEmpty());
            assertEquals(writes, fake.sessionWrites);
            assertEquals(1, fake.sessions.size());
            assertEquals(4, fake.events.size());
        }
    }

    @Test
    void failureKeepsPendingThenRetrySucceeds() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = new AuthStore(store, false);
            login(store, auth);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            // Clock-out while the server is down: local closure must succeed.
            fake.failWrites = true;
            AgentService agent = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, bound()));
            agent.clockIn("TEST-WS", "emp-1");
            Session s = agent.clockOut();
            assertEquals(1, outbox.pendingCount());

            Uploader uploader = new Uploader(store, outbox, auth,
                    cfg -> clientFor(fake));
            List<Uploader.Result> failed = uploader.upload(null);
            assertFalse(failed.get(0).uploaded());
            assertFalse(failed.get(0).skipped());
            assertEquals(1, outbox.pendingCount(), "pending retained for retry");

            fake.failWrites = false;
            List<Uploader.Result> retried = uploader.upload(null);
            assertTrue(retried.get(0).uploaded());
            assertEquals(0, outbox.pendingCount());
        }
    }

    @Test
    void multipleSessionsRetainedUntilUploaded() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = new AuthStore(store, false);
            login(store, auth);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            AgentService agent = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, bound()));
            agent.clockIn("TEST-WS", "emp-1");
            Session first = agent.clockOut();
            agent.clockIn("TEST-WS", "emp-1");
            Session second = agent.clockOut();
            assertEquals(2, outbox.pendingCount(),
                    "new clock-in must not clobber earlier pending sessions");
            Uploader uploader = new Uploader(store, outbox, auth,
                    cfg -> clientFor(fake));
            assertEquals(2, uploader.upload(null).stream().filter(Uploader.Result::uploaded).count());
            assertEquals(2, fake.sessions.size());
            assertTrue(outbox.isUploaded(first.sessionId()));
            assertTrue(outbox.isUploaded(second.sessionId()));
        }
    }

    @Test
    void preLoginSessionsAreNeverUploaded() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AuthStore auth = new AuthStore(store, false);
            login(store, auth);
            cacheMemberships(store, fake);
            Outbox outbox = new Outbox(store);
            // Logged-out clock-in: local-only, employee null.
            AgentService anon = new AgentService(store, ws -> {},
                    done -> outbox.snapshot(done, Outbox.Binding.unbound()));
            anon.clockIn("TEST-WS", null);
            Session s = anon.clockOut();
            assertNull(s.employeeId());

            Uploader uploader = new Uploader(store, outbox,
                    auth, cfg -> clientFor(fake));
            List<Uploader.Result> results = uploader.upload(null);
            assertEquals(1, results.size());
            assertTrue(results.get(0).skipped());
            assertEquals(1, outbox.pendingCount(), "unbound snapshot kept locally");
            assertTrue(fake.sessions.isEmpty(), "no silent attribution to the new login");
        }
    }

    @Test
    void unauthorizedWorkspaceRejectedAtClockIn() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            SupabaseConfig config = writeConfig(fake.baseUrl());
            seedMembership(fake);
            SessionStore store = new SessionStore(dir);
            AppContext ctx = AppContext.openForTest(store, config);
            login(store, ctx.auth());
            ctx.memberships().save("user-1", cacheMemberships(store, fake));
            AgentException e = assertThrows(AgentException.class,
                    () -> ctx.agent().clockIn("OTHER-WS", null));
            assertTrue(e.getMessage().contains("not in your"));
            Session ok = ctx.agent().clockIn("TEST-WS", ctx.employeeFor("TEST-WS"));
            assertEquals("emp-1", ok.employeeId());
            ctx.agent().clockOut();
        }
    }

    @Test
    void unknownUserHasNoMembershipAndForeignWritesDenied() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            writeConfig(fake.baseUrl());
            seedMembership(fake); // only user-1 exists
            SessionStore store = new SessionStore(dir);
            AuthStore auth = new AuthStore(store, false);
            auth.save(new AuthState("user-2", "other@example.com", "tok", "ref",
                    System.currentTimeMillis() + 3_600_000L));
            Uploader uploader = new Uploader(store, new Outbox(store), auth,
                    cfg -> clientFor(fake));
            ConfigException e = assertThrows(ConfigException.class,
                    () -> uploader.upload(null));
            assertTrue(e.getMessage().contains("no workspace membership"));

            // A forged token cannot write either: server denies, pending kept.
            SupabaseClient forged = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            fake.denyWrites = true;
            AuthException denied = assertThrows(AuthException.class, () -> forged.upsertSession(
                    "tok", "sid", "t-1", "ws-1", "emp-1", "dev-1",
                    "2026-01-01T00:00:00Z", null));
            assertTrue(denied.getMessage().contains("403"));
        }
    }

}
