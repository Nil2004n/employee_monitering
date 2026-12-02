package com.keyring.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** File generation only: platform startup behaviour needs the real platform. */
class AutostartTest {
    private final List<List<String>> ran = new ArrayList<>();

    private Autostart autostart(Autostart.Os os, Path home) {
        return new Autostart(os, home, cmd -> {
            ran.add(cmd);
            return 0;
        }, List.of("/opt/my java/bin/java", "-cp", "/a&b/100%/x.jar", "com.keyring.cli.Main",
                "agent", "run"));
    }

    @Test
    void linuxInstallsSupervisedUserUnit(@TempDir Path home) throws Exception {
        Autostart a = autostart(Autostart.Os.LINUX, home);
        a.install();
        assertTrue(a.isInstalled());
        String unit = Files.readString(a.files().get(0));
        assertTrue(unit.contains("Restart=on-failure"));
        assertTrue(unit.contains("RestartPreventExitStatus=3"));
        assertTrue(unit.contains("\"/opt/my java/bin/java\""));
        assertTrue(unit.contains("100%%"), "systemd specifiers escaped");
        assertTrue(Files.readString(a.files().get(1)).contains("import-environment DISPLAY"));
        a.uninstall();
        assertFalse(Files.exists(a.files().get(0)));
        assertTrue(ran.contains(List.of("systemctl", "--user", "stop", "keyring-agent.service")));
    }

    @Test
    void macInstallsGuiSessionLaunchAgent(@TempDir Path home) throws Exception {
        Autostart a = autostart(Autostart.Os.MACOS, home);
        a.install();
        String plist = Files.readString(a.files().get(0));
        assertTrue(plist.contains("<string>Aqua</string>"));
        assertTrue(plist.contains("/a&amp;b/"), "XML escaped");
        assertTrue(a.files().get(0).startsWith(home.resolve("Library/LaunchAgents")));
        a.uninstall();
        assertFalse(a.isInstalled());
    }

    @Test
    void windowsInstallsPerUserStartupScript(@TempDir Path home) throws Exception {
        Autostart a = autostart(Autostart.Os.WINDOWS, home);
        a.install();
        String script = Files.readString(a.files().get(0));
        assertTrue(script.contains("start \"\" \"/opt/my java/bin/java\""));
        assertTrue(script.contains("100%%"));
        assertTrue(ran.isEmpty(), "no privileged or registry commands");
    }

    @Test
    void uninstallKeepsProfileData(@TempDir Path home) throws Exception {
        Path evidence = home.resolve(".keyring-agent/session.json");
        Files.createDirectories(evidence.getParent());
        Files.writeString(evidence, "{}");
        Autostart a = autostart(Autostart.Os.LINUX, home);
        a.install();
        a.uninstall();
        assertTrue(Files.exists(evidence));
    }
}
