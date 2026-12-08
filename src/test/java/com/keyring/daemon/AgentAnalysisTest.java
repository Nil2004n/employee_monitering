package com.keyring.daemon;

import com.keyring.agent.SessionStore;
import com.keyring.analysis.WindowRecord;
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
 * The real agent daemon with a scripted fake journalctl (synthetic entries, no real logs).
 * Proves the wiring: consent, RUNNING-only reading, findings in status, finalization at
 * clock-out before any upload, and that nothing needs the network.
 */
// Linux behaviour tests (POSIX permissions, sh scripts, Linux consent texts). Windows has its own consent versions and refuses live evidence; see WindowsPortTest.
@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
class AgentAnalysisTest {
    static final String BOOT = "d07b2cdac7e94b6eb70e34e0296fd122";

    private static String entry(int seq, String comm) {
        return "{\"__CURSOR\":\"s=1fbc10aea57541c987ea818237f4a967;i=" + Integer.toHexString(seq) + ";b=" + BOOT
                + ";m=5f5e100;t=5;x=1\",\"__REALTIME_TIMESTAMP\":\"" + System.currentTimeMillis() * 1000
                + "\",\"__MONOTONIC_TIMESTAMP\":\"" + (100_000_000L + seq * 1000L) + "\",\"_BOOT_ID\":\"" + BOOT
                + "\",\"MESSAGE_ID\":\"fc2e22bc6ee647b6b90729ab34a250b1\",\"COREDUMP_COMM\":\"" + comm
                + "\",\"COREDUMP_PID\":\"" + (1000 + seq) + "\",\"PRIORITY\":\"2\","
                + "\"MESSAGE\":\"password=hunter2 /home/alice/secret\"}";
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 25_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for " + what);
            Thread.sleep(150);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> analysis(AgentClient c) throws Exception {
        return (Map<String, Object>) c.call("status").data().get("analysis");
    }

    @Test
    void consentRunningOnlyFindingsAndFinalizationThroughTheRealAgent(@TempDir Path home) throws Exception {
        Path bin = Files.createDirectories(home.resolve("fake"));
        Path journal = bin.resolve("journal.jsonl");
        Files.writeString(journal, "");
        Path script = bin.resolve("journalctl");
        Files.writeString(script, """
                #!/bin/sh
                d=$(dirname "$0")
                case "$*" in
                  *--show-cursor*)
                    n=$(wc -l < "$d/journal.jsonl" | tr -d ' ')
                    echo "-- cursor: s=1fbc10aea57541c987ea818237f4a967;i=$(printf '%x' "$n");b=@BOOT@;m=1;t=1;x=1"
                    exit 0;;
                esac
                n=0
                for a in "$@"; do
                  case "$a" in
                    --after-cursor=*) h=$(printf '%s' "${a#--after-cursor=}" | sed -n 's/.*;i=\\([0-9a-f]*\\);.*/\\1/p'); n=$((0x$h));;
                  esac
                done
                tail -n +$((n+1)) "$d/journal.jsonl"
                """.replace("@BOOT@", BOOT));
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path props = home.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=http://127.0.0.1:1\nsupabase.anon.key=k\n"
                + "logs.journalctl=" + script + "\nlogs.approved-apps=editor\n");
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

            // Off until explicitly enabled; consent must name the exact disclosure that was shown.
            assertEquals(false, analysis(c).get("enabled"));
            assertEquals(2, c.call("monitor-set", Map.of("enabled", true)).code());
            assertEquals(2, c.call("monitor-set", Map.of("enabled", true, "disclosure", "something else")).code());
            AgentClient.Reply disc = c.call("monitor-disclosure");
            String text = (String) disc.data().get("text");
            assertTrue(text.contains("ONLY while a work session is RUNNING"));
            assertTrue(text.contains("editor") && text.contains("NOT kept or uploaded"));
            assertTrue(c.call("monitor-set", Map.of("enabled", true, "disclosure", disc.data().get("version"))).ok());
            assertEquals("WAITING", analysis(c).get("state"), "enabled, but no session is running");
            assertEquals(0, ((Number) analysis(c).get("eventsProcessed")).intValue());

            Files.writeString(journal, entry(1, "editor") + "\n", StandardOpenOption.APPEND); // before clock-in: never read
            assertTrue(c.call("clock-in", Map.of("workspace", "TEST-WS")).ok());
            String sid = (String) c.call("status").data().get("sessionId");
            await("the interval to open", () -> "RUNNING".equals(analysisState(c)));

            Files.writeString(journal, entry(2, "editor") + "\n" + entry(3, "editor") + "\n", StandardOpenOption.APPEND);
            await("findings", () -> String.valueOf(unchecked(c).get("findings")).contains("LOG-CRASH-REPEAT"));
            Map<String, Object> a = unchecked(c);
            assertEquals(2, ((Number) a.get("eventsProcessed")).intValue(), "the entry from before clock-in was not read");
            assertTrue(String.valueOf(a.get("findings")).contains("limitations"));
            for (String leak : new String[] {"hunter2", "alice", "password"}) {
                assertFalse(c.call("status").data().toString().contains(leak), leak);
            }

            // Clock-out: the final window and the summary exist before the call returns.
            assertTrue(c.call("clock-out").ok());
            EvidenceStore store = new EvidenceStore(profile);
            List<String> windows = store.analysisWindows(sid);
            assertFalse(windows.isEmpty());
            WindowRecord last = WindowRecord.fromJson(windows.get(windows.size() - 1));
            assertEquals("session", last.scope());
            assertTrue(last.findings().stream().anyMatch(f -> f.ruleId().equals("LOG-OUTPUT-NOT-AVAILABLE")));
            assertTrue(windows.stream().anyMatch(w -> w.contains("clock-out")));
            assertEquals(2, countCrashes(windows));
            await("monitoring to stop", () -> "WAITING".equals(analysisState(c)));
            Files.writeString(journal, entry(4, "editor") + "\n", StandardOpenOption.APPEND);
            Thread.sleep(6_500);
            assertEquals(2, countCrashes(store.analysisWindows(sid)), "nothing after clock-out is read");
            assertTrue(Files.isDirectory(profile.resolve("telemetry").resolve(sid)),
                    "no server reachable: results stay pending locally");

            assertTrue(c.call("monitor-set", Map.of("enabled", false)).ok());
            assertEquals("DISABLED", analysisState(c));
        }
    }

    private static String analysisState(AgentClient c) {
        try {
            return String.valueOf(analysis(c).get("state"));
        } catch (Exception e) {
            return "?";
        }
    }

    private static Map<String, Object> unchecked(AgentClient c) {
        try {
            return analysis(c);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static int countCrashes(List<String> windows) throws Exception {
        int n = 0;
        for (String w : windows) {
            WindowRecord r = WindowRecord.fromJson(w);
            if ("window".equals(r.scope()) && r.measurements().get("events") instanceof Map<?, ?> m
                    && m.get("APP_CRASH") instanceof Number c) {
                n += c.intValue();
            }
        }
        return n;
    }
}
