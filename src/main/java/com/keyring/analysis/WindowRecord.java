package com.keyring.analysis;

import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A finalized (or partial) analysis window: the unit that is stored encrypted
 * and uploaded. It contains aggregates and findings only: never a log message.
 *
 * @param scope   {@code window} or {@code session} (the closing summary)
 * @param partial ended early (break, clock-out, disable, shutdown, interruption)
 */
public record WindowRecord(String id, String sessionId, String scope, long start, long end,
                           boolean partial, String endReason, Map<String, Object> measurements,
                           Map<String, Object> coverage, List<Finding> findings) {

    public static final String VERSION = "log-rules/1";

    /** Deterministic: replaying the same window always yields the same id. */
    public static String stableId(String... parts) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("|", parts).getBytes(StandardCharsets.UTF_8));
            d[6] = (byte) ((d[6] & 0x0f) | 0x50); // version 5 style
            d[8] = (byte) ((d[8] & 0x3f) | 0x80);
            long msb = 0, lsb = 0;
            for (int i = 0; i < 8; i++) {
                msb = (msb << 8) | (d[i] & 0xff);
            }
            for (int i = 8; i < 16; i++) {
                lsb = (lsb << 8) | (d[i] & 0xff);
            }
            return new UUID(msb, lsb).toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("session_id", sessionId);
        m.put("scope", scope);
        m.put("window_start", start);
        m.put("window_end", end);
        m.put("analysis_version", VERSION);
        m.put("partial", partial);
        m.put("end_reason", endReason);
        m.put("measurements", measurements);
        m.put("coverage", coverage);
        List<Object> fs = new ArrayList<>();
        findings.forEach(f -> fs.add(f.toMap()));
        m.put("findings", fs);
        return JsonOut.write(m);
    }

    @SuppressWarnings("unchecked")
    public static WindowRecord fromJson(String json) throws IOException {
        JsonIn r = JsonIn.parse(json);
        List<Finding> fs = new ArrayList<>();
        if (r.get("findings") instanceof List<?> list) {
            for (Object o : list) {
                fs.add(Finding.fromMap(o));
            }
        }
        return new WindowRecord(r.required("id"), r.required("session_id"), r.required("scope"),
                r.requiredLong("window_start"), r.requiredLong("window_end"),
                Boolean.TRUE.equals(r.get("partial")), r.str("end_reason"),
                r.get("measurements") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(),
                r.get("coverage") instanceof Map<?, ?> c ? (Map<String, Object>) c : Map.of(), fs);
    }
}
