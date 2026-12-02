package com.keyring.analysis;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The closing, session-level record built from a session's windows. */
public final class AnalysisSummary {
    private AnalysisSummary() {}

    /**
     * Appends the session summary if the session has windows and no summary
     * yet. Idempotent. Returns true when one was written.
     */
    public static boolean ensure(AnalysisStore store, String sessionId) throws IOException {
        List<WindowRecord> windows = new ArrayList<>();
        for (String json : store.analysisWindows(sessionId)) {
            try {
                windows.add(WindowRecord.fromJson(json));
            } catch (IOException damaged) {
                // Kept on disk by the store; not part of the summary.
            }
        }
        if (windows.isEmpty() || windows.stream().anyMatch(w -> "session".equals(w.scope()))) {
            return false;
        }
        store.appendAnalysisWindow(sessionId, build(sessionId, windows).toJson());
        return true;
    }

    @SuppressWarnings("unchecked")
    static WindowRecord build(String sessionId, List<WindowRecord> windows) {
        long start = Long.MAX_VALUE, end = 0, windowMs = 0, observed = 0, gap = 0, dropped = 0, blocker = 0;
        int partial = 0, incomplete = 0;
        Map<String, Integer> events = new TreeMap<>();
        Map<String, Integer> byRule = new TreeMap<>();
        Map<String, Map<String, Integer>> apps = new TreeMap<>();
        long samples = 0, highMem = 0;
        double memMax = 0, cpuMax = 0;
        boolean anyMem = false, anyCpu = false;
        for (WindowRecord w : windows) {
            start = Math.min(start, w.start());
            end = Math.max(end, w.end());
            partial += w.partial() ? 1 : 0;
            Map<String, Object> cov = w.coverage();
            windowMs += num(cov.get("window_ms"));
            observed += num(cov.get("observed_ms"));
            gap += num(cov.get("gap_ms"));
            incomplete += Boolean.TRUE.equals(cov.get("complete")) ? 0 : 1;
            dropped += num(w.measurements().get("dropped_events"));
            blocker += num(w.measurements().get("blocker_ms")); // windows are disjoint: no double counting
            if (w.measurements().get("events") instanceof Map<?, ?> e) {
                e.forEach((k, v) -> events.merge(String.valueOf(k), ((Number) v).intValue(), Integer::sum));
            }
            if (w.measurements().get("apps") instanceof Map<?, ?> a && apps.size() < 64) {
                a.forEach((k, v) -> ((Map<String, Object>) v).forEach((c, n) ->
                        apps.computeIfAbsent(String.valueOf(k), x -> new TreeMap<>()).merge(c, ((Number) n).intValue(), Integer::sum)));
            }
            if (w.measurements().get("resources") instanceof Map<?, ?> r) {
                samples += num(r.get("samples"));
                highMem += num(r.get("high_mem_samples"));
                if (r.get("mem_used_pct_max") instanceof Number n) {
                    anyMem = true;
                    memMax = Math.max(memMax, n.doubleValue());
                }
                if (r.get("cpu_pct_max") instanceof Number n) {
                    anyCpu = true;
                    cpuMax = Math.max(cpuMax, n.doubleValue());
                }
            }
            for (Finding f : w.findings()) {
                byRule.merge(f.ruleId(), 1, Integer::sum);
            }
        }
        double ratio = windowMs == 0 ? 0 : Math.min(1.0, observed / (double) windowMs);
        boolean complete = incomplete == 0 && ratio >= 0.9;
        Map<String, Object> meas = new LinkedHashMap<>();
        meas.put("windows", windows.size());
        meas.put("partial_windows", partial);
        meas.put("events", events);
        meas.put("apps", apps);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("samples", samples);
        res.put("high_mem_samples", highMem);
        if (anyMem) {
            res.put("mem_used_pct_max", memMax);
        }
        if (anyCpu) {
            res.put("cpu_pct_max", cpuMax);
        }
        meas.put("resources", res);
        meas.put("blocker_ms", blocker);
        meas.put("dropped_events", dropped);
        meas.put("windows_with_findings_by_rule", byRule);
        Map<String, Object> cov = new LinkedHashMap<>();
        cov.put("window_ms", windowMs);
        cov.put("observed_ms", observed);
        cov.put("ratio", Math.round(ratio * 1000) / 1000.0);
        cov.put("complete", complete);
        cov.put("gap_ms", gap);
        cov.put("incomplete_windows", incomplete);
        cov.put("dropped_events", dropped);
        List<Finding> findings = Rules.sessionFindings(sessionId, start, end, ratio, complete, windows.size(), cov);
        return new WindowRecord(WindowRecord.stableId(sessionId, "session-summary"), sessionId, "session",
                start, end, false, "session summary", meas, cov, findings);
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }
}
