package com.keyring.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The rule set, version {@link WindowRecord#VERSION}. Every rule is a fixed,
 * readable condition over counts and measurements; nothing is learned and
 * nothing is scored. A rule states what was observed, how complete the input
 * was, and what the observation cannot show.
 *
 * <p>Deliberately absent: any productivity score or ranking, any inference of
 * low productivity from low CPU, of inactivity from missing logs, of intent
 * from connectivity loss, or of task completion from uptime.
 */
final class Rules {
    private Rules() {}

    static final String GENERIC_LIMIT = "Derived from device logs and measurements only; it does not "
            + "measure the employee's work or output.";

    @SuppressWarnings("unchecked")
    static List<Finding> evaluate(String sessionId, long intervalStart, long start, long end,
                                  Map<String, Object> meas, Map<String, Object> cov,
                                  List<LogEvent> recent, AnalysisOptions o) {
        List<Finding> out = new ArrayList<>();
        Map<String, Integer> counts = (Map<String, Integer>) meas.get("events");
        Map<String, Map<String, Integer>> apps = (Map<String, Map<String, Integer>>) meas.get("apps");
        Map<String, Object> res = (Map<String, Object>) meas.get("resources");
        double ratio = ((Number) cov.get("ratio")).doubleValue();
        boolean complete = Boolean.TRUE.equals(cov.get("complete"));
        String quality = quality(ratio, complete);
        Builder b = new Builder(sessionId, intervalStart, start, end, cov, quality);

        // ---- crashes and restarts (repeat patterns over a rolling 10 minutes) ----
        for (String who : identifiers(counts, apps, LogEvent.Cat.APP_CRASH)) {
            int inWindow = who == null ? counts.getOrDefault(LogEvent.Cat.APP_CRASH, 0)
                    : apps.get(who).getOrDefault(LogEvent.Cat.APP_CRASH, 0);
            int rolling = rolling(recent, LogEvent.Cat.APP_CRASH, who);
            int threshold = who == null ? 3 : 2;
            if (inWindow >= 1 && rolling >= threshold) {
                out.add(b.obs("LOG-CRASH-REPEAT", "device_efficiency", "warning", who,
                        ev("crashes_in_window", inWindow, "crashes_in_last_10_min", rolling),
                        "Repeated application crashes were observed" + of(who) + ": " + inWindow
                                + " in this window, " + rolling + " in the last 10 minutes.",
                        "Shows that crashes were logged, not their cause or what the employee was doing. "
                                + GENERIC_LIMIT));
            }
        }
        for (String who : identifiers(counts, apps, LogEvent.Cat.SERVICE_RESTART)) {
            int inWindow = who == null ? counts.getOrDefault(LogEvent.Cat.SERVICE_RESTART, 0)
                    : apps.get(who).getOrDefault(LogEvent.Cat.SERVICE_RESTART, 0);
            int rolling = rolling(recent, LogEvent.Cat.SERVICE_RESTART, who);
            if (inWindow >= 1 && rolling >= 3) {
                out.add(b.obs("LOG-RESTART-LOOP", "device_efficiency", "warning", who,
                        ev("restarts_in_window", inWindow, "restarts_in_last_10_min", rolling),
                        "A service was restarted repeatedly" + of(who) + ": " + rolling
                                + " automatic restarts in the last 10 minutes.",
                        "Restarts can be normal for some services. " + GENERIC_LIMIT));
            }
        }
        if (apps != null) {
            for (Map.Entry<String, Map<String, Integer>> a : apps.entrySet()) {
                int errors = a.getValue().getOrDefault(LogEvent.Cat.APP_ERROR, 0);
                if (errors >= 5) {
                    out.add(b.obs("LOG-APP-ERROR-BURST", "device_efficiency", "notice", a.getKey(),
                            ev("error_entries_in_window", errors),
                            errors + " error-level log entries were recorded for an approved application ("
                                    + a.getKey() + ") in this window.",
                            "Counts entries only; their content is not read or kept. " + GENERIC_LIMIT));
                }
            }
        }

        // ---- resource pressure, and its coincidence with errors ----
        int oom = counts.getOrDefault(LogEvent.Cat.RESOURCE_PRESSURE, 0);
        int consec = res.get("max_consecutive_high_mem_samples") instanceof Number n ? n.intValue() : 0;
        boolean pressure = oom >= 1 || consec >= o.memPressureSamples();
        if (pressure) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("resource_pressure_events", oom);
            e.put("max_consecutive_high_memory_samples", consec);
            e.put("memory_used_pct_max", res.get("mem_used_pct_max"));
            e.put("high_memory_threshold_pct", o.memPressurePct());
            out.add(b.obs("LOG-RESOURCE-PRESSURE", "device_efficiency", oom >= 1 ? "warning" : "notice", null, e,
                    oom >= 1 ? "The system logged " + oom + " out-of-memory or memory-pressure event(s) in this window."
                            : "Memory use stayed at or above " + (int) o.memPressurePct() + "% for "
                            + consec + " consecutive measurements.",
                    "High memory use can be normal for some work. " + GENERIC_LIMIT));
            int troubles = counts.getOrDefault(LogEvent.Cat.APP_CRASH, 0) + counts.getOrDefault(LogEvent.Cat.APP_ERROR, 0);
            if (troubles >= 1) {
                out.add(b.interp("LOG-PRESSURE-WITH-ERRORS", "device_efficiency", "notice",
                        ev("application_crashes", counts.getOrDefault(LogEvent.Cat.APP_CRASH, 0),
                                "application_error_entries", counts.getOrDefault(LogEvent.Cat.APP_ERROR, 0),
                                "resource_pressure_events", oom),
                        "High memory pressure coincided with application errors in this window.",
                        "Coincidence in time is not proof that one caused the other. " + GENERIC_LIMIT));
            }
        }

        // ---- connectivity and suspend ----
        int lost = counts.getOrDefault(LogEvent.Cat.CONNECTIVITY_LOSS, 0);
        long blockerMs = ((Number) meas.get("blocker_ms")).longValue();
        if (lost >= 1 || blockerMs > 0) {
            out.add(b.obs("LOG-CONNECTIVITY-INTERRUPTION", "work_pattern", "notice", null,
                    ev("loss_events", lost, "restored_events", counts.getOrDefault(LogEvent.Cat.CONNECTIVITY_RESTORED, 0),
                            "interruption_ms", blockerMs, "interruption_open", meas.get("blocker_open")),
                    "A network connectivity interruption was observed in this window"
                            + (blockerMs > 0 ? ", covering " + (blockerMs / 1000) + " s of it (overlapping intervals are counted once)." : "."),
                    "Reflects the device's network state. It does not show the employee's choices, and lost "
                            + "connectivity is not lost work. " + GENERIC_LIMIT));
        }
        int slept = counts.getOrDefault(LogEvent.Cat.SYSTEM_SLEEP, 0);
        if (slept >= 1) {
            out.add(b.obs("LOG-SYSTEM-SUSPEND", "work_pattern", "info", null,
                    ev("suspend_events", slept, "resume_events", counts.getOrDefault(LogEvent.Cat.SYSTEM_RESUME, 0)),
                    "The system suspended during this window; monitoring was not possible while it slept.",
                    "A suspend during a work session is not evidence of inactivity or of its cause."));
        }

        // ---- monitoring quality ----
        if (!complete) {
            out.add(b.quality("LOG-COVERAGE-INCOMPLETE", "notice",
                    ev("coverage_ratio", ratio, "gap_ms", cov.get("gap_ms")),
                    "Monitoring coverage was incomplete for this window (" + Math.round(ratio * 100) + "% observed).",
                    "Events that happened while monitoring was not observing are unknown. Missing events must "
                            + "not be read as 'nothing happened'."));
        }
        Map<String, Object> sources = (Map<String, Object>) cov.get("sources");
        List<String> bad = new ArrayList<>();
        sources.forEach((id, s) -> {
            if (!"OK".equals(((Map<String, Object>) s).get("state"))) {
                bad.add(id + "=" + ((Map<String, Object>) s).get("state"));
            }
        });
        if (!bad.isEmpty()) {
            out.add(b.quality("LOG-SOURCE-UNAVAILABLE", "warning", ev("sources", String.join(", ", bad)),
                    "A log source was unavailable or limited: " + String.join(", ", bad)
                            + ". Missing events here do not mean nothing happened.",
                    "Reported so that an unavailable source is never mistaken for zero errors."));
        }
        long dropped = ((Number) meas.get("dropped_events")).longValue();
        if (dropped > 0) {
            out.add(b.quality("LOG-DROPPED-EVENTS", "notice", ev("dropped_events", dropped),
                    dropped + " event(s) were dropped by local limits in this window.",
                    "Counts and findings for this window may be understated."));
        }
        return out;
    }

    /** Session-level statements. Output-based efficiency is never inferred from device logs. */
    static List<Finding> sessionFindings(String sessionId, long start, long end, double ratio,
                                         boolean complete, long windows, Map<String, Object> cov) {
        Builder b = new Builder(sessionId, 0, start, end, cov, quality(ratio, complete));
        List<Finding> out = new ArrayList<>();
        out.add(b.sessionFinding("LOG-OUTPUT-NOT-AVAILABLE", "interpretation", "output", "info",
                ev("analysed_windows", windows),
                "Insufficient evidence to assess task efficiency: no task or project output data is available "
                        + "to this analysis.",
                "System logs alone cannot show productivity, quality or task completion. No productivity score "
                        + "or ranking is produced."));
        if (!complete) {
            out.add(b.sessionFinding("LOG-COVERAGE-SESSION", "observation", "monitoring_quality", "notice",
                    ev("coverage_ratio", ratio, "analysed_windows", windows),
                    "Monitoring coverage was incomplete for this session (" + Math.round(ratio * 100) + "% observed).",
                    "Events outside the observed time are unknown."));
        }
        return out;
    }

    /** Rule-based evidence quality: how much of the time the input was actually observed. */
    static String quality(double ratio, boolean complete) {
        if (ratio >= 0.9 && complete) {
            return "sufficient";
        }
        return ratio >= 0.5 ? "limited" : "insufficient";
    }

    private static String of(String who) {
        return who == null ? "" : " (" + who + ")";
    }

    private static Map<String, Object> ev(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static int rolling(List<LogEvent> recent, String category, String who) {
        int n = 0;
        for (LogEvent e : recent) {
            if (e.category().equals(category) && java.util.Objects.equals(e.identifier(), who)) {
                n++;
            }
        }
        return n;
    }

    /** Approved identifiers with this category in the window, plus null when unattributed ones exist. */
    private static List<String> identifiers(Map<String, Integer> counts, Map<String, Map<String, Integer>> apps,
                                            String category) {
        TreeSet<String> named = new TreeSet<>();
        int attributed = 0;
        if (apps != null) {
            for (Map.Entry<String, Map<String, Integer>> a : apps.entrySet()) {
                int n = a.getValue().getOrDefault(category, 0);
                if (n > 0) {
                    named.add(a.getKey());
                    attributed += n;
                }
            }
        }
        List<String> out = new ArrayList<>(named);
        if (counts.getOrDefault(category, 0) > attributed) {
            out.add(null);
        }
        return out;
    }

    private static final class Builder {
        final String session;
        final long interval, start, end;
        final Map<String, Object> cov;
        final String quality;

        Builder(String session, long interval, long start, long end, Map<String, Object> cov, String quality) {
            this.session = session;
            this.interval = interval;
            this.start = start;
            this.end = end;
            this.cov = coverageSummary(cov);
            this.quality = quality;
        }

        Finding obs(String rule, String dim, String sev, String who, Map<String, Object> ev, String text, String lim) {
            return make(rule, "observation", dim, sev, who, ev, text, lim);
        }

        Finding interp(String rule, String dim, String sev, Map<String, Object> ev, String text, String lim) {
            return make(rule, "interpretation", dim, sev, null, ev, text, lim);
        }

        Finding quality(String rule, String sev, Map<String, Object> ev, String text, String lim) {
            return make(rule, "observation", "monitoring_quality", sev, null, ev, text, lim);
        }

        Finding sessionFinding(String rule, String kind, String dim, String sev, Map<String, Object> ev,
                               String text, String lim) {
            return make(rule, kind, dim, sev, null, ev, text, lim);
        }

        private Finding make(String rule, String kind, String dim, String sev, String who, Map<String, Object> ev,
                             String text, String lim) {
            String id = WindowRecord.stableId(session, Long.toString(interval), Long.toString(start), rule,
                    who == null ? "" : who);
            return new Finding(id, rule, kind, dim, sev, WindowRecord.VERSION, who, start, end, quality, ev, cov, text, lim);
        }

        /** Input coverage carried on every finding, without per-source detail. */
        private static Map<String, Object> coverageSummary(Map<String, Object> c) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ratio", c.get("ratio"));
            m.put("complete", c.get("complete"));
            m.put("observed_ms", c.get("observed_ms"));
            m.put("window_ms", c.get("window_ms"));
            return m;
        }
    }
}
