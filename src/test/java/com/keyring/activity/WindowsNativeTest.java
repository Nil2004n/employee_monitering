package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.*;


import com.keyring.platform.ProfileAccess;
import com.keyring.secure.OsKeyVault;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * REAL Windows calls (PowerShell, DPAPI, NTFS ACL, reg.exe). They run only on Windows, which today means the CI runner:
 * a pass is a CI-runner result, not an installed Windows 11 machine, and says nothing about an interactive desktop.
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsNativeTest {
    @Test
    void theProbeHelperCompilesAndAnswersWithANumberAndAName() throws Exception {
        WindowsProbe p = new WindowsProbe(WindowsProbe.PowerShellExchange::new);
        try {
            WindowsProbe.Sample s = p.sample(60_000);
            assertTrue(s.idleMs() >= -1, "idle is a number, or -1 when Windows will not say");
            assertNotNull(s.process());   // empty when no window has the focus (a runner has no desktop user)
        } finally {
            p.close();
        }
    }

    @Test
    void dpapiRoundTripAndDelete(@TempDir Path home) throws Exception {
        OsKeyVault v = OsKeyVault.forCurrentOs(home);
        assertEquals(java.util.Optional.empty(), v.get("ci-test-key"));
        v.put("ci-test-key", "dmFsdWUtMTIz");
        assertEquals("dmFsdWUtMTIz", v.get("ci-test-key").orElseThrow());
        v.delete("ci-test-key");
        assertEquals(java.util.Optional.empty(), v.get("ci-test-key"));
    }

    @Test
    void theProfileAclIsOwnerOnlyAndReadsBack(@TempDir Path base) throws Exception {
        Path dir = base.resolve("profile");
        Files.createDirectories(dir);
        ProfileAccess.secureDirectory(dir);
        ProfileAccess.Verdict v = ProfileAccess.verifyDirectory(dir);
        assertTrue(v.ok(), v.detail());
        Path file = Files.writeString(dir.resolve("x.txt"), "secret");   // a new file inherits the same protection
        assertTrue(Files.isReadable(file));
    }

    @Test
    void browserHostRegistrationIsPerUserAndRemovable(@TempDir Path home) throws Exception {
        String old = System.getProperty("keyring.home");
        System.setProperty("keyring.home", home.toString());
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
            assertEquals(0, BrowserInstaller.run(new String[] {"browser", "install", "--browser", "firefox"},
                    new PrintStream(out), new PrintStream(err)), err.toString());
            String key = "HKCU\\Software\\Mozilla\\NativeMessagingHosts\\" + BrowserInstaller.HOST;
            assertEquals(0, reg("query", key), "the per-user key exists");
            Path manifest = home.resolve("native-host").resolve("firefox-" + BrowserInstaller.HOST + ".json");
            assertTrue(Files.isRegularFile(manifest));
            assertTrue(Files.readString(Path.of(home.toString(), "native-host", "keyring-native-host.cmd")).contains("java.exe"));
            assertEquals(0, BrowserInstaller.run(new String[] {"browser", "uninstall", "--browser", "firefox"},
                    new PrintStream(out), new PrintStream(err)));
            assertNotEquals(0, reg("query", key), "the key is gone after uninstall");
        } finally {
            if (old == null) System.clearProperty("keyring.home"); else System.setProperty("keyring.home", old);
        }
    }

    private static int reg(String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<>(java.util.List.of("reg.exe"));
        cmd.addAll(java.util.List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(p.waitFor(20, TimeUnit.SECONDS));
        return p.exitValue();
    }

    @Test
    void theRealEventLogIsReadableByWevtutilAndANewErrorEventIsSeenOnceWithNoMessageText() throws Exception {
        com.keyring.analysis.WindowsEventLogSourceProbe.run();
    }
}
