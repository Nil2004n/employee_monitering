package com.keyring.activity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Pure, deterministic accumulator for one uninterrupted RUNNING interval of one session: it never reads a
 * clock, a file or the network. The caller supplies wall time (to place time in windows) and monotonic time
 * (for exact elapsed durations).
 *
 * <p>Semantics, stated once:
 * <ul>
 *   <li>A reading covers the time since the previous reading (or the interval start), at most
 *       {@code 2.5 x sampleMs}. Anything longer, such as a suspend, is NOT attributed to anything: it stays
 *       unknown (unobserved). A reading is never extended over a gap.</li>
 *   <li>Idle: a reading with the idle counter at or above the threshold is IDLE, otherwise BELOW-THRESHOLD (input
 *       occurred within the threshold). Quiet time before the threshold counts as below-threshold; this is a
 *       convention, not a measure of effort or of how much input occurred.</li>
 *   <li>Idle source unsupported, denied or failed: the span is UNKNOWN, never idle.</li>
 *   <li>Apps: the foreground application id is attributed to the same span, split by that span's idle
 *       class. An unreadable foreground app is app-unknown time.</li>
 *   <li>The engine runs only inside RUNNING intervals; breaks are never fed to it, so a break is not idle.</li>
 * </ul>
 */
public final class ActivityEngine {
    static final int MAX_APPS_PER_WINDOW = 20;

    private final String sessionId;
    private final long intervalStartMs;
    private final long windowMs;
    private final long thresholdMs;
    private final long sampleMs;
    private final String idleName;
    private final String appName;
    private final boolean idleEnabled;
    private final boolean appsEnabled;
    private final boolean domainsEnabled;
    private final String intervalKey;

    private static final class Acc {
        long active;
        long idle;
        long unknown;
        long appUnknown;
        long rateable;
        long domainUnavailable;
        final Set<String> browsers = new java.util.TreeSet<>();
        final Map<String, long[]> domains = new TreeMap<>();
        final Map<String, long[]> apps = new TreeMap<>();
        final Set<String> idleStates = new LinkedHashSet<>();
        final Set<String> appStates = new LinkedHashSet<>();
    }

    private final java.util.TreeMap<Long, Acc> open = new java.util.TreeMap<>();
    private long lastMonoMs = Long.MIN_VALUE;
    private long lastWallMs;
    private long finalizedUpTo;
    private boolean closed;

    /**
     * The browser-domain detail of one span: not applicable (the foreground is not a browser, or domains are
     * off), unavailable (a browser is foreground but no fresh, usable domain), or a domain id (already mapped
     * to the allow-list or {@code OTHER}).
     */
    public record Domain(boolean applicable, String id) {
        public static final Domain NOT_APPLICABLE = new Domain(false, null);
        public static final Domain UNAVAILABLE = new Domain(true, null);

        public static Domain of(String id) {
            return new Domain(true, id);
        }
    }

    public ActivityEngine(String sessionId, long intervalStartMs, long windowMs, long thresholdMs, long sampleMs,
                          String idleName, String appName, boolean idleEnabled, boolean appsEnabled) {
        this(sessionId, intervalStartMs, windowMs, thresholdMs, sampleMs, idleName, appName, idleEnabled,
                appsEnabled, false);
    }

    public ActivityEngine(String sessionId, long intervalStartMs, long windowMs, long thresholdMs, long sampleMs,
                          String idleName, String appName, boolean idleEnabled, boolean appsEnabled,
                          boolean domainsEnabled) {
        this.domainsEnabled = domainsEnabled && appsEnabled;
        this.sessionId = sessionId;
        this.intervalStartMs = intervalStartMs;
        this.windowMs = windowMs;
        this.thresholdMs = thresholdMs;
        this.sampleMs = sampleMs;
        this.idleName = idleName;
        this.appName = appName;
        this.idleEnabled = idleEnabled;
        this.appsEnabled = appsEnabled;
        this.intervalKey = Long.toString(intervalStartMs);
        this.lastWallMs = intervalStartMs;
        this.finalizedUpTo = floor(intervalStartMs);
    }

    private long floor(long t) {
        return Math.floorDiv(t, windowMs) * windowMs;
    }

    /**
     * Folds in one set of readings taken at {@code wallMs}/{@code monoMs}. {@code idle} is null when idle
     * monitoring is off, {@code app} null when app monitoring is off; {@code app}'s id is already normalized
     * and mapped (allow-list or OTHER). Ignored after close.
     */
    public synchronized void sample(long wallMs, long monoMs, IdleSource.Reading idle, AppSource.Reading app) {
        sample(wallMs, monoMs, idle, app, Domain.NOT_APPLICABLE);
    }

    /**
     * As above, with the browser-domain detail of the same span. Domain detail only ever refines the
     * foreground-app time of that span; it adds no time of its own.
     */
    public synchronized void sample(long wallMs, long monoMs, IdleSource.Reading idle, AppSource.Reading app,
                                    Domain domain) {
        if (closed) {
            return;
        }
        long cap = (long) (2.5 * sampleMs);
        long elapsed = lastMonoMs == Long.MIN_VALUE ? Math.min(wallMs - lastWallMs, cap) : monoMs - lastMonoMs;
        lastMonoMs = monoMs;
        long span = Math.max(0, Math.min(elapsed, cap));
        long spanStart = Math.max(intervalStartMs, wallMs - span);
        lastWallMs = wallMs;
        if (span == 0 || wallMs <= spanStart) {
            return;
        }
        boolean idleOk = idle != null && idle.state() == IdleSource.State.OK;
        boolean isIdle = idleOk && idle.idleMs() >= thresholdMs;
        boolean appOk = app != null && app.state() == IdleSource.State.OK;
        for (long w = floor(spanStart); w < wallMs; w += windowMs) {
            long from = Math.max(spanStart, w);
            long to = Math.min(wallMs, w + windowMs);
            if (to <= from || w < finalizedUpTo) {
                continue;
            }
            Acc a = open.computeIfAbsent(w, k -> new Acc());
            long d = to - from;
            if (idle != null) {
                if (!idleOk) {
                    a.unknown += d;
                } else if (isIdle) {
                    a.idle += d;
                } else {
                    a.active += d;
                }
                a.idleStates.add(idle.state().name().toLowerCase());
            }
            if (app != null) {
                if (appOk) {
                    int cls = idle == null || !idleOk ? 2 : isIdle ? 1 : 0;
                    String id = app.appId();
                    if (!a.apps.containsKey(id) && a.apps.size() >= MAX_APPS_PER_WINDOW) {
                        id = ActivityWindow.OTHER;
                    }
                    a.apps.computeIfAbsent(id, k -> new long[3])[cls] += d;
                } else {
                    a.appUnknown += d;
                }
                a.appStates.add(app.state().name().toLowerCase());
            }
            if (domainsEnabled && appOk && domain.applicable()) {
                a.browsers.add(app.appId());
                if (domain.id() == null) {
                    a.domainUnavailable += d;
                } else {
                    int cls = idle == null || !idleOk ? 2 : isIdle ? 1 : 0;
                    String id = domain.id();
                    if (!a.domains.containsKey(id) && a.domains.size() >= MAX_APPS_PER_WINDOW) {
                        id = ActivityWindow.OTHER;
                    }
                    a.domains.computeIfAbsent(id, k -> new long[3])[cls] += d;
                }
            }
            if ((idle == null || idleOk) && (app == null || appOk)) {
                a.rateable += d;
            }
        }
    }

    /** Windows that have fully ended by {@code nowMs}. */
    public synchronized List<ActivityWindow> finalizeEnded(long nowMs) {
        List<ActivityWindow> out = new ArrayList<>();
        long boundary = floor(nowMs);
        for (long w = finalizedUpTo; w < boundary; w += windowMs) {
            out.add(build(w, w + windowMs, open.remove(w), false, null));
        }
        finalizedUpTo = Math.max(finalizedUpTo, boundary);
        return out;
    }

    /** Ends the interval: closes every window in progress, the last one as a partial window. */
    public synchronized List<ActivityWindow> close(long endMs, String reason) {
        List<ActivityWindow> out = new ArrayList<>();
        if (closed) {
            return out;
        }
        long end = Math.max(endMs, intervalStartMs);
        out.addAll(finalizeEnded(end));
        long w = floor(end);
        if (end > Math.max(w, intervalStartMs) || open.containsKey(w)) {
            out.add(build(Math.max(w, intervalStartMs), end, open.remove(w), true, reason));
        }
        closed = true;
        return out;
    }

    private static String state(Set<String> states, boolean enabled) {
        return !enabled ? "off" : states.isEmpty() ? "none" : states.size() == 1 ? states.iterator().next() : "mixed";
    }

    private ActivityWindow build(long start, long end, Acc a, boolean partial, String reason) {
        long s = Math.max(start, intervalStartMs);
        if (a == null) {
            a = new Acc();
        }
        boolean startedMidWindow = s > start;
        String id = UUID.nameUUIDFromBytes((sessionId + "|activity|" + intervalKey + "|" + s)
                .getBytes(StandardCharsets.UTF_8)).toString();
        return new ActivityWindow(id, sessionId, s, end, partial || startedMidWindow,
                partial ? reason : startedMidWindow ? "started mid-minute" : null, idleEnabled, appsEnabled,
                a.active, a.idle, a.unknown, a.appUnknown, a.rateable, a.apps, domainsEnabled, a.domainUnavailable, a.domains, new ArrayList<>(a.browsers),
                state(a.idleStates, idleEnabled), idleEnabled ? idleName : "off",
                state(a.appStates, appsEnabled), appsEnabled ? appName : "off", thresholdMs, sampleMs,
                ActivityWindow.VERSION);
    }
}
