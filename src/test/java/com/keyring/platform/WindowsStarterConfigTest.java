package com.keyring.platform;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.auth.SupabaseConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The starter settings that scripts/windows/keyring.ps1 appends on Windows must be accepted by the real config loader: a rejected name
 * makes every keyring command exit with a config error (found on the first successful Windows setup run in CI).
 */
class WindowsStarterConfigTest {
    private String saved = System.getProperty("keyring.config");

    @AfterEach
    void restore() {
        if (saved == null) System.clearProperty("keyring.config"); else System.setProperty("keyring.config", saved);
    }

    private static String literal(String script, String variable) {
        Matcher m = Pattern.compile("\\$" + variable + " = '([^']*)'").matcher(script);
        assertTrue(m.find(), variable + " not found in keyring.ps1");
        return m.group(1);
    }

    @Test
    void theWindowsStarterListsAreAcceptedByTheRealConfigLoader(@TempDir Path dir) throws Exception {
        String script = Files.readString(Path.of("scripts/windows/keyring.ps1"));
        Matcher browsers = Pattern.compile("'(activity\\.browsers=[^']*)'").matcher(script);
        assertTrue(browsers.find(), "activity.browsers line not found");
        Path props = dir.resolve("keyring.properties");
        Files.writeString(props, "supabase.url=https://example.supabase.co\nsupabase.anon.key=sb_publishable_test\nauth.persist-tokens=false\n"
                + "activity.approved-apps=" + literal(script, "winApps") + "\n"
                + "activity.approved-domains=" + literal(script, "winDomains") + "\n"
                + browsers.group(1) + "\n"
                + "logs.approved-apps=" + literal(script, "winApps") + "\n"
                + "logs.sources=user\n");
        System.setProperty("keyring.config", props.toString());
        SupabaseConfig cfg = assertDoesNotThrow(SupabaseConfig::load, "the Windows starter settings must load");
        assertTrue(cfg.activityApps().contains("chrome"));
        assertTrue(cfg.browsers().contains("msedge"));
        assertTrue(cfg.approvedApps().contains("chrome"), "logs.approved-apps from the starter");
        assertTrue(Pattern.compile("logs\\.approved-apps=").matcher(script).find(), "setup writes logs.approved-apps");
    }
}
