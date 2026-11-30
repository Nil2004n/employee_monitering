package com.xyz.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {

    private static Path writeProps(Path dir, String body) throws Exception {
        Path p = dir.resolve("xyz.properties");
        Files.writeString(p, body);
        return p;
    }

    @Test
    void missingFileExplainsItself(@TempDir Path dir) {
        String before = System.getProperty("xyz.config");
        System.setProperty("xyz.config", dir.resolve("absent.properties").toString());
        try {
            ConfigException e = assertThrows(ConfigException.class, SupabaseConfig::load);
            assertTrue(e.getMessage().contains("xyz.sample.properties"));
        } finally {
            if (before == null) {
                System.clearProperty("xyz.config");
            } else {
                System.setProperty("xyz.config", before);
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
        assertEquals("github", c.provider());
        assertEquals(43721, c.redirectPort());
        assertEquals("http://127.0.0.1:43721/callback", c.redirectUri());
        assertFalse(c.persistTokens());
    }

    @Test
    void badPortIsRejected(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\nauth.redirect-port=abc\n");
        assertThrows(ConfigException.class, () -> SupabaseConfig.fromFile(p));
    }

    @Test
    void collectionDefaults(@TempDir Path dir) throws Exception {
        Path p = writeProps(dir, "supabase.url=https://demo.supabase.co\n"
                + "supabase.anon.key=anon-key\n");
        SupabaseConfig c = SupabaseConfig.fromFile(p);
        assertEquals(5, c.sampleSec());
        assertEquals(300, c.shotSec());
        assertEquals(0, c.displayIndex());
        assertEquals(0.7f, c.shotQuality());
        assertEquals(256L * 1024L * 1024L, c.maxStoreBytes());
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
