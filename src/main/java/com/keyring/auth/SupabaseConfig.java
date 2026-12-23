package com.keyring.auth;

import com.keyring.agent.SessionStore;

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
 *   <li>{@code keyring.config} system property (explicit file path),</li>
 *   <li>{@code $KEYRING_HOME/keyring.properties} (user-private store dir),</li>
 *   <li>{@code ./config/keyring.properties} (dev checkout convenience).</li>
 * </ol>
 * Copy {@code config/keyring.sample.properties} to one of these locations and
 * fill in real values. The sample ships placeholders only; real keys must
 * never be committed.
 */
public final class SupabaseConfig {
    private final String url;
    private final String anonKey;
    private final boolean persistTokens;
    private final int sampleSec;
    private final int shotSec;
    private final int displayIndex;
    private final float shotQuality;
    private final long maxStoreBytes;
    private final int offlineMaxDays;
    private final java.util.Set<String> collectors;
    private final java.util.Set<String> logSources;
    private final java.util.Set<String> approvedApps;
    private final String journalctl;
    private final int idleThresholdSec;
    private final int activitySampleSec;
    private final String idleCommand;
    private final String appNames;
    private final int blurPx;
    private final String role;
    private final java.util.Set<String> browsers;
    private final String domainNames;
    private final java.util.Set<String> activityDomains;
    private final java.util.Set<String> activityApps;
    private final Path source;

    private SupabaseConfig(String url, String anonKey, boolean persistTokens,
                           int sampleSec, int shotSec, int displayIndex,
                           float shotQuality, long maxStoreBytes, int offlineMaxDays,
                           java.util.Set<String> collectors, java.util.Set<String> logSources,
                           java.util.Set<String> approvedApps, String journalctl,
                           int idleThresholdSec, int activitySampleSec, String idleCommand,
                           String appNames, java.util.Set<String> activityApps, int blurPx, String role,
                           java.util.Set<String> browsers, String domainNames,
                           java.util.Set<String> activityDomains, Path source) {
        this.blurPx = blurPx;
        this.role = role;
        this.browsers = browsers;
        this.domainNames = domainNames;
        this.activityDomains = activityDomains;
        this.appNames = appNames;
        this.activityApps = activityApps;
        this.idleThresholdSec = idleThresholdSec;
        this.activitySampleSec = activitySampleSec;
        this.idleCommand = idleCommand;
        this.logSources = logSources;
        this.approvedApps = approvedApps;
        this.journalctl = journalctl;
        this.offlineMaxDays = offlineMaxDays;
        this.collectors = collectors;
        this.url = url;
        this.anonKey = anonKey;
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
                SessionStore.resolveHome().resolve("keyring.properties"),
                Paths.get("config", "keyring.properties"),
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) {
                return fromFile(p);
            }
        }
        throw new ConfigException("no keyring.properties found. Copy config/keyring.sample.properties to "
                + SessionStore.resolveHome().resolve("keyring.properties")
                + " (or set -Dkeyring.config=<path>) and fill in supabase.url and supabase.anon.key.");
    }

    /** Loads config, returning null when absent (for status display). */
    public static SupabaseConfig loadIfPresent() throws ConfigException {
        try {
            return load();
        } catch (ConfigException e) {
            if (e.getMessage().startsWith("no keyring.properties")) {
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
                    + ": set supabase.url and supabase.anon.key (see config/keyring.sample.properties).");
        }
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")
                && !url.startsWith("http://localhost")) {
            throw new ConfigException("supabase.url must be https (http is allowed "
                    + "only for 127.0.0.1/localhost test servers).");
        }
        boolean persist = Boolean.parseBoolean(
                String.valueOf(trim(props.getProperty("auth.persist-tokens"))));
        int sampleSec = intProp(props, p, "collect.interval-sec", 5, 1, 3600);
        int shotSec = intProp(props, p, "screenshot.interval-sec", 1800, 10, 86400);
        String displayRaw = trim(props.getProperty("screenshot.display"));
        // Default and "auto": the PRIMARY display, detected at every capture (-1). A number selects one display explicitly.
        int display = displayRaw == null || displayRaw.isEmpty() || displayRaw.equalsIgnoreCase("auto") ? -1 : intProp(props, p, "screenshot.display", 0, 0, 32);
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
        java.util.Set<String> logSources = new java.util.LinkedHashSet<>();
        String rawSources = trim(props.getProperty("logs.sources"));
        for (String name : (rawSources == null ? "user" : rawSources).split(",")) {
            String n = name.trim().toLowerCase();
            if (n.isEmpty()) {
                continue;
            }
            if (!n.equals("user") && !n.equals("system")) {
                throw new ConfigException("logs.sources must list user and/or system in " + p + ".");
            }
            logSources.add(n);
        }
        java.util.Set<String> apps = new java.util.LinkedHashSet<>();
        String rawApps = trim(props.getProperty("logs.approved-apps"));
        if (rawApps != null) {
            for (String app : rawApps.split(",")) {
                String a = app.trim().toLowerCase();
                if (a.isEmpty()) {
                    continue;
                }
                if (!a.matches("[a-z0-9._@-]{1,64}")) {
                    throw new ConfigException("logs.approved-apps holds an invalid name in " + p + ".");
                }
                apps.add(a);
            }
        }
        String journalctl = trim(props.getProperty("logs.journalctl"));
        int idleThreshold = intProp(props, p, "activity.idle-threshold-sec", 300, 30, 3600);
        int activitySample = intProp(props, p, "activity.sample-sec", 2, 1, 30);
        String idleCommand = trim(props.getProperty("activity.idle-command"));
        String appNames = trim(props.getProperty("activity.app-names"));
        appNames = appNames == null ? "allowlist" : appNames.toLowerCase();
        if (!appNames.equals("named") && !appNames.equals("allowlist")) {
            throw new ConfigException("activity.app-names must be named or allowlist in " + p + ".");
        }
        java.util.Set<String> activityApps = new java.util.LinkedHashSet<>();
        int blurPx = intProp(props, p, "screenshot.blur-px", 0, 0, 64);
        String role = trim(props.getProperty("activity.role"));
        role = role == null ? "employee" : role.toLowerCase();
        if (!role.matches("[a-z0-9._-]{1,40}")) {
            throw new ConfigException("activity.role must be a short lowercase name in " + p + ".");
        }
        String domainNames = trim(props.getProperty("activity.domain-names"));
        domainNames = domainNames == null ? "allowlist" : domainNames.toLowerCase();
        if (!domainNames.equals("named") && !domainNames.equals("allowlist")) {
            throw new ConfigException("activity.domain-names must be named or allowlist in " + p + ".");
        }
        java.util.Set<String> activityDomains = new java.util.LinkedHashSet<>();
        String rawDomains = trim(props.getProperty("activity.approved-domains"));
        if (rawDomains != null) {
            for (String dom : rawDomains.split(",")) {
                String x = dom.trim().toLowerCase();
                if (x.isEmpty()) {
                    continue;
                }
                if (!x.matches("(?=.{3,253}$)([a-z0-9][a-z0-9-]{0,61}\\.)+[a-z][a-z0-9-]{0,61}")) {
                    throw new ConfigException("activity.approved-domains holds an invalid domain in " + p + ".");
                }
                activityDomains.add(x);
            }
        }
        java.util.Set<String> browsers = new java.util.LinkedHashSet<>();
        String rawBrowsers = trim(props.getProperty("activity.browsers"));
        for (String b : (rawBrowsers == null ? "google-chrome,chromium,chromium-browser" : rawBrowsers).split(",")) {
            String x = b.trim().toLowerCase();
            if (x.matches("[a-z0-9._-]{1,64}")) {
                browsers.add(x);
            } else if (!x.isEmpty()) {
                throw new ConfigException("activity.browsers holds an invalid name in " + p + ".");
            }
        }
        String rawActivityApps = trim(props.getProperty("activity.approved-apps"));
        if (rawActivityApps != null) {
            for (String app : rawActivityApps.split(",")) {
                String a = app.trim().toLowerCase();
                if (a.isEmpty()) {
                    continue;
                }
                if (!a.matches("[a-z0-9._-]{1,64}")) {
                    throw new ConfigException("activity.approved-apps holds an invalid name in " + p + ".");
                }
                activityApps.add(a);
            }
        }
        return new SupabaseConfig(url, key, persist,
                sampleSec, shotSec, display, quality, maxMb * 1024L * 1024L,
                offlineDays, java.util.Set.copyOf(collectors), java.util.Set.copyOf(logSources),
                java.util.Set.copyOf(apps), journalctl == null ? "journalctl" : journalctl,
                idleThreshold, activitySample, idleCommand, appNames,
                java.util.Set.copyOf(activityApps), blurPx, role, java.util.Set.copyOf(browsers), domainNames,
                java.util.Set.copyOf(activityDomains), p);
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
        String v = System.getProperty("keyring.config");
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
    public boolean persistTokens() { return persistTokens; }
    /** Telemetry sampling interval, seconds (default 5). */
    public int sampleSec() { return sampleSec; }
    /** Screenshot interval, seconds of RUNNING time (default 1800 = 30 minutes). */
    public int shotSec() { return shotSec; }
    /** Selected display index; -1 (the default) means automatic: the primary display, detected at every capture. */
    public int displayIndex() { return displayIndex; }
    /** JPEG quality in (0,1] (default 0.7). */
    public float shotQuality() { return shotQuality; }
    /** Local evidence cap, bytes (default 256MB). */
    public long maxStoreBytes() { return maxStoreBytes; }
    /** How long cached memberships authorize work without contacting the server. */
    public int offlineMaxDays() { return offlineMaxDays; }
    /** Enabled optional collectors (location is off unless requested). */
    public java.util.Set<String> collectors() { return collectors; }
    /** Log sources the employee may enable: user and/or system (default: user). */
    public java.util.Set<String> logSources() { return logSources; }
    /** Applications whose names may appear in log findings; all others are only counted. */
    public java.util.Set<String> approvedApps() { return approvedApps; }
    /** The journalctl executable (advanced; default "journalctl"). */
    public String journalctl() { return journalctl; }
    /** Seconds without input before time counts as idle (default 300). */
    public int idleThresholdSec() { return idleThresholdSec; }
    /** How often the idle-time source is read while activity monitoring runs (default 2 s). */
    public int activitySampleSec() { return activitySampleSec; }
    /** Optional replacement for the idle-time command (prints idle milliseconds); null = auto-detect. */
    public String idleCommand() { return idleCommand; }
    /** {@code allowlist} (default: listed ids only, everything else OTHER) or {@code named} (explicit opt-in: every id). */
    public String appNames() { return appNames; }
    /** Application ids the employee allows to be named when {@code activity.app-names=allowlist}. */
    public java.util.Set<String> activityApps() { return activityApps; }
    /** Application ids treated as Chromium browsers whose active-tab domain may refine app time. */
    public java.util.Set<String> browsers() { return browsers; }
    /** {@code allowlist} (default) or {@code named} for browser domains. */
    public String domainNames() { return domainNames; }
    public java.util.Set<String> activityDomains() { return activityDomains; }
    /** Pixelation block size applied to screenshots before they are encoded (0 = off, default). */
    public int blurPx() { return blurPx; }
    /** The role used to pick category-policy overrides for the activity-based rating (default employee). */
    public String role() { return role; }
    public Path source() { return source; }
}
