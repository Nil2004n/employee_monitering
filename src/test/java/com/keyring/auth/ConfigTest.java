package com.keyring.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {

    private static Path writeProps(Path dir, String body) throws Exception {
        Path p = dir.resolve("keyring.properties");
        Files.writeString(p, body);
        return p;
    }

    @Test
    void missingFileExplainsItself(@TempDir Path dir) {
        String before = System.getProperty("keyring.config");
        System.setProperty("keyring.config", dir.resolve("absent.properties").toString());
        try {
            ConfigException e = assertThrows(ConfigException.class, SupabaseConfig::load);
            assertTrue(e.getMessage().contains("keyring.sample.properties"));
        } finally {
            if (before == null) {
                System.clearProperty("keyring.config");
            } else {
                System.setProperty("keyring.config", before);
            }
        }
    }

    @Test
    void placeholdersAreRejected(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://YOUR_PROJECT_REF.supabase.co\n"
                + "supabase.anon.key=YOUR_ANON_PUBLISHABLE_KEY\n");
        ConfigException e = assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(p));
        assertTrue(e.getMessage().contains("incomplete"));
    }

    @Test
    void missingKeyIsRejected(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n");
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(p));
    }

    @Test
    void plainHttpIsRejected(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=http://demo.supabase.co\n"
                + "supabase.anon.key=abc\n");
        ConfigException e = assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(p));
        assertTrue(e.getMessage().contains("https"));
    }

    @Test
    void validFileLoadsWithDefaults(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\n");
        SupabaseConfig c = SupabaseConfig.fromFile(p);
        assertEquals("https://demo.supabase.co", c.url());
        assertFalse(c.persistTokens());
    }

    @Test
    void settingsFromEarlierVersionsAreIgnored(@TempDir Path dir) throws Exception {
        // Browser sign-in was removed; its keys must not break an existing file.
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\nauth.provider=google\nauth.redirect-port=abc\n");
        assertEquals("https://demo.supabase.co", SupabaseConfig.fromFile(p).url());
    }

    @Test
    void collectionDefaults(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\n");
        SupabaseConfig c = SupabaseConfig.fromFile(p);
        assertEquals(5, c.sampleSec());
        assertEquals(1800, c.shotSec());
        assertEquals(-1, c.displayIndex(), "no selection means automatic detection of the primary display");
        assertEquals(0.7f, c.shotQuality());
        assertEquals(256L * 1024L * 1024L, c.maxStoreBytes());
    }

    @Test
    void displayAutoIsTheDefaultAndAnExplicitNumberStillWorks(@TempDir Path dir) throws Exception {
        String base = "supabase.url=https://demo.supabase.co\nsupabase.anon.key=anon-key\n";
        assertEquals(-1, SupabaseConfig.fromFile(writeProps(dir, base + "screenshot.display=auto\n")).displayIndex());
        assertEquals(-1, SupabaseConfig.fromFile(writeProps(dir, base + "screenshot.display=AUTO\n")).displayIndex());
        assertEquals(-1, SupabaseConfig.fromFile(writeProps(dir, base + "screenshot.display=\n")).displayIndex());
        assertEquals(1, SupabaseConfig.fromFile(writeProps(dir, base + "screenshot.display=1\n")).displayIndex());
    }

    @Test
    void collectionOverrides(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\n"
                + "collect.interval-sec=10\n"
                + "screenshot.interval-sec=60\n"
                + "screenshot.display=2\n"
                + "screenshot.quality=0.5\n"
                + "collect.max-store-mb=64\n");
        SupabaseConfig c = SupabaseConfig.fromFile(p);
        assertEquals(10, c.sampleSec());
        assertEquals(60, c.shotSec());
        assertEquals(2, c.displayIndex());
        assertEquals(0.5f, c.shotQuality());
        assertEquals(64L * 1024L * 1024L, c.maxStoreBytes());
    }

    @Test
    void badCollectionValuesRejected(@TempDir Path dir) throws Exception {
        String base = "supabase.url=https://demo.supabase.co\nsupabase.anon.key=anon-key\n";
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "collect.interval-sec=0\n")));
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "screenshot.interval-sec=5\n")));
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "screenshot.quality=0\n")));
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "screenshot.quality=1.5\n")));
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "screenshot.display=-1\n")));
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(
                writeProps(dir, base + "collect.max-store-mb=1\n")));
    }
}
