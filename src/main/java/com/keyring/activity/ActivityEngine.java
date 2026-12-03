package com.keyring.activity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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
 *       {@code 2.5 x sampleMs}; any longer gap, such as a suspend, is NOT attributed to anything: it stays
 *       unobserved.</li>
 *   <li>OK reading: the span is IDLE if the idle counter has reached the threshold, otherwise ACTIVE.
 *       Time counts as idle only once the threshold is crossed; quieter time before that is active. This is
 *       a convention, not a measure of effort.</li>
 *   <li>Input was detected in an OK span when the idle counter is smaller than the span (it was reset inside
 *       it). {@code inputMs} is the observed time in which input was detected; no event is counted.</li>
 *   <li>Any other state (unsupported, denied, failed) makes the span UNKNOWN: never idle.</li>
 * </ul>
 */
public final class ActivityEngine {
    private static final long SLACK_MS = 250;

    private final String sessionId;
    private final long intervalStartMs;
    private final long windowMs;
    private final long thresholdMs;
    private final long sampleMs;
    private final String source;
    private final String intervalKey;

    private static final class Acc {
        long active;
        long idle;
        long unknown;
        long input;
        final Set<String> states = new LinkedHashSet<>();
    }

    private final TreeMap<Long, Acc> open = new TreeMap<>();
    private long lastMonoMs = Long.MIN_VALUE;
    private long lastWallMs;
    private long finalizedUpTo; // windows starting before this are final
    private boolean closed;

    public ActivityEngine(String sessionId, long intervalStartMs, long windowMs, long thresholdMs,
                          long sampleMs, String source) {
        this.sessionId = sessionId;
        this.intervalStartMs = intervalStartMs;
        this.windowMs = windowMs;
        this.thresholdMs = thresholdMs;
        this.sampleMs = sampleMs;
        this.source = source;
        this.intervalKey = Long.toString(intervalStartMs);
        this.lastWallMs = intervalStartMs;
        this.finalizedUpTo = floor(intervalStartMs);
    }

    private long floor(long t) {
        return Math.floorDiv(t, windowMs) * windowMs;
    }

    /** Folds in one reading taken at {@code wallMs}/{@code monoMs}. Ignored after close. */
    public synchronized void sample(long wallMs, long monoMs, IdleSource.Reading r) {
        if (closed) {
            return;
        }
        long elapsed = lastMonoMs == Long.MIN_VALUE ? Math.min(wallMs - lastWallMs, (long) (2.5 * sampleMs))
                : monoMs - lastMonoMs;
        lastMonoMs = monoMs;
        long span = Math.max(0, Math.min(elapsed, (long) (2.5 * sampleMs)));
        long spanStart = Math.max(intervalStartMs, wallMs - span);
        lastWallMs = wallMs;
        if (span == 0 || wallMs <= spanStart) {
            return;
        }
        boolean ok = r.state() == IdleSource.State.OK;
        boolean idle = ok && r.idleMs() >= thresholdMs;
        boolean input = ok && !idle && r.idleMs() < span + SLACK_MS;
        // Split the span across the wall-minute windows it overlaps.
        for (long w = floor(spanStart); w < wallMs; w += windowMs) {
            long from = Math.max(spanStart, w);
            long to = Math.min(wallMs, w + windowMs);
            if (to <= from || w < finalizedUpTo) {
                continue;
            }
            Acc a = open.computeIfAbsent(w, k -> new Acc());
            long d = to - from;
            if (!ok) {
                a.unknown += d;
            } else if (idle) {
                a.idle += d;
            } else {
                a.active += d;
                if (input) {
                    a.input += d;
                }
            }
            a.states.add(r.state().name().toLowerCase());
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
            long start = Math.max(w, intervalStartMs);
            // The window may also have begun mid-minute (the interval started inside it).
            out.add(build(start, end, open.remove(w), true, reason));
        }
        closed = true;
        return out;
    }

    private ActivityWindow build(long start, long end, Acc a, boolean partial, String reason) {
        long s = Math.max(start, intervalStartMs);
        if (a == null) {
            a = new Acc();
        }
        boolean startedMidWindow = s > start;
        long len = end - s;
        long observed = a.active + a.idle;
        String level = level(a.input, observed, len);
        String state = a.states.isEmpty() ? "none" : a.states.size() == 1 ? a.states.iterator().next() : "mixed";
        String id = UUID.nameUUIDFromBytes((sessionId + "|activity|" + intervalKey + "|" + s)
                .getBytes(StandardCharsets.UTF_8)).toString();
        return new ActivityWindow(id, sessionId, s, end, partial || startedMidWindow,
                partial ? reason : startedMidWindow ? "started mid-minute" : null,
                a.active, a.idle, a.unknown, a.input, level, state, source, thresholdMs, sampleMs,
                ActivityWindow.VERSION);
    }

    /**
     * Coarse level of input presence: the share of OBSERVED time with input. Null (unknown) when less than
     * half of the window was observed: a level from a sliver of data would mislead.
     */
    static String level(long inputMs, long observedMs, long lengthMs) {
        if (lengthMs <= 0 || observedMs * 2 < lengthMs) {
            return null;
        }
        double f = (double) inputMs / observedMs;
        if (inputMs == 0) {
            return "none";
        }
        return f < 0.25 ? "low" : f < 0.75 ? "moderate" : "high";
    }
}
