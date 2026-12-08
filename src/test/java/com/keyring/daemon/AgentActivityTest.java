package com.keyring.daemon;

import com.keyring.agent.SessionStore;
import com.keyring.activity.ActivityWindow;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.sync.AppContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The real agent daemon with a scripted idle-time command (synthetic values, no real input device).
 * Proves the wiring: consent for the exact disclosure, RUNNING-only measuring, unknown versus idle,
 * break handling, finalization at clock-out, and that nothing needs the network.
 */
// Linux behaviour tests (POSIX permissions, sh scripts, Linux consent texts). Windows has its own consent versions and refuses live evidence; see WindowsPortTest.
@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
class AgentActivityTest {
    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 25_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for " + what);
            Thread.sleep(100);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> activity(AgentClient c) throws Exception {
        return (Map<String, Object>) c.call("status").data().get("activity");
    }

    private static Object field(AgentClient c, String k) {
        try {
            return activity(c).get(k);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void consentRunningOnlyUnknownVersusIdleAndFinalizationThroughTheRealAgent(@TempDir Path home) throws Exception {
        Path bin = Files.createDirectories(home.resolve("fake"));
        Path value = bin.resolve("idle.ms");
        Files.writeString(value, "100");
        Path script = bin.resolve("idlecmd");
        Files.writeString(script, "#!/bin/sh\nv=$(cat \"$(dirname \"$0\")/idle.ms\")\n"
                + "[ \"$v\" = FAIL ] && exit 1\nprintf '%s\\n' \"$v\"\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path props = home.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=http://127.0.0.1:1\nsupabase.anon.key=k\n"
                + "activity.idle-command=" + script + "\nactivity.sample-sec=1\nactivity.idle-threshold-sec=30\n");
        String savedConfig = System.getProperty("keyring.config");
        System.setProperty("keyring.config", props.toString());
        SupabaseConfig config;
        try {
            config = SupabaseConfig.load();
        } finally {
            if (savedConfig == null) {
                System.clearProperty("keyring.config");
            } else {
                System.setProperty("keyring.config", savedConfig);
            }
        }
        Path profile = Files.createDirectories(home.resolve("p"));
        AppContext ctx = AppContext.open(new SessionStore(profile), config);
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        ctx.memberships().save("user-1", List.of(new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
        try (AgentDaemon d = AgentDaemon.start(ctx, AgentDaemonTest.engines())) {
            AgentClient c = new AgentClient(profile);

            assertEquals(false, activity(c).get("enabled"));
            assertEquals(2, c.call("activity-set", Map.of("enabled", true)).code(), "needs the disclosure version");
            assertEquals(2, c.call("activity-set", Map.of("enabled", true, "disclosure", "something else")).code());
            AgentClient.Reply disc = c.call("activity-disclosure");
            String text = (String) disc.data().get("text");
            assertTrue(text.contains("ONLY while a work session is RUNNING"));
            assertTrue(text.contains("NOT collected") && text.contains("which keys"));
            assertTrue(text.contains("30 seconds"), "the configured threshold is disclosed");
            // Application usage has its own disclosure and its own consent; activity consent does not cover it.
            assertEquals(2, c.call("apps-set", Map.of("enabled", true)).code());
            assertEquals(2, c.call("apps-set", Map.of("enabled", true, "disclosure", disc.data().get("version"))).code(),
                    "the activity disclosure is not consent to application monitoring");
            String appsText = (String) c.call("apps-disclosure").data().get("text");
            assertTrue(appsText.contains("NOT collected: window titles"));
            assertEquals(false, activity(c).get("appsEnabled"));
            assertTrue(c.call("activity-set", Map.of("enabled", true, "disclosure", disc.data().get("version"))).ok());
            assertEquals("WAITING", field(c, "state"), "enabled, but no session is running");
            assertNull(field(c, "current"));

            assertTrue(c.call("clock-in", Map.of("workspace", "TEST-WS")).ok());
            String sid = (String) c.call("status").data().get("sessionId");
            await("below threshold", () -> "below-threshold".equals(field(c, "current")));
            Files.writeString(value, "45000"); // no input for 45 s, threshold 30 s
            await("idle", () -> "idle".equals(field(c, "current")));
            Files.writeString(value, "FAIL");  // the source stops working: unknown, never idle
            await("unknown", () -> "unknown".equals(field(c, "current")));
            assertEquals("failed", field(c, "sourceState"));

            assertTrue(c.call("break", Map.of("reason", "tea")).ok());
            await("paused for the break", () -> "WAITING".equals(field(c, "state")));
            assertNull(field(c, "current"));
            assertTrue(String.valueOf(field(c, "reason")).contains("break"));
            assertTrue(c.call("resume").ok());
            Files.writeString(value, "100");
            await("below threshold again", () -> "below-threshold".equals(field(c, "current")));

            assertTrue(c.call("clock-out").ok());
            EvidenceStore store = new EvidenceStore(profile);
            List<ActivityWindow> windows = new java.util.ArrayList<>();
            for (String j : store.activityWindows(sid)) {
                windows.add(ActivityWindow.fromJson(j));
            }
            assertFalse(windows.isEmpty(), "the last windows exist before clock-out returns");
            assertTrue(windows.stream().anyMatch(w -> w.belowThresholdMs() > 0));
            assertTrue(windows.stream().anyMatch(w -> w.idleMs() > 0), "the 45 s reading counted as idle");
            assertTrue(windows.stream().anyMatch(w -> w.unknownMs() > 0), "the failing source is unknown");
            assertTrue(windows.stream().allMatch(w -> w.belowThresholdMs() + w.idleMs() + w.unknownMs() <= w.lengthMs() + 1500));
            assertTrue(windows.stream().anyMatch(w -> "break".equals(w.endReason()) || (w.endReason() != null
                    && w.endReason().contains("break"))), "the break closed a partial window");
            await("measuring to stop", () -> "WAITING".equals(field(c, "state")));
            int before = store.activityWindows(sid).size();
            Files.writeString(value, "5");
            Thread.sleep(2_500);
            assertEquals(before, store.activityWindows(sid).size(), "nothing after clock-out is measured");
            assertTrue(Files.isDirectory(profile.resolve("telemetry").resolve(sid)),
                    "no server reachable: results stay pending locally");

            assertTrue(c.call("activity-set", Map.of("enabled", false)).ok());
            assertEquals("DISABLED", field(c, "state"));
        }
    }
}
