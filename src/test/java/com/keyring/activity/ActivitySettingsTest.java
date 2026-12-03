package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.auth.SupabaseConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Consent is per feature and per exact disclosure; naming mode and the approved list are part of it. */
class ActivitySettingsTest {
    @TempDir
    Path dir;

    @Test
    void theDefaultNamingModeIsAllowlist() throws Exception {
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, "supabase.url=http://127.0.0.1:1\nsupabase.anon.key=k\n");
        String saved = System.getProperty("keyring.config");
        System.setProperty("keyring.config", p.toString());
        try {
            SupabaseConfig c = SupabaseConfig.load();
            assertEquals("allowlist", c.appNames());
            assertTrue(c.activityApps().isEmpty(), "nothing is named unless the employee lists it");
        } finally {
            if (saved == null) {
                System.clearProperty("keyring.config");
            } else {
                System.setProperty("keyring.config", saved);
            }
        }
    }

    @Test
    void namedModeNeedsItsOwnDisclosureAndConsent() throws Exception {
        ActivitySettings allow = ActivitySettings.apps(dir, "allowlist", Set.of("code"));
        allow.enable(1);
        assertTrue(allow.allowed());
        // Config switched to named: the stored consent was for another disclosure text.
        ActivitySettings named = ActivitySettings.apps(dir, "named", Set.of("code"));
        assertFalse(named.allowed(), "consent to the allowlist text is not consent to naming every application");
        assertNotEquals(allow.version(), named.version());
        named.enable(2);
        assertTrue(named.allowed());
        // and back: the named consent does not carry over either
        assertFalse(allow.allowed());
        assertTrue(ActivitySettings.appsDisclosure("xprop", "named", Set.of()).contains("EVERY application"));
        assertTrue(ActivitySettings.appsDisclosure("xprop", "allowlist", Set.of("code")).contains("recorded as OTHER"));
    }

    @Test
    void changingTheApprovedListAsksAgain() throws Exception {
        ActivitySettings a = ActivitySettings.apps(dir, "allowlist", Set.of("code"));
        a.enable(1);
        assertFalse(ActivitySettings.apps(dir, "allowlist", Set.of("code", "firefox")).allowed());
        assertTrue(ActivitySettings.apps(dir, "allowlist", Set.of("code")).allowed());
    }

    @Test
    void activityAndApplicationConsentsAreIndependentFilesAndVersions() throws Exception {
        ActivitySettings idle = ActivitySettings.idle(dir);
        ActivitySettings apps = ActivitySettings.apps(dir, "allowlist", Set.of());
        idle.enable(1);
        assertTrue(idle.allowed());
        assertFalse(apps.allowed());
        apps.enable(2);
        idle.disable();
        assertFalse(idle.allowed());
        assertTrue(apps.allowed());
    }
}
