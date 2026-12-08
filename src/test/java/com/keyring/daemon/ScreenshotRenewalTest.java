package com.keyring.daemon;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.SessionStore;
import com.keyring.analysis.MonitoringSettings;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseConfig;
import com.keyring.sync.AppContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The screenshot disclosure now states who can read the uploaded images. An opt-in recorded under the OLD wording (screenshots/2: "only you
 * can read") is NOT honoured and is NOT silently carried forward: capture stays off until the person acknowledges the current text. A stale or
 * declined acknowledgment changes nothing, in particular none of the other collectors' consent files. Synthetic data, no network.
 */
// Linux behaviour tests (POSIX permissions, sh scripts, Linux consent texts). Windows has its own consent versions and refuses live evidence; see WindowsPortTest.
@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
class ScreenshotRenewalTest {
    private static final String OLD_VERSION = "screenshots/2:interval=300:blur=0";
    private static final List<String> OTHERS = List.of("activity.json", "apps.json", "domains.json", "monitoring.json");

    private static String stored(boolean enabled, String disclosure, String feature) {
        return "{\"enabled\":" + enabled + ",\"enabledAt\":1700000000000,\"features\":[\"" + feature + "\"],\"disclosure\":\"" + disclosure + "\"}";
    }

    /** A profile as an older agent left it: every collector opted in, screenshots under the OLD wording. */
    private static Path oldProfile(Path home) throws Exception {
        Path p = Files.createDirectories(home.resolve("p"));
        Files.writeString(p.resolve("screenshots.json"), stored(true, OLD_VERSION, "screenshots"));
        Files.writeString(p.resolve("activity.json"), stored(true, ActivitySettings.DISCLOSURE_VERSION, "idle"));
        ActivitySettings.apps(p, "allowlist", Set.of()).enable(1700000000001L);
        ActivitySettings.domains(p, "allowlist", Set.of()).enable(1700000000002L);
        Files.writeString(p.resolve("monitoring.json"),
                "{\"enabled\":true,\"enabledAt\":1700000000003,\"sources\":[\"journal-user\"],\"disclosure\":\"" + MonitoringSettings.DISCLOSURE_VERSION + "\"}");
        return p;
    }

    private static Map<String, byte[]> snapshot(Path profile, List<String> names) throws Exception {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (String n : names) {
            m.put(n, Files.readAllBytes(profile.resolve(n)));
        }
        return m;
    }

    private static void assertUnchanged(Map<String, byte[]> before, Path profile, String why) throws Exception {
        for (Map.Entry<String, byte[]> e : before.entrySet()) {
            assertArrayEquals(e.getValue(), Files.readAllBytes(profile.resolve(e.getKey())), why + ": " + e.getKey() + " must be byte-identical");
        }
    }

    @Test
    void theDisclosureDescribesTheActualAccessRulesAndNoLongerSaysOnlyYou() {
        for (int blur : new int[] {0, 8}) {
            String t = ActivitySettings.screenshotsDisclosure(300, blur, "display 0");
            assertFalse(t.toLowerCase().contains("only you can read"), "the old claim must be gone");
            assertFalse(t.contains("same account"), "the old claim must be gone");
            assertTrue(t.contains("WHO CAN READ THE UPLOADED IMAGES"));
            assertTrue(t.contains("you, with your own account"));
            assertTrue(t.contains("the Owner and any Admin of the workspace you clock in to"), "Owners and Admins are named");
            assertTrue(t.contains("IF they have monitoring access"), "the condition is stated");
            assertTrue(t.contains("only while you are a member of that workspace"));
            assertTrue(t.contains("nobody else: not other members of the workspace, not other workspaces or organisations, not visitors"));
            assertTrue(t.contains("administrator access to the project's database or storage console"), "infrastructure access is not hidden");
            assertTrue(t.contains("storage policy, not by any web page"));
            assertTrue(t.contains("screenshot viewer is ON") && t.contains("The viewer adds no access beyond the policy above"),
                    "the viewer is described as on, and as adding no access of its own");
            assertTrue(t.contains("through the project's API"));
            assertTrue(t.contains("no server-side retention period is enforced"), "the retention limit stays");
            assertTrue(t.contains("does not delete images already uploaded"), "turning it off is described honestly");
        }
    }

    @Test
    void anOptInGivenForTheOldWordingIsNotHonouredAndIsNotCarriedForward(@TempDir Path home) throws Exception {
        Path p = oldProfile(home);
        Map<String, byte[]> before = snapshot(p, List.of("screenshots.json", "activity.json", "apps.json", "domains.json", "monitoring.json"));
        ActivitySettings shots = ActivitySettings.screenshots(p, 300, 0);
        assertTrue(shots.version().startsWith("screenshots/4:"), "the disclosure version moved on: " + shots.version());
        assertNotEquals(OLD_VERSION, shots.version());
        assertFalse(shots.allowed(), "the old opt-in must not allow capture");
        assertTrue(shots.renewalRequired(), "the person is told a renewed acknowledgment is needed");
        for (int i = 0; i < 3; i++) {   // asking again and again changes nothing
            assertFalse(shots.allowed());
            assertTrue(shots.renewalRequired());
        }
        assertUnchanged(before, p, "checking a stale opt-in");
        // the other collectors keep working under their own, unchanged consent
        assertTrue(ActivitySettings.idle(p).allowed());
        assertTrue(ActivitySettings.apps(p, "allowlist", Set.of()).allowed());
        assertTrue(ActivitySettings.domains(p, "allowlist", Set.of()).allowed());
        assertTrue(new MonitoringSettings(p).load().enabled());
        assertFalse(ActivitySettings.idle(p).renewalRequired());
        // a brand-new profile (no opt-in at all) is OFF but does not claim a renewal
        ActivitySettings fresh = ActivitySettings.screenshots(Files.createDirectories(home.resolve("fresh")), 300, 0);
        assertFalse(fresh.allowed());
        assertFalse(fresh.renewalRequired(), "never opted in: nothing to renew");
        // a changed interval or redaction still asks again, as before
        assertFalse(ActivitySettings.screenshots(p, 60, 0).allowed());
    }

    @Test
    void acknowledgingTheCurrentTextEnablesOnlyScreenshots(@TempDir Path home) throws Exception {
        Path p = oldProfile(home);
        Map<String, byte[]> others = snapshot(p, OTHERS);
        ActivitySettings shots = ActivitySettings.screenshots(p, 300, 0);
        shots.enable(1800000000000L);
        assertTrue(shots.allowed());
        assertFalse(shots.renewalRequired());
        assertTrue(Files.readString(p.resolve("screenshots.json")).contains(shots.version()), "the new acknowledgment records the new version");
        assertUnchanged(others, p, "acknowledging screenshots");
        shots.disable();
        assertFalse(shots.allowed());
        assertUnchanged(others, p, "turning screenshots off");
    }

    @Test
    void throughTheRealAgentAStaleOrMissingAcknowledgmentIsRefusedAndNothingElseChanges(@TempDir Path home) throws Exception {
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
        Path profile = oldProfile(home);
        Map<String, byte[]> others = snapshot(profile, OTHERS);
        byte[] oldShots = Files.readAllBytes(profile.resolve("screenshots.json"));
        AppContext ctx = AppContext.open(new SessionStore(profile), config);
        ctx.auth().save(new AuthState("user-1", "t@example.com", "tok", "ref", System.currentTimeMillis() + 3_600_000L));
        ctx.memberships().save("user-1", List.of(new Membership("emp-1", "t-1", "ws-1", "TEST-WS", "Test", "t@example.com")));
        try (AgentDaemon d = AgentDaemon.start(ctx, AgentDaemonTest.engines())) {
            AgentClient c = new AgentClient(profile);
            @SuppressWarnings("unchecked") Map<String, Object> act = (Map<String, Object>) c.call("status").data().get("activity");
            assertEquals(false, act.get("screenshotsEnabled"), "capture is off for the old opt-in");
            assertEquals(true, act.get("screenshotsRenewal"), "and the status says why");
            assertEquals(true, act.get("enabled"), "idle monitoring is untouched");
            assertEquals(true, act.get("appsEnabled"));
            assertEquals(true, act.get("domainsEnabled"));
            assertTrue(StatusReport.renderActivity(statusData(c)).contains("renewed acknowledgment required"), "the CLI text says why it is off");
            // the disclosure the agent shows is the new text, with the new version
            AgentClient.Reply disc = c.call("screenshots-disclosure");
            assertTrue(String.valueOf(disc.data().get("text")).contains("WHO CAN READ THE UPLOADED IMAGES"));
            String version = String.valueOf(disc.data().get("version"));
            assertTrue(version.startsWith("screenshots/4:"));
            // a request that does not carry the CURRENT version (no acknowledgment, or the old one) is refused and changes nothing
            assertEquals(2, c.call("screenshots-set", Map.of("enabled", true)).code(), "no acknowledgment");
            assertEquals(2, c.call("screenshots-set", Map.of("enabled", true, "disclosure", OLD_VERSION)).code(), "the old acknowledgment is not accepted");
            assertEquals(2, c.call("screenshots-set", Map.of("enabled", true, "disclosure", "something else")).code());
            assertArrayEquals(oldShots, Files.readAllBytes(profile.resolve("screenshots.json")), "the stored opt-in was not rewritten or removed");
            assertUnchanged(others, profile, "a refused acknowledgment");
            assertEquals(false, ((Map<?, ?>) c.call("status").data().get("activity")).get("screenshotsEnabled"));
            // the current acknowledgment enables screenshots and only screenshots
            assertTrue(c.call("screenshots-set", Map.of("enabled", true, "disclosure", version)).ok());
            Map<?, ?> after = (Map<?, ?>) c.call("status").data().get("activity");
            assertEquals(true, after.get("screenshotsEnabled"));
            assertEquals(false, after.get("screenshotsRenewal"));
            assertUnchanged(others, profile, "an accepted acknowledgment");
            assertTrue(c.call("screenshots-set", Map.of("enabled", false)).ok());
            assertEquals(false, ((Map<?, ?>) c.call("status").data().get("activity")).get("screenshotsEnabled"));
            assertUnchanged(others, profile, "turning screenshots off");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> statusData(AgentClient c) throws Exception {
        return (Map<String, Object>) c.call("status").data();
    }

    @Test
    void theDisplayModeIsPartOfTheConsentAndTheTextSaysWhatIsCaptured(@org.junit.jupiter.api.io.TempDir java.nio.file.Path home) {
        ActivitySettings chosen = ActivitySettings.screenshots(home, 60, 0, false), auto = ActivitySettings.screenshots(home, 60, 0, true);
        assertEquals("screenshots/4:interval=60:blur=0:display=chosen", chosen.version());
        assertEquals("screenshots/4:interval=60:blur=0:display=auto", auto.version());
        String t = ActivitySettings.screenshotsDisclosure(60, 0, "automatic");
        assertTrue(t.contains("PRIMARY display, detected automatically at every capture") && t.contains("never more than one"), "auto text");
        assertFalse(t.contains("that you selected"));
        assertTrue(t.contains("the new primary display is the one captured"));
        String c = ActivitySettings.screenshotsDisclosure(60, 0, "display 1");
        assertTrue(c.contains("that you selected (display 1)") && c.contains("it never switches to another display"));
        assertTrue(t.contains("viewer is ON") && !t.contains("switched off"), "the text no longer says the viewer is off");
        assertTrue(t.contains("WHO CAN READ THE UPLOADED IMAGES"));
    }
}
