package com.keyring.collect;

import com.keyring.collect.probe.Probe;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One stored probe reading with a stable id, so uploads can be retried. */
public record Observation(String id, String sessionId, long atEpochMilli, String kind,
                          String status, String source, Map<String, Object> data, String detail) {

    static Observation of(String sessionId, long at, String kind, Probe.Result r) {
        return new Observation(UUID.randomUUID().toString(), sessionId, at, kind,
                r.status().name(), r.source(), r.data(), r.detail());
    }

    public String toJsonLine() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("sessionId", sessionId);
        m.put("at", atEpochMilli);
        m.put("kind", kind);
        m.put("status", status);
        m.put("source", source);
        m.put("data", data);
        m.put("detail", detail);
        return JsonOut.write(m);
    }

    @SuppressWarnings("unchecked")
    public static Observation fromJsonLine(String json) throws IOException {
        JsonIn r = JsonIn.parse(json);
        Object data = r.get("data");
        return new Observation(r.required("id"), r.required("sessionId"), r.requiredLong("at"),
                r.required("kind"), r.required("status"), r.str("source"),
                data instanceof Map<?, ?> ? (Map<String, Object>) data : Map.of(),
                r.str("detail"));
    }
}
