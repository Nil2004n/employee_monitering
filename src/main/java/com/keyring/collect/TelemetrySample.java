package com.keyring.collect;

import com.keyring.util.JsonIn;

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

    /** Throws {@link IllegalArgumentException} on a damaged line. */
    public static TelemetrySample fromJsonLine(String json) {
        try {
            JsonIn r = JsonIn.parse(json);
            return new TelemetrySample(r.required("id"), r.required("sessionId"),
                    r.requiredLong("at"), r.optDouble("cpuLoad01"), r.optLong("memTotalBytes"),
                    r.optLong("memAvailBytes"), r.optLong("memUsedBytes"), r.str("error"));
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("bad telemetry line: " + e.getMessage(), e);
        }
    }

    private static String q(String v) {
        return com.keyring.util.JsonOut.quote(v);
    }

    private static String n(Number v) {
        return v == null ? "null" : v.toString();
    }
}
