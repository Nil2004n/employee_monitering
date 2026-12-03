package com.keyring.activity;

import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One closed observation window of work activity (about a minute, wall-minute aligned). Durations are
 * milliseconds and every one is a measured amount of OBSERVED time, so they never add up to more than the
 * window. Time that was not observed is not stored as anything: it is {@link #unobservedMs()}, computed.
 *
 * <p>Contains no input content of any kind: no key identity, no pointer position, no application or
 * window name (those belong to later increments and have their own fields).
 */
public record ActivityWindow(String id, String sessionId, long startMs, long endMs, boolean partial,
                             String endReason, long activeMs, long idleMs, long unknownMs, long inputMs,
                             String level, String sourceState, String source, long idleThresholdMs,
                             long sampleMs, String version) {
    public static final String VERSION = "activity/1";

    public long lengthMs() {
        return endMs - startMs;
    }

    /** Window time with no reading at all (agent stopped, gap, suspend). Never idle, never active. */
    public long unobservedMs() {
        return Math.max(0, lengthMs() - activeMs - idleMs - unknownMs);
    }

    /** Fraction of the window with a successful reading of the idle-time source (0-1). */
    public double coverage() {
        return lengthMs() <= 0 ? 0 : Math.min(1.0, (double) (activeMs + idleMs) / lengthMs());
    }

    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("sessionId", sessionId);
        m.put("start", startMs);
        m.put("end", endMs);
        m.put("partial", partial);
        m.put("endReason", endReason);
        m.put("activeMs", activeMs);
        m.put("idleMs", idleMs);
        m.put("unknownMs", unknownMs);
        m.put("inputMs", inputMs);
        m.put("level", level);
        m.put("sourceState", sourceState);
        m.put("source", source);
        m.put("idleThresholdMs", idleThresholdMs);
        m.put("sampleMs", sampleMs);
        m.put("version", version);
        return JsonOut.write(m);
    }

    public static ActivityWindow fromJson(String json) throws IOException {
        JsonIn r = JsonIn.parse(json);
        return new ActivityWindow(r.required("id"), r.required("sessionId"), r.requiredLong("start"),
                r.requiredLong("end"), Boolean.TRUE.equals(r.get("partial")), r.str("endReason"),
                r.requiredLong("activeMs"), r.requiredLong("idleMs"), r.requiredLong("unknownMs"),
                r.requiredLong("inputMs"), r.str("level"), r.required("sourceState"), r.required("source"),
                r.requiredLong("idleThresholdMs"), r.requiredLong("sampleMs"), r.required("version"));
    }
}
