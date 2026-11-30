package com.xyz.collect;

import java.util.Objects;

/**
 * One CPU/RAM reading. Units are explicit; unavailable readings are null,
 * never stored as zero. CPU is a system-wide utilization fraction (0-1)
 * across all CPUs, matching {@code telemetry_samples.cpu_pct} as
 * {@code cpuLoad01 * 100}. Memory: {@code used = total - available}.
 */
public final class TelemetrySample {
    private final String id;
    private final String sessionId;
    private final long atEpochMilli;
    private final Double cpuLoad01; // null = unavailable
    private final Long memTotalBytes; // null = unavailable
    private final Long memAvailBytes; // null = unavailable
    private final Long memUsedBytes; // computed total - available, null if either missing
    private final String error; // nullable; why this reading is partial/missing

    public TelemetrySample(String id, String sessionId, long atEpochMilli,
                           Double cpuLoad01, Long memTotalBytes, Long memAvailBytes,
                           Long memUsedBytes, String error) {
        this.id = Objects.requireNonNull(id);
        this.sessionId = Objects.requireNonNull(sessionId);
        this.atEpochMilli = atEpochMilli;
        this.cpuLoad01 = cpuLoad01;
        this.memTotalBytes = memTotalBytes;
        this.memAvailBytes = memAvailBytes;
        this.memUsedBytes = memUsedBytes;
        this.error = error;
    }

    public String id() { return id; }
    public String sessionId() { return sessionId; }
    public long atEpochMilli() { return atEpochMilli; }
    public Double cpuLoad01() { return cpuLoad01; }
    public Long memTotalBytes() { return memTotalBytes; }
    public Long memAvailBytes() { return memAvailBytes; }
    public Long memUsedBytes() { return memUsedBytes; }
    public String error() { return error; }

    /** 0-100 for the {@code cpu_pct} column; null stays null. */
    public Double cpuPct() {
        return cpuLoad01 == null ? null : cpuLoad01 * 100.0;
    }

    public String toJsonLine() {
        return "{\"id\":" + q(id) + ",\"sessionId\":" + q(sessionId)
                + ",\"at\":" + atEpochMilli
                + ",\"cpuLoad01\":" + n(cpuLoad01)
                + ",\"memTotalBytes\":" + n(memTotalBytes)
                + ",\"memAvailBytes\":" + n(memAvailBytes)
                + ",\"memUsedBytes\":" + n(memUsedBytes)
                + ",\"error\":" + q(error) + "}";
    }

    public static TelemetrySample fromJsonLine(String json) {
        String id = req(json, "id");
        String sid = req(json, "sessionId");
        String at = req(json, "at");
        if (id == null || sid == null || at == null) {
            throw new IllegalArgumentException("bad telemetry line");
        }
        return new TelemetrySample(id, sid, Long.parseLong(at),
                dbl(req(json, "cpuLoad01")), lng(req(json, "memTotalBytes")),
                lng(req(json, "memAvailBytes")), lng(req(json, "memUsedBytes")),
                req(json, "error"));
    }

    private static String q(String v) {
        return v == null ? "null"
                : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String n(Number v) {
        return v == null ? "null" : v.toString();
    }

    private static String req(String json, String key) {
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return null;
        }
        int s = i + k.length();
        while (s < json.length() && Character.isWhitespace(json.charAt(s))) {
            s++;
        }
        if (s >= json.length()) {
            return null;
        }
        if (json.charAt(s) == '"') {
            int e = json.indexOf('"', s + 1);
            return e < 0 ? null : json.substring(s + 1, e);
        }
        int e = s;
        while (e < json.length() && ",}".indexOf(json.charAt(e)) < 0) {
            e++;
        }
        String tok = json.substring(s, e).trim();
        return "null".equals(tok) ? null : tok;
    }

    private static Double dbl(String v) {
        return v == null ? null : Double.valueOf(v);
    }

    private static Long lng(String v) {
        return v == null ? null : Long.valueOf(v);
    }
}
