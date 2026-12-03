package com.keyring.activity;

import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * One closed observation window of work activity (about a minute, wall-minute aligned). Every duration is a
 * measured amount of observed time in milliseconds, so none can add up to more than the window.
 *
 * <p>Idle accounting (only when idle monitoring was on): {@code belowThresholdMs} (idle counter below the
 * threshold), {@code idleMs} (at or above it), {@code unknownMs} (source unsupported, denied or failed).
 * Window time with no reading at all (a gap, an agent stop) is {@link #unobservedMs()}; together with
 * {@code unknownMs} it is the window's UNKNOWN time. Nothing is ever extended over a gap.
 *
 * <p>App accounting (only when app monitoring was on): {@code apps} maps a normalized application id
 * (or {@code OTHER}) to its foreground milliseconds while BELOW the idle threshold, IDLE, or UNCLASSIFIED (idle signal off or
 * unknown); {@code appUnknownMs} is time the foreground app could not be read. {@code fullyObservedMs} is time in
 * which every enabled signal was read successfully.
 *
 * <p>No input content, window title, path, command line or URL exists in this record.
 */
public record ActivityWindow(String id, String sessionId, long startMs, long endMs, boolean partial,
                             String endReason, boolean idleEnabled, boolean appsEnabled,
                             long belowThresholdMs, long idleMs, long unknownMs, long appUnknownMs, long fullyObservedMs,
                             Map<String, long[]> apps, boolean domainsEnabled, long domainUnavailableMs,
                             Map<String, long[]> domains, java.util.List<String> browserApps, String sourceState, String source,
                             String appSourceState, String appSource, long idleThresholdMs, long sampleMs,
                             String version) {
    public static final String VERSION = "activity/3";
    public static final String OTHER = "OTHER";

    public long lengthMs() {
        return endMs - startMs;
    }

    /** Window time with no reading at all. Never idle, never active. */
    public long unobservedMs() {
        long observed = Math.max(belowThresholdMs + idleMs + unknownMs, rateOrAppObserved());
        return Math.max(0, lengthMs() - observed);
    }

    private long rateOrAppObserved() {
        long a = 0;
        for (long[] v : apps.values()) {
            a += v[0] + v[1] + v[2];
        }
        return a + appUnknownMs;
    }

    /** Fraction of the window with a successful idle reading (0-1). */
    public double coverage() {
        return lengthMs() <= 0 ? 0 : Math.min(1.0, (double) (belowThresholdMs + idleMs) / lengthMs());
    }

    /**
     * Input-recency: the share of OBSERVED time below the idle threshold, in 0-1, or null when nothing was
     * observed. It describes how recently input occurred; it is not a count of inputs and not a measure of
     * work.
     */
    public Double belowThresholdShare() {
        long observed = belowThresholdMs + idleMs;
        return observed <= 0 ? null : (double) belowThresholdMs / observed;
    }

    /** Browser time with no usable domain (extension absent, stale, private tab, non-web page). */
    public long domainUnavailableMsOrZero() {
        return domainUnavailableMs;
    }

    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("sessionId", sessionId);
        m.put("start", startMs);
        m.put("end", endMs);
        m.put("partial", partial);
        m.put("endReason", endReason);
        m.put("idleEnabled", idleEnabled);
        m.put("appsEnabled", appsEnabled);
        m.put("belowThresholdMs", belowThresholdMs);
        m.put("idleMs", idleMs);
        m.put("unknownMs", unknownMs);
        m.put("appUnknownMs", appUnknownMs);
        m.put("fullyObservedMs", fullyObservedMs);
        m.put("apps", appsJson());
        m.put("domainsEnabled", domainsEnabled);
        m.put("domainUnavailableMs", domainUnavailableMs);
        m.put("domains", mapJson(domains));
        m.put("browserApps", browserApps);
        m.put("sourceState", sourceState);
        m.put("source", source);
        m.put("appSourceState", appSourceState);
        m.put("appSource", appSource);
        m.put("idleThresholdMs", idleThresholdMs);
        m.put("sampleMs", sampleMs);
        m.put("version", version);
        return JsonOut.write(m);
    }

    /** The upload and storage shape of {@code apps}: id -> {below_threshold_ms, idle_ms, unclassified_ms}. */
    public Map<String, Object> appsJson() {
        return mapJson(apps);
    }

    /** The upload and storage shape of {@code domains}: same shape as {@link #appsJson()}. */
    public Map<String, Object> domainsJson() {
        return mapJson(domains);
    }

    private static Map<String, Object> mapJson(Map<String, long[]> src) {
        Map<String, Object> out = new TreeMap<>();
        src.forEach((k, v) -> {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("below_threshold_ms", v[0]);
            o.put("idle_ms", v[1]);
            o.put("unclassified_ms", v[2]);
            out.put(k, o);
        });
        return out;
    }

    @SuppressWarnings("unchecked")
    public static ActivityWindow fromJson(String json) throws IOException {
        JsonIn r = JsonIn.parse(json);
        Map<String, long[]> apps = readMap(r.get("apps"));
        Map<String, long[]> domains = readMap(r.get("domains"));
        return new ActivityWindow(r.required("id"), r.required("sessionId"), r.requiredLong("start"),
                r.requiredLong("end"), Boolean.TRUE.equals(r.get("partial")), r.str("endReason"),
                Boolean.TRUE.equals(r.get("idleEnabled")), Boolean.TRUE.equals(r.get("appsEnabled")),
                r.requiredLong("belowThresholdMs"), r.requiredLong("idleMs"), r.requiredLong("unknownMs"),
                r.requiredLong("appUnknownMs"), r.requiredLong("fullyObservedMs"), apps,
                Boolean.TRUE.equals(r.get("domainsEnabled")), r.optLong("domainUnavailableMs") == null ? 0 : r.optLong("domainUnavailableMs"),
                domains, readList(r.get("browserApps")), r.required("sourceState"),
                r.required("source"), r.required("appSourceState"), r.required("appSource"),
                r.requiredLong("idleThresholdMs"), r.requiredLong("sampleMs"), r.required("version"));
    }

    private static java.util.List<String> readList(Object raw) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw instanceof java.util.List<?> l) {
            l.forEach(o -> out.add(String.valueOf(o)));
        }
        return out;
    }

    private static Map<String, long[]> readMap(Object raw) {
        Map<String, long[]> out = new TreeMap<>();
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getValue() instanceof Map<?, ?> v) {
                    out.put(String.valueOf(e.getKey()), new long[] {num(v.get("below_threshold_ms")),
                            num(v.get("idle_ms")), num(v.get("unclassified_ms"))});
                }
            }
        }
        return out;
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }
}
