package com.keyring.analysis;

import com.keyring.util.JsonIn;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One explainable result. {@code kind} separates an observation (what the logs
 * and measurements show) from an interpretation (what that may mean, always
 * hedged). {@code dimension} separates device/application efficiency, observed
 * work-pattern indicators, monitoring quality and employee output.
 * {@code evidenceQuality} is rule-based (coverage and completeness), not a
 * statistical confidence.
 */
public record Finding(String id, String ruleId, String kind, String dimension, String severity,
                      String analysisVersion, String identifier, long windowStart, long windowEnd,
                      String evidenceQuality, Map<String, Object> evidence, Map<String, Object> coverage,
                      String explanation, String limitations) {

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("rule_id", ruleId);
        m.put("kind", kind);
        m.put("dimension", dimension);
        m.put("severity", severity);
        m.put("analysis_version", analysisVersion);
        m.put("identifier", identifier);
        m.put("window_start", windowStart);
        m.put("window_end", windowEnd);
        m.put("evidence_quality", evidenceQuality);
        m.put("evidence", evidence);
        m.put("coverage", coverage);
        m.put("explanation", explanation);
        m.put("limitations", limitations);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Finding fromMap(Object o) throws IOException {
        JsonIn r = JsonIn.of(o);
        return new Finding(r.required("id"), r.required("rule_id"), r.required("kind"), r.required("dimension"),
                r.required("severity"), r.required("analysis_version"), r.str("identifier"),
                r.requiredLong("window_start"), r.requiredLong("window_end"), r.required("evidence_quality"),
                r.get("evidence") instanceof Map<?, ?> e ? (Map<String, Object>) e : Map.of(),
                r.get("coverage") instanceof Map<?, ?> c ? (Map<String, Object>) c : Map.of(),
                r.required("explanation"), r.required("limitations"));
    }
}
