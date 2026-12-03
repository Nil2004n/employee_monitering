package com.keyring.activity;

import com.keyring.agent.Session;
import com.keyring.agent.SessionEvent;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The activity-based rating, computed on the device from already-stored activity windows. Pure logic.
 *
 * <pre>
 *   rating = 100 x productive / (productive + neutral + unproductive)
 * </pre>
 * over OBSERVED, CATEGORIZED time with input below the idle threshold. Idle, unknown, unobserved, break and
 * uncategorized time are never in the denominator. An explicit DOMAIN rule beats the browser-app rule for the
 * same interval (domain detail refines browser time; it adds none). The result is "insufficient data", never a
 * number, when there is no denominator, less than 80 % of eligible running time was fully observed, or less than
 * 80 % of observed active time is categorized by the policy. The 80 % defaults are MVP choices, not validated
 * performance thresholds.
 *
 * <p>It is an activity-based rating of how device time was categorized. It is not output, performance or a
 * recommendation, and it is device-reported and editable by the owner, not tamper-proof.
 */
public final class RatingEngine {
    private RatingEngine() {}

    public static final String FORMULA_VERSION = "activity-rating/1";
    public static final String LABEL = "activity-based rating";
    public static final double MIN_OBSERVATION = 0.80;
    public static final double MIN_POLICY = 0.80;

    public record Rating(String id, String sessionId, String formulaVersion, String policyVersion,
                         String policySource, String role, String status, Double rating, String reason,
                         long productiveMs, long neutralMs, long unproductiveMs, long uncategorizedMs, long idleMs,
                         long uncoveredMs, long eligibleRunningMs, long observedMs, Double observationCoverage,
                         Double policyCoverage, double minObservation, double minPolicy, long computedAtMs) {
        public boolean rated() {
            return "rated".equals(status);
        }

        public long denominatorMs() {
            return productiveMs + neutralMs + unproductiveMs;
        }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("sessionId", sessionId);
            m.put("label", LABEL);
            m.put("formulaVersion", formulaVersion);
            m.put("policyVersion", policyVersion);
            m.put("policySource", policySource);
            m.put("role", role);
            m.put("status", status);
            m.put("rating", rating);
            m.put("reason", reason);
            m.put("productiveMs", productiveMs);
            m.put("neutralMs", neutralMs);
            m.put("unproductiveMs", unproductiveMs);
            m.put("uncategorizedMs", uncategorizedMs);
            m.put("idleMs", idleMs);
            m.put("uncoveredMs", uncoveredMs);
            m.put("eligibleRunningMs", eligibleRunningMs);
            m.put("observedMs", observedMs);
            m.put("observationCoverage", observationCoverage);
            m.put("policyCoverage", policyCoverage);
            m.put("minObservation", minObservation);
            m.put("minPolicy", minPolicy);
            m.put("computedAt", computedAtMs);
            return JsonOut.write(m);
        }

        public static Rating fromJson(String json) throws IOException {
            JsonIn r = JsonIn.parse(json);
            return new Rating(r.required("id"), r.required("sessionId"), r.required("formulaVersion"),
                    r.required("policyVersion"), r.required("policySource"), r.required("role"), r.required("status"),
                    r.optDouble("rating"), r.str("reason"), r.requiredLong("productiveMs"), r.requiredLong("neutralMs"),
                    r.requiredLong("unproductiveMs"), r.requiredLong("uncategorizedMs"), r.requiredLong("idleMs"),
                    r.requiredLong("uncoveredMs"), r.requiredLong("eligibleRunningMs"), r.requiredLong("observedMs"),
                    r.optDouble("observationCoverage"), r.optDouble("policyCoverage"), r.optDouble("minObservation") == null
                    ? MIN_OBSERVATION : r.optDouble("minObservation"), r.optDouble("minPolicy") == null ? MIN_POLICY
                    : r.optDouble("minPolicy"), r.requiredLong("computedAt"));
        }

        /** One line for status displays. */
        public String summary() {
            return LABEL + ": " + (rated() ? String.format("%.0f / 100", rating) : "insufficient data")
                    + " (observation " + pct(observationCoverage) + ", policy coverage " + pct(policyCoverage)
                    + ", policy " + policyVersion + ")";
        }

        /** Plain-language display: the rating (or "insufficient data") with its breakdown and both coverages. */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(LABEL).append(": ").append(rated() ? String.format("%.0f / 100", rating) : "insufficient data");
            if (!rated() && reason != null) {
                sb.append(" (").append(reason).append(")");
            }
            sb.append("\n  productive ").append(sec(productiveMs)).append(", neutral ").append(sec(neutralMs))
                    .append(", unproductive ").append(sec(unproductiveMs)).append(" (the denominator: ")
                    .append(sec(denominatorMs())).append(")")
                    .append("\n  not in the denominator: uncategorized ").append(sec(uncategorizedMs)).append(", idle ")
                    .append(sec(idleMs)).append(", unknown or not observed ").append(sec(uncoveredMs))
                    .append(" (breaks are not part of running time)")
                    .append("\n  observation coverage ").append(pct(observationCoverage)).append(" of eligible running time (minimum ")
                    .append(pct(minObservation)).append("), policy coverage ").append(pct(policyCoverage))
                    .append(" of observed active time (minimum ").append(pct(minPolicy)).append(")")
                    .append("\n  formula ").append(formulaVersion).append(", policy ").append(policyVersion).append(" (")
                    .append(policySource).append("), role ").append(role)
                    .append("\n  device-reported and editable; not output, not performance, not tamper-proof");
            return sb.toString();
        }

        private static String sec(long ms) {
            return Math.round(ms / 1000.0) + " s";
        }

        private static String pct(Double d) {
            return d == null ? "n/a" : Math.round(d * 1000) / 10.0 + "%";
        }
    }

    /** Eligible RUNNING time of a closed session in ms: clock-in to clock-out minus breaks. */
    public static long runningMs(Session s) {
        long total = 0;
        Long runningSince = null;
        for (SessionEvent e : s.events()) {
            switch (e.type()) {
                case "CLOCK_IN", "RESUME" -> {
                    if (runningSince == null) {
                        runningSince = e.atEpochMilli();
                    }
                }
                case "BREAK_START", "CLOCK_OUT" -> {
                    if (runningSince != null) {
                        total += Math.max(0, e.atEpochMilli() - runningSince);
                        runningSince = null;
                    }
                }
                default -> { }
            }
        }
        return total;
    }

    /** @param eligibleRunningMs time the session was RUNNING (see {@link #runningMs}) */
    public static Rating compute(String sessionId, List<ActivityWindow> windows, long eligibleRunningMs,
                                 RatingPolicy policy, String role, long nowMs) {
        long[] bucket = new long[4]; // productive, neutral, unproductive, uncategorized
        long idle = 0;
        long observed = 0;
        for (ActivityWindow w : windows) {
            if (!w.idleEnabled() || !w.appsEnabled()) {
                continue; // a window without both signals cannot be rated: it counts as not observed
            }
            observed += w.fullyObservedMs();
            idle += w.idleMs();
            long[] b = categorize(w, policy, role);
            for (int i = 0; i < 4; i++) {
                bucket[i] += b[i];
            }
        }
        long den = bucket[0] + bucket[1] + bucket[2];
        long active = den + bucket[3];
        // Displayed coverages are doubles; the DECISION uses exact integer milliseconds (80% == x * 5 >= y * 4), which
        // the database repeats on the stored integers, so rounding can never move a result across the threshold.
        Double obsCov = eligibleRunningMs > 0 ? Math.min(1.0, (double) observed / eligibleRunningMs) : null;
        Double polCov = active > 0 ? (double) den / active : null;
        boolean obsOk = eligibleRunningMs > 0 && observed * 5 >= eligibleRunningMs * 4;
        boolean polOk = active > 0 && den * 5 >= active * 4;
        StringBuilder why = new StringBuilder();
        if (den == 0) {
            why.append("no categorized, observed active time");
        }
        if (!obsOk) {
            why.append(why.length() == 0 ? "" : "; ").append("less than ").append((int) (MIN_OBSERVATION * 100))
                    .append("% of eligible running time was observed with both signals");
        }
        if (!polOk) {
            why.append(why.length() == 0 ? "" : "; ").append("less than ").append((int) (MIN_POLICY * 100))
                    .append("% of observed active time is categorized by the policy");
        }
        boolean rated = why.length() == 0;
        String id = java.util.UUID.nameUUIDFromBytes((sessionId + "|rating|" + FORMULA_VERSION)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new Rating(id, sessionId, FORMULA_VERSION, policy.version(), policy.source(), role,
                rated ? "rated" : "insufficient", rated ? 100.0 * bucket[0] / den : null, rated ? null : why.toString(),
                bucket[0], bucket[1], bucket[2], bucket[3], idle, Math.max(0, eligibleRunningMs - observed),
                eligibleRunningMs, observed, obsCov, polCov, MIN_OBSERVATION, MIN_POLICY, nowMs);
    }

    /** Active (below-threshold) time of one window split into productive, neutral, unproductive, uncategorized. */
    static long[] categorize(ActivityWindow w, RatingPolicy policy, String role) {
        long[] b = new long[4];
        Map<String, Long> remaining = new LinkedHashMap<>(); // per browser app: active time still on its app rule
        for (Map.Entry<String, long[]> e : w.apps().entrySet()) {
            RatingPolicy.Category c = e.getKey().equals(ActivityWindow.OTHER) ? null : policy.app(e.getKey(), role);
            b[idx(c)] += e.getValue()[0];
            if (w.browserApps().contains(e.getKey())) {
                remaining.put(e.getKey(), e.getValue()[0]);
            }
        }
        for (Map.Entry<String, long[]> e : w.domains().entrySet()) {
            RatingPolicy.Category dc = e.getKey().equals(ActivityWindow.OTHER) ? null : policy.domain(e.getKey(), role);
            long move = e.getValue()[0];
            if (dc == null || move <= 0) {
                continue; // no explicit domain rule: the time stays with the browser-app rule
            }
            for (Map.Entry<String, Long> br : remaining.entrySet()) {
                if (move <= 0) {
                    break;
                }
                long take = Math.min(move, br.getValue());
                if (take <= 0) {
                    continue;
                }
                RatingPolicy.Category bc = br.getKey().equals(ActivityWindow.OTHER) ? null : policy.app(br.getKey(), role);
                b[idx(bc)] -= take;
                b[idx(dc)] += take; // an explicit domain rule takes precedence for the same interval
                br.setValue(br.getValue() - take);
                move -= take;
            }
        }
        return b;
    }

    private static int idx(RatingPolicy.Category c) {
        return c == null ? 3 : c.ordinal();
    }
}
