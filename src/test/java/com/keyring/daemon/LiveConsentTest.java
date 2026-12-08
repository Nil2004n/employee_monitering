package com.keyring.daemon;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseConfig;
import com.keyring.sync.AppContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Live updates are a separate, explicit opt-in through the real agent: off by default, accepted only for the exact disclosure, independent of every other consent. */
// Linux behaviour tests (POSIX permissions, sh scripts, Linux consent texts). Windows has its own consent versions and refuses live evidence; see WindowsPortTest.
@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
class LiveConsentTest {
    @Test
    void theDisclosureSaysWhatIsSentWhatIsNotAndWho() {
        String t = ActivitySettings.liveDisclosure();
        assertTrue(t.contains("START, BREAK, RESUME and FINISH"));
        assertTrue(t.contains("free-text reason of a break is NOT sent live"));
        assertTrue(t.contains("NOT sent live: screenshots, application or website usage, idle time, log findings"));
        assertTrue(t.contains("the Owner and any Admin of the") && t.contains("IF they have monitoring access"));
        assertTrue(t.contains("nobody else"));
        assertTrue(t.contains("NEXT clock-in"));
        assertTrue(t.contains("no newer\nupdate does not mean your session stopped"), "silence is not a stop");
        assertTrue(t.contains("does not delete what was already sent"));
        assertEquals("live-events/1", ActivitySettings.LIVE_VERSION);
    }

    @Test
    void offByDefaultIndependentOfOtherConsentsAndAcceptedOnlyForTheExactVersion(@TempDir Path home) throws Exception {
        Path props = home.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=http://127.0.0.1:1\nsupabase.anon.key=k\n");
        String saved = System.getProperty("keyring.config");
        System.setProperty("keyring.config", props.toString());
        SupabaseConfig config;
        try {
            config = SupabaseConfig.load();
        } finally {
            if (saved == null) {
                System.clearProperty("keyring.config");
            } else {
                System.setProperty("keyring.config", saved);
            }
        }
        Path profile = Files.createDirectories(home.resolve("p"));
        // every OTHER collector is on; live updates must still be off
        ActivitySettings.idle(profile).enable(1);
        ActivitySettings.apps(profile, "allowlist", Set.of()).enable(2);
        ActivitySettings.screenshots(profile, 300, 0).enable(3);
        byte[] screenshotsBefore = Files.readAllBytes(profile.resolve("screenshots.json"));
        byte[] activityBefore = Files.readAllBytes(profile.resolve("activity.json"));
        AppContext ctx = AppContext.open(new SessionStore(profile), config);
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        ctx.memberships().save("user-1", List.of(new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
        try (AgentDaemon d = AgentDaemon.start(ctx, AgentDaemonTest.engines())) {
            AgentClient c = new AgentClient(profile);
            @SuppressWarnings("unchecked") Map<String, Object> act = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(false, act.get("liveEnabled"), "off by default, whatever else is on");
            assertEquals(true, act.get("enabled"));
            assertFalse(Files.exists(profile.resolve("live.json")));
            String version = String.valueOf(c.call("live-disclosure").data().get("version"));
            assertEquals("live-events/1", version);
            assertEquals(2, c.call("live-set", Map.of("enabled", true)).code(), "needs the disclosure");
            assertEquals(2, c.call("live-set", Map.of("enabled", true, "disclosure", "screenshots/4:interval=300:blur=0:display=chosen")).code(), "another feature's acknowledgment does not count");
            assertEquals(2, c.call("live-set", Map.of("enabled", true, "disclosure", "live-events/0")).code());
            assertFalse(Files.exists(profile.resolve("live.json")), "refused requests change nothing");
            assertTrue(c.call("live-set", Map.of("enabled", true, "disclosure", version)).ok());
            @SuppressWarnings("unchecked") Map<String, Object> on = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(true, on.get("liveEnabled"));
            @SuppressWarnings("unchecked") Map<String, Object> liveStatus = (Map<String, Object>) c.call("status").data().get("live");
            assertNotNull(liveStatus, "the status shows the live sender's state");
            assertArrayEquals(screenshotsBefore, Files.readAllBytes(profile.resolve("screenshots.json")), "enabling live touches no other consent file");
            assertArrayEquals(activityBefore, Files.readAllBytes(profile.resolve("activity.json")));
            assertTrue(c.call("live-set", Map.of("enabled", false)).ok());
            assertEquals(false, ((Map<?, ?>) c.call("status").data().get("activity")).get("liveEnabled"));
            assertArrayEquals(screenshotsBefore, Files.readAllBytes(profile.resolve("screenshots.json")));
        }
    }

    @Test
    void liveEvidenceAndLiveScreenshotsAreSeparateVersionedConsentsThatLiveUpdatesDoNotImply(@TempDir Path home) throws Exception {
        Path props = home.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=http://127.0.0.1:1\nsupabase.anon.key=k\n");
        String saved = System.getProperty("keyring.config");
        System.setProperty("keyring.config", props.toString());
        SupabaseConfig config;
        try {
            config = SupabaseConfig.load();
        } finally {
            if (saved == null) {
                System.clearProperty("keyring.config");
            } else {
                System.setProperty("keyring.config", saved);
            }
        }
        Path profile = Files.createDirectories(home.resolve("p"));
        ActivitySettings.live(profile).enable(1);                       // lifecycle-only live updates are ON
        ActivitySettings.screenshots(profile, 300, 0).enable(2);        // and so are screenshots after clock-out
        AppContext ctx = AppContext.open(new SessionStore(profile), config);
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        ctx.memberships().save("user-1", List.of(new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
        try (AgentDaemon d = AgentDaemon.start(ctx, AgentDaemonTest.engines())) {
            AgentClient c = new AgentClient(profile);
            @SuppressWarnings("unchecked") Map<String, Object> act = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(true, act.get("liveEnabled"));
            assertEquals(false, act.get("liveEvidenceEnabled"), "lifecycle-only live consent does not carry over to evidence");
            assertEquals(false, act.get("liveScreenshotsEnabled"), "nor does an after-clock-out screenshot opt-in carry over to in-session screenshots");
            String ev = String.valueOf(c.call("live-evidence-disclosure").data().get("version"));
            String sh = String.valueOf(c.call("live-screenshots-disclosure").data().get("version"));
            assertEquals("live-evidence/1", ev);
            assertEquals("live-screenshots/1", sh);
            assertEquals(2, c.call("live-evidence-set", Map.of("enabled", true)).code());
            assertEquals(2, c.call("live-evidence-set", Map.of("enabled", true, "disclosure", "live-events/1")).code(), "the lifecycle acknowledgment does not count");
            assertEquals(2, c.call("live-screenshots-set", Map.of("enabled", true, "disclosure", ev)).code(), "evidence acknowledgment is not screenshot acknowledgment");
            assertFalse(Files.exists(profile.resolve("live-evidence.json")) || Files.exists(profile.resolve("live-screenshots.json")), "refused requests change nothing");
            assertTrue(c.call("live-evidence-set", Map.of("enabled", true, "disclosure", ev)).ok());
            @SuppressWarnings("unchecked") Map<String, Object> mid = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(true, mid.get("liveEvidenceEnabled"));
            assertEquals(false, mid.get("liveScreenshotsEnabled"), "evidence on does not turn screenshots on");
            assertNotNull(c.call("status").data().get("liveEvidence"));
            assertTrue(c.call("live-screenshots-set", Map.of("enabled", true, "disclosure", sh)).ok());
            assertTrue(c.call("live-evidence-set", Map.of("enabled", false)).ok());
            @SuppressWarnings("unchecked") Map<String, Object> end = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(false, end.get("liveEvidenceEnabled"));
            assertEquals(true, end.get("liveEnabled"), "turning evidence off leaves lifecycle updates alone");
        }
        String t = ActivitySettings.liveEvidenceDisclosure();
        assertTrue(t.contains("one-minute batches") && t.contains("WHO CAN SEE IT") && t.contains("NOT sent live") && t.contains("free-text reason of a break")
                && t.contains("does not capture more often") && t.contains("NEXT clock-in") && t.contains("turn this off at any time") && t.contains("does not\nmean your session stopped"));
        assertTrue(ActivitySettings.liveScreenshotsDisclosure().contains("does not capture more often"));
    }
}
