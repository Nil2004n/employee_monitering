package com.keyring.analysis;

import com.keyring.collect.TelemetrySample;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic, incremental analysis of one uninterrupted RUNNING interval of
 * one session. Pure logic: it never reads a clock, a file or the network, so
 * every behaviour is reproducible in tests. The caller supplies wall-clock
 * time (for correlating events) and monotonic time (for elapsed durations).
 *
 * <p>Windows are aligned to wall-clock multiples of the window length, except
 * that the first starts at the interval start and the last ends where the
 * interval ends. A window id is derived from (session, interval, window start),
 * so replaying input produces the same ids and an upsert overwrites instead of
 * adding.
 */
public final class AnalysisEngine {
    private final String sessionId;
    private final long intervalStart;
    private final AnalysisOptions o;
    private final Set<String> sourceIds;

    private final LinkedHashMap<String, Boolean> seen;
    private final ArrayDeque<LogEvent> recent = new ArrayDeque<>();
    private final Map<String, SourceHealth> health = new LinkedHashMap<>();
    private final Map<String, Long> sourceObservedMs = new LinkedHashMap<>();

    private Win cur;
    private long openLossStart = -1;
    private long lastTickWall;
    private long lastTickNanos;
    private long lastObservedWall;
    private long eventsProcessed;
    private long droppedTotal;
    private long lastEventAt;
    private final List<String> addedSinceMark = new ArrayList<>();

    public AnalysisEngine(String sessionId, long intervalStartMs, long startNanos, Set<String> sourceIds,
                          AnalysisOptions options) {
        this.sessionId = sessionId;
        this.intervalStart = intervalStartMs;
        this.o = options;
        this.sourceIds = Set.copyOf(sourceIds);
        this.lastTickWall = intervalStartMs;
        this.lastTickNanos = startNanos;
        this.lastObservedWall = intervalStartMs;
        this.seen = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) {
                return size() > options.dedupSize();
            }
        };
        for (String id : sourceIds) {
            health.put(id, SourceHealth.ok());
            sourceObservedMs.put(id, 0L);
        }
        this.cur = new Win(intervalStartMs, boundaryAfter(intervalStartMs));
    }

    // ---- input ----

    /**
     * One poll cycle's passage of time. Elapsed time uses the monotonic clock;
     * a larger wall-clock jump (suspend, clock change) is a coverage gap.
     */
    public void tick(long nowMs, long nowNanos, Map<String, SourceHealth> latest) {
        health.putAll(latest);
        long mono = Math.max(0, (nowNanos - lastTickNanos) / 1_000_000);
        long wall = nowMs - lastTickWall;
        long allowed = o.pollMs() * 3;
        long observed = Math.min(mono, allowed);
        long gap = mono - observed;
        if (wall - mono > 30_000) {
            gap += wall - mono;
            cur.gapReasons.add("system suspended or the clock changed");
        } else if (mono > allowed) {
            cur.gapReasons.add("analysis was delayed");
        }
        boolean allUsable = true;
        for (String id : sourceIds) {
            SourceHealth h = health.get(id);
            boolean usable = h != null && h.usable();
            allUsable &= usable;
            if (usable) {
                sourceObservedMs.merge(id, observed, Long::sum);
                cur.sourceObserved.merge(id, observed, Long::sum);
            }
        }
        if (allUsable) {
            cur.observedMs += observed;
            lastObservedWall = nowMs;
        } else {
            cur.gapMs += observed;
            cur.gapReasons.add("a log source was unavailable");
        }
        cur.gapMs += gap;
        cur.sourceStates.putAll(snapshotStates());
        lastTickWall = nowMs;
        lastTickNanos = nowNanos;
    }

    /** Folds a batch of events in. Duplicates (including replays) are ignored. */
    public void events(List<LogEvent> events, long nowMs) {
        for (LogEvent e : events) {
            if (seen.put(e.dedupId(), Boolean.TRUE) != null) {
                cur.duplicates++;
                continue;
            }
            addedSinceMark.add(e.dedupId());
            long at = e.atMs();
            if (at > nowMs + 5_000) {
                cur.skewEvents++;
                at = nowMs;
            }
            if (cur.totalEvents >= o.maxEventsPerWindow()) {
                cur.dropped++;
                droppedTotal++;
                continue;
            }
            if (at < cur.start) {
                cur.late++;
            }
            apply(e, at);
        }
    }

    private void apply(LogEvent e, long at) {
        eventsProcessed++;
        lastEventAt = Math.max(lastEventAt, at);
        cur.totalEvents++;
        cur.counts.merge(e.category(), 1, Integer::sum);
        if (e.identifier() != null) {
            Map<String, Integer> per = cur.apps.get(e.identifier());
            if (per == null && cur.apps.size() >= o.maxIdentifiers()) {
                cur.identifiersTruncated++;
            } else {
                if (per == null) {
                    per = new TreeMap<>();
                    cur.apps.put(e.identifier(), per);
                }
                per.merge(e.category(), 1, Integer::sum);
            }
        }
        if (LogEvent.Cat.CONNECTIVITY_LOSS.equals(e.category())) {
            if (openLossStart < 0) {
                openLossStart = at;
            }
        } else if (LogEvent.Cat.CONNECTIVITY_RESTORED.equals(e.category()) && openLossStart >= 0) {
            cur.closedLoss.add(new long[] {Math.max(openLossStart, cur.start), at});
            openLossStart = -1;
        }
        recent.addLast(new LogEvent(at, e.source(), e.category(), e.severity(), e.identifier(), e.value(), ""));
        while (recent.size() > 1024 || (!recent.isEmpty() && recent.peekFirst().atMs() < at - o.recentMs())) {
            recent.removeFirst();
        }
    }

    /** A telemetry measurement taken by the existing CPU/RAM collector. */
    public void sample(TelemetrySample s) {
        if (s.atEpochMilli() < cur.start) {
            return;
        }
        cur.samples++;
        if (s.cpuPct() != null) {
            cur.cpuN++;
            cur.cpuSum += s.cpuPct();
            cur.cpuMax = Math.max(cur.cpuMax, s.cpuPct());
        }
        if (s.memUsedBytes() != null && s.memTotalBytes() != null && s.memTotalBytes() > 0) {
            double pct = 100.0 * s.memUsedBytes() / s.memTotalBytes();
            cur.memN++;
            cur.memSum += pct;
            cur.memMax = Math.max(cur.memMax, pct);
            if (pct >= o.memPressurePct()) {
                cur.highMem++;
                cur.consecHigh++;
                cur.maxConsecHigh = Math.max(cur.maxConsecHigh, cur.consecHigh);
            } else {
                cur.consecHigh = 0;
            }
        }
    }

    /** Source-level facts from a poll that are not events. */
    public void polled(int filtered, int malformed, int oversize, int stale, boolean cursorReset, boolean shed) {
        cur.filtered += filtered;
        cur.malformed += malformed;
        cur.oversize += oversize;
        cur.stale += stale;
        if (cursorReset) {
            cur.cursorResets++;
            cur.gapReasons.add("a log position was reset to now");
        }
        if (shed) {
            cur.shed++;
            cur.gapReasons.add("an event storm was shed");
        }
    }

    // ---- windows ----

    /** Finalizes every window that has ended by {@code nowMs}. */
    public List<WindowRecord> advance(long nowMs) {
        List<WindowRecord> done = new ArrayList<>();
        while (cur.end <= nowMs) {
            done.add(render(cur, cur.end, false, "window complete"));
            long next = cur.end;
            if (nowMs - next > 5 * o.windowMs()) { // long stall: do not emit a run of empty windows
                next = (nowMs / o.windowMs()) * o.windowMs();
            }
            cur = new Win(next, boundaryAfter(next));
        }
        return done;
    }

    /** The window in progress, as if it ended now. For local indicators and crash snapshots. */
    public WindowRecord live(long nowMs, String reason) {
        long end = Math.min(Math.max(nowMs, cur.start), cur.end);
        return render(cur, end, true, reason);
    }

    /** Ends the interval: finalizes the window in progress as a partial window. */
    public WindowRecord close(long endMs, String reason) {
        long end = Math.min(Math.max(endMs, cur.start), cur.end);
        return render(cur, end, true, reason);
    }

    public long windowStart() {
        return cur.start;
    }

    private long boundaryAfter(long t) {
        return (t / o.windowMs() + 1) * o.windowMs();
    }

    // ---- rollback support: a batch is applied, then saved; if saving fails it is undone ----

    /** Opaque copy of the mutable state. */
    public Object mark() {
        addedSinceMark.clear();
        return new Mark(cur.copy(), new ArrayList<>(recent), openLossStart, lastTickWall, lastTickNanos,
                lastObservedWall, eventsProcessed, droppedTotal, lastEventAt, new LinkedHashMap<>(sourceObservedMs),
                new LinkedHashMap<>(health));
    }

    public void rollback(Object mark) {
        Mark m = (Mark) mark;
        cur = m.win;
        recent.clear();
        recent.addAll(m.recent);
        openLossStart = m.openLoss;
        lastTickWall = m.tickWall;
        lastTickNanos = m.tickNanos;
        lastObservedWall = m.observedWall;
        eventsProcessed = m.processed;
        droppedTotal = m.dropped;
        lastEventAt = m.lastEvent;
        sourceObservedMs.clear();
        sourceObservedMs.putAll(m.sourceObserved);
        health.clear();
        health.putAll(m.health);
        for (String k : addedSinceMark) {
            seen.remove(k); // the events will be read again and must count once
        }
        addedSinceMark.clear();
    }

    private record Mark(Win win, List<LogEvent> recent, long openLoss, long tickWall, long tickNanos,
                        long observedWall, long processed, long dropped, long lastEvent,
                        Map<String, Long> sourceObserved, Map<String, SourceHealth> health) {}

    // ---- read-only status ----

    public long eventsProcessed() {
        return eventsProcessed;
    }

    public long dropped() {
        return droppedTotal;
    }

    public long lastEventAt() {
        return lastEventAt;
    }

    public long lastObservedAt() {
        return lastObservedWall;
    }

    public long intervalStart() {
        return intervalStart;
    }

    private Map<String, String> snapshotStates() {
        Map<String, String> s = new LinkedHashMap<>();
        health.forEach((k, v) -> s.put(k, v.state().name()));
        return s;
    }

    // ---- rendering ----

    private WindowRecord render(Win w, long end, boolean partial, String reason) {
        Map<String, Object> meas = new LinkedHashMap<>();
        meas.put("events", new TreeMap<>(w.counts));
        meas.put("apps", w.apps);
        if (w.identifiersTruncated > 0) {
            meas.put("identifiers_truncated", w.identifiersTruncated);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("samples", w.samples);
        if (w.memN > 0) {
            res.put("mem_used_pct_avg", round1(w.memSum / w.memN));
            res.put("mem_used_pct_max", round1(w.memMax));
            res.put("high_mem_samples", w.highMem);
            res.put("max_consecutive_high_mem_samples", w.maxConsecHigh);
        }
        if (w.cpuN > 0) {
            res.put("cpu_pct_avg", round1(w.cpuSum / w.cpuN));
            res.put("cpu_pct_max", round1(w.cpuMax));
        }
        meas.put("resources", res);
        List<long[]> blockers = blockerUnion(w, end);
        long blockerMs = 0;
        List<Object> listed = new ArrayList<>();
        for (long[] b : blockers) {
            blockerMs += b[1] - b[0];
            listed.add(List.of(b[0], b[1], "connectivity"));
        }
        meas.put("blocker_ms", blockerMs);
        meas.put("blocker_intervals", listed);
        meas.put("blocker_open", openLossStart >= 0 && openLossStart < end);
        meas.put("late_events", w.late);
        meas.put("duplicate_events", w.duplicates);
        meas.put("filtered_entries", w.filtered);
        meas.put("malformed_entries", w.malformed);
        meas.put("oversize_entries", w.oversize);
        meas.put("stale_entries", w.stale);
        meas.put("clock_skew_events", w.skewEvents);
        meas.put("dropped_events", w.dropped);

        Map<String, Object> cov = coverage(w, end);
        String[] ids = {sessionId, Long.toString(intervalStart), Long.toString(w.start)};
        List<Finding> findings = Rules.evaluate(sessionId, intervalStart, w.start, end, meas, cov,
                new ArrayList<>(recent), o);
        return new WindowRecord(WindowRecord.stableId(ids), sessionId, "window", w.start, end, partial,
                reason, meas, cov, findings);
    }

    private Map<String, Object> coverage(Win w, long end) {
        long len = Math.max(1, end - w.start);
        double ratio = Math.min(1.0, w.observedMs / (double) len);
        boolean sourcesOk = true;
        Map<String, Object> sources = new LinkedHashMap<>();
        for (String id : sourceIds) {
            SourceHealth h = health.get(id);
            boolean ok = h != null && h.state() == SourceHealth.State.OK;
            sourcesOk &= ok;
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("state", h == null ? "UNAVAILABLE" : h.state().name());
            s.put("observed_ms", Math.min(len, w.sourceObserved.getOrDefault(id, 0L)));
            sources.put(id, s);
        }
        Map<String, Object> cov = new LinkedHashMap<>();
        cov.put("window_ms", len);
        cov.put("observed_ms", Math.min(len, w.observedMs));
        cov.put("ratio", Math.round(ratio * 1000) / 1000.0);
        cov.put("complete", ratio >= 0.9 && sourcesOk && w.cursorResets == 0 && w.shed == 0);
        cov.put("sources", sources);
        cov.put("gap_ms", Math.min(len, w.gapMs));
        cov.put("gap_reasons", new ArrayList<>(new LinkedHashSet<>(w.gapReasons)));
        cov.put("dropped_events", w.dropped);
        cov.put("cursor_resets", w.cursorResets);
        cov.put("storm_sheds", w.shed);
        return cov;
    }

    /** Overlapping intervals count once: the union of connectivity losses clipped to the window. */
    private List<long[]> blockerUnion(Win w, long end) {
        List<long[]> all = new ArrayList<>();
        for (long[] c : w.closedLoss) {
            long s = Math.max(c[0], w.start), e = Math.min(c[1], end);
            if (e > s) {
                all.add(new long[] {s, e});
            }
        }
        if (openLossStart >= 0 && openLossStart < end) {
            all.add(new long[] {Math.max(openLossStart, w.start), end});
        }
        all.sort(Comparator.comparingLong(a -> a[0]));
        List<long[]> merged = new ArrayList<>();
        for (long[] a : all) {
            if (!merged.isEmpty() && a[0] <= merged.get(merged.size() - 1)[1]) {
                long[] last = merged.get(merged.size() - 1);
                last[1] = Math.max(last[1], a[1]);
            } else {
                merged.add(new long[] {a[0], a[1]});
            }
        }
        return merged;
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /** Mutable accumulator for the window in progress. */
    static final class Win {
        final long start;
        final long end;
        final Map<String, Integer> counts = new LinkedHashMap<>();
        final Map<String, Map<String, Integer>> apps = new TreeMap<>();
        final List<long[]> closedLoss = new ArrayList<>();
        final Map<String, Long> sourceObserved = new LinkedHashMap<>();
        final Map<String, String> sourceStates = new LinkedHashMap<>();
        final Set<String> gapReasons = new LinkedHashSet<>();
        int totalEvents, late, duplicates, filtered, malformed, oversize, stale, skewEvents, dropped,
                identifiersTruncated, cursorResets, shed;
        long observedMs, gapMs;
        int samples, cpuN, memN, highMem, consecHigh, maxConsecHigh;
        double cpuSum, cpuMax, memSum, memMax;

        Win(long start, long end) {
            this.start = start;
            this.end = end;
        }

        Win copy() {
            Win c = new Win(start, end);
            counts.forEach(c.counts::put);
            apps.forEach((k, v) -> c.apps.put(k, new TreeMap<>(v)));
            closedLoss.forEach(a -> c.closedLoss.add(a.clone()));
            c.sourceObserved.putAll(sourceObserved);
            c.sourceStates.putAll(sourceStates);
            c.gapReasons.addAll(gapReasons);
            c.totalEvents = totalEvents;
            c.late = late;
            c.duplicates = duplicates;
            c.filtered = filtered;
            c.malformed = malformed;
            c.oversize = oversize;
            c.stale = stale;
            c.skewEvents = skewEvents;
            c.dropped = dropped;
            c.identifiersTruncated = identifiersTruncated;
            c.cursorResets = cursorResets;
            c.shed = shed;
            c.observedMs = observedMs;
            c.gapMs = gapMs;
            c.samples = samples;
            c.cpuN = cpuN;
            c.memN = memN;
            c.highMem = highMem;
            c.consecHigh = consecHigh;
            c.maxConsecHigh = maxConsecHigh;
            c.cpuSum = cpuSum;
            c.cpuMax = cpuMax;
            c.memSum = memSum;
            c.memMax = memMax;
            return c;
        }
    }
}
