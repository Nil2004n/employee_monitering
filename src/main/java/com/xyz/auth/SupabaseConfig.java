package com.xyz.auth;

import com.xyz.agent.SessionStore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * External configuration. Resolved from (first wins):
 * <ol>
 *   <li>{@code xyz.config} system property (explicit file path),</li>
 *   <li>{@code $XYZ_HOME/xyz.properties} (user-private store dir),</li>
 *   <li>{@code ./config/xyz.properties} (dev checkout convenience).</li>
 * </ol>
 * Copy {@code config/xyz.sample.properties} to one of these locations and
 * fill in real values. The sample ships placeholders only; real keys must
 * never be committed.
 */
public final class SupabaseConfig {
    private final String url;
    private final String anonKey;
    private final String provider;
    private final int redirectPort;
    private final boolean persistTokens;
    private final int sampleSec;
    private final int shotSec;
    private final int displayIndex;
    private final float shotQuality;
    private final long maxStoreBytes;
    private final int offlineMaxDays;
    private final java.util.Set<String> collectors;
    private final Path source;

    private SupabaseConfig(String url, String anonKey, String provider,
                           int redirectPort, boolean persistTokens,
                           int sampleSec, int shotSec, int displayIndex,
                           float shotQuality, long maxStoreBytes, int offlineMaxDays,
                           java.util.Set<String> collectors, Path source) {
        this.offlineMaxDays = offlineMaxDays;
        this.collectors = collectors;
        this.url = url;
        this.anonKey = anonKey;
        this.provider = provider;
        this.redirectPort = redirectPort;
        this.persistTokens = persistTokens;
        this.sampleSec = sampleSec;
        this.shotSec = shotSec;
        this.displayIndex = displayIndex;
        this.shotQuality = shotQuality;
        this.maxStoreBytes = maxStoreBytes;
        this.source = source;
    }

    /** Loads config; throws {@link ConfigException} naming what is missing. */
    public static SupabaseConfig load() throws ConfigException {
        Path explicit = sysPropPath();
        Path[] candidates = {
                explicit,
                SessionStore.resolveHome().resolve("xyz.properties"),
                Paths.get("config", "xyz.properties"),
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) {
                return fromFile(p);
            }
        }
        throw new ConfigException("no xyz.properties found. Copy config/xyz.sample.properties to "
                + SessionStore.resolveHome().resolve("xyz.properties")
                + " (or set -Dxyz.config=<path>) and fill in supabase.url and supabase.anon.key.");
    }

    /** Loads config, returning null when absent (for status display). */
    public static SupabaseConfig loadIfPresent() throws ConfigException {
        try {
            return load();
        } catch (ConfigException e) {
            if (e.getMessage().startsWith("no xyz.properties")) {
                return null;
            }
            throw e;
        }
    }

    static SupabaseConfig fromFile(Path p) throws ConfigException {
        Properties props = new Properties();
        try {
            try (var in = Files.newInputStream(p)) {
                props.load(in);
            }
        } catch (IOException | UncheckedIOException e) {
            throw new ConfigException("cannot read " + p + ": " + e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ConfigException("malformed properties in " + p + ": " + e.getMessage());
        }
        String url = trim(props.getProperty("supabase.url"));
        String key = trim(props.getProperty("supabase.anon.key"));
        if (url == null || key == null
                || url.contains("YOUR_PROJECT_REF") || key.contains("YOUR_ANON")) {
            throw new ConfigException("incomplete Supabase config in " + p
                    + ": set supabase.url and supabase.anon.key (see config/xyz.sample.properties).");
        }
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")
                && !url.startsWith("http://localhost")) {
            throw new ConfigException("supabase.url must be https (http is allowed "
                    + "only for 127.0.0.1/localhost test servers).");
        }
        String provider = trim(props.getProperty("auth.provider"));
        if (provider == null || provider.isEmpty()) {
            provider = "github";
        }
        int port = 43721;
        String portRaw = trim(props.getProperty("auth.redirect-port"));
        if (portRaw != null && !portRaw.isEmpty()) {
            try {
                port = Integer.parseInt(portRaw);
            } catch (NumberFormatException e) {
                throw new ConfigException("auth.redirect-port must be a number in " + p + ".");
            }
            if (port < 1024 || port > 65535) {
                throw new ConfigException("auth.redirect-port out of range in " + p + ".");
            }
        }
        boolean persist = Boolean.parseBoolean(
                String.valueOf(trim(props.getProperty("auth.persist-tokens"))));
        int sampleSec = intProp(props, p, "collect.interval-sec", 5, 1, 3600);
        int shotSec = intProp(props, p, "screenshot.interval-sec", 300, 10, 86400);
        int display = intProp(props, p, "screenshot.display", 0, 0, 32);
        float quality = 0.7f;
        String qRaw = trim(props.getProperty("screenshot.quality"));
        if (qRaw != null && !qRaw.isEmpty()) {
            try {
                quality = Float.parseFloat(qRaw);
            } catch (NumberFormatException e) {
                throw new ConfigException("screenshot.quality must be a number in " + p + ".");
            }
            if (quality <= 0f || quality > 1f) {
                throw new ConfigException("screenshot.quality must be in (0,1] in " + p + ".");
            }
        }
        long maxMb = intProp(props, p, "collect.max-store-mb", 256, 16, 8192);
        int offlineDays = intProp(props, p, "auth.offline-max-days", 7, 1, 30);
        java.util.Set<String> collectors = new java.util.LinkedHashSet<>();
        for (String[] c : new String[][] {{"processes", "true"}, {"network", "true"},
                {"gpu", "true"}, {"location", "false"}}) {
            String raw = trim(props.getProperty("collect." + c[0]));
            String v = raw == null ? c[1] : raw.toLowerCase();
            if (!v.equals("true") && !v.equals("false")) {
                throw new ConfigException("collect." + c[0] + " must be true or false in " + p + ".");
            }
            if (v.equals("true")) {
                collectors.add(c[0]);
            }
        }
        return new SupabaseConfig(url, key, provider, port, persist,
                sampleSec, shotSec, display, quality, maxMb * 1024L * 1024L,
                offlineDays, java.util.Set.copyOf(collectors), p);
    }

    private static int intProp(java.util.Properties props, Path p, String key,
                               int def, int min, int max) throws ConfigException {
        String raw = trim(props.getProperty(key));
        if (raw == null || raw.isEmpty()) {
            return def;
        }
        int v;
        try {
            v = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new ConfigException(key + " must be a number in " + p + ".");
        }
        if (v < min || v > max) {
            throw new ConfigException(key + " out of range [" + min + "," + max + "] in " + p + ".");
        }
        return v;
    }

    private static Path sysPropPath() {
        String v = System.getProperty("xyz.config");
        return v == null || v.isBlank() ? null : Paths.get(v);
    }

    private static String trim(String v) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    public String url() { return url; }
    /** Publishable/anon key. Callers must never log this value. */
    public String anonKey() { return anonKey; }
    public String provider() { return provider; }
    public int redirectPort() { return redirectPort; }
    public String redirectUri() { return "http://127.0.0.1:" + redirectPort + "/callback"; }
    public boolean persistTokens() { return persistTokens; }
    /** Telemetry sampling interval, seconds (default 5). */
    public int sampleSec() { return sampleSec; }
    /** Screenshot interval, seconds of RUNNING time (default 300). */
    public int shotSec() { return shotSec; }
    /** Selected display index (default 0). */
    public int displayIndex() { return displayIndex; }
    /** JPEG quality in (0,1] (default 0.7). */
    public float shotQuality() { return shotQuality; }
    /** Local evidence cap, bytes (default 256MB). */
    public long maxStoreBytes() { return maxStoreBytes; }
    /** How long cached memberships authorize work without contacting the server. */
    public int offlineMaxDays() { return offlineMaxDays; }
    /** Enabled optional collectors (location is off unless requested). */
    public java.util.Set<String> collectors() { return collectors; }
    public Path source() { return source; }
}
