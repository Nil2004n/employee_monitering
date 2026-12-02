package com.keyring.analysis;

import com.keyring.agent.Session;
import com.keyring.agent.SessionState;
import com.keyring.agent.SessionStore;
import com.keyring.collect.TelemetrySample;
import com.keyring.secure.KeyUnavailableException;
import com.keyring.sync.Recovery;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Runs the on-device analysis beside the collector, inside the agent.
 *
 * <p>Monitoring happens only while all of these hold: the employee enabled it,
 * the session is RUNNING (not on a break), it is bound to the signed-in
 * employee, and no interruption awaits acknowledgement. Every time those hold
 * after not holding (enablement, clock-in, resume, acknowledgement) the sources
 * are re-positioned at "now": nothing before that moment is read. When they
 * stop holding, the window in progress is finalized as a partial window.
 *
 * <p>Everything here is best effort and isolated: a failure degrades analysis
 * and is reported, and never reaches clock-out, the session commands or the
 * existing collectors.
 */
public final class AnalysisWorker implements AutoCloseable {
    public interface SourceFactory {
        List<LogSource> create(Set<String> names);
    }

    /** Whether a session is attributable to the signed-in employee (authorized to collect). */
    public interface Binding {
        boolean bound(Session session);
    }

    public enum State { DISABLED, WAITING, RUNNING, DEGRADED }

    private static final long SOURCE_RETRY_MS = 30_000;

    private final SessionStore store;
    private final MonitoringSettings settings;
    private final AnalysisStore sink;
    private final SourceFactory factory;
    private final Binding binding;
    private final AnalysisOptions o;
    private final long maxStoreBytes;
    private final LongSupplier wallMs;
    private final LongSupplier nanos;
    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayBlockingQueue<TelemetrySample> samples = new ArrayBlockingQueue<>(256);
    private final List<WindowRecord> unsaved = new ArrayList<>();
    private final ArrayDeque<Map<String, Object>> recentFindings = new ArrayDeque<>();

    private Interval cur;
    private volatile String activeSession;
    private volatile State state = State.DISABLED;
    private volatile String reason = "monitoring is off";
    private volatile String error;
    private volatile long lastPollAt;
    private volatile long lastEventAt;
    private volatile long eventsProcessed;
    private volatile long droppedEvents;
    private volatile long windowsFinalized;
    private volatile long observedSumMs;
    private volatile long lengthSumMs;
    private volatile Map<String, Object> sourceStatus = Map.of();
    private volatile List<Map<String, Object>> liveFindings = List.of();
    private Thread thread;
    private volatile boolean closed;

    public AnalysisWorker(SessionStore store, MonitoringSettings settings, AnalysisStore sink,
                          SourceFactory factory, Binding binding, AnalysisOptions options,
                          long maxStoreBytes, LongSupplier wallMs, LongSupplier nanos) {
        this.store = store;
        this.settings = settings;
        this.sink = sink;
        this.factory = factory;
        this.binding = binding;
        this.o = options;
        this.maxStoreBytes = maxStoreBytes;
        this.wallMs = wallMs;
        this.nanos = nanos;
    }

    private static final class Interval {
        final String sessionId;
        final AnalysisEngine engine;
        final List<LogSource> sources;
        final Map<String, SourceHealth> health = new LinkedHashMap<>();
        final Map<String, Long> retryAt = new LinkedHashMap<>();

        Interval(String sessionId, AnalysisEngine engine, List<LogSource> sources) {
            this.sessionId = sessionId;
            this.engine = engine;
            this.sources = sources;
        }
    }

    // ---- lifecycle ----

    public synchronized void start() {
        if (thread != null) {
            return;
        }
        thread = new Thread(this::loop, "keyring-analysis");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        while (!closed) {
            try {
                cycle();
            } catch (Throwable t) { // never let analysis end the thread, never leak content
                fail("analysis error (" + t.getClass().getSimpleName() + ")");
            }
            synchronized (signal) {
                if (!wakeRequested && !closed) {
                    try {
                        signal.wait(o.pollMs());
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                wakeRequested = false;
            }
        }
    }

    private final Object signal = new Object();
    private boolean wakeRequested;

    /** Run a cycle now (monitoring toggled, clock-in, resume). Does not shorten the poll otherwise. */
    public void wake() {
        synchronized (signal) {
            wakeRequested = true;
            signal.notifyAll();
        }
    }

    /** Stops promptly and finalizes the window in progress. */
    @Override
    public void close() {
        closed = true;
        Thread t;
        synchronized (this) {
            t = thread;
        }
        if (t != null) {
            t.interrupt();
            try {
                t.join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lock.lock();
        try {
            if (cur != null) {
                closeInterval(wallMs.getAsLong(), "agent stopping");
            }
            flushUnsaved();
        } catch (RuntimeException ignored) {
            // Shutdown must complete.
        } finally {
            lock.unlock();
        }
    }

    /** Telemetry from the collector, for correlation. Never blocks the collector. */
    public void onSample(TelemetrySample s) {
        if (s.sessionId().equals(activeSession)) {
            samples.offer(s);
        }
    }

    // ---- the cycle ----

    /** One scheduling step. Package-visible so tests drive it with a fake clock. */
    void cycle() {
        lock.lock();
        try {
            flushUnsaved();
            long wall = wallMs.getAsLong();
            MonitoringSettings.State st = settings.load();
            Session s = readSession();
            String stop = stopReason(st, s);
            if (cur != null && (stop != null || !cur.sessionId.equals(s.sessionId()))) {
                closeInterval(endBound(s, wall), stop == null ? "session changed" : stop);
            }
            if (stop != null) {
                state = st.enabled() ? State.WAITING : State.DISABLED;
                reason = stop;
                sourceStatus = Map.of();
                return;
            }
            if (cur == null && !open(s, st, wall)) {
                return;
            }
            step(wall);
        } finally {
            lock.unlock();
        }
    }

    private Session readSession() {
        try {
            return store.load();
        } catch (IOException e) {
            return null;
        }
    }

    /** Null when monitoring may run now, otherwise the plain-language reason it may not. */
    private String stopReason(MonitoringSettings.State st, Session s) {
        if (!st.enabled()) {
            return "monitoring is off";
        }
        if (s == null || !s.isActive()) {
            return "no work session is running";
        }
        if (s.state() == SessionState.ON_BREAK) {
            return "on a break: nothing is read during breaks";
        }
        if (!binding.bound(s)) {
            return "the session is not authorized (sign in)";
        }
        Recovery.Notice n = Recovery.pending(store.dir());
        if (n != null && !n.acknowledged() && ("?".equals(n.sessionId()) || n.sessionId().equals(s.sessionId()))) {
            return "waiting for you to acknowledge an interruption";
        }
        return null;
    }

    /** Where the observed period ends: the break start or clock-out if known, else now. */
    private long endBound(Session s, long wall) {
        if (s != null && cur != null && cur.sessionId.equals(s.sessionId())) {
            if (s.state() == SessionState.ON_BREAK && s.breakStartEpochMilli() != null) {
                return Math.min(wall, s.breakStartEpochMilli());
            }
            if (s.state() == SessionState.CLOCKED_OUT && s.clockOutEpochMilli() != null) {
                return Math.min(wall, s.clockOutEpochMilli());
            }
        }
        return wall;
    }

    private boolean open(Session s, MonitoringSettings.State st, long wall) {
        List<LogSource> sources = factory.create(st.sources());
        if (sources.isEmpty()) {
            state = State.DEGRADED;
            reason = "no log source is configured";
            return false;
        }
        Interval iv = new Interval(s.sessionId(), new AnalysisEngine(s.sessionId(), wall, nanos.getAsLong(),
                sources.stream().map(LogSource::id).collect(java.util.stream.Collectors.toSet()), o), sources);
        for (LogSource src : sources) {
            iv.health.put(src.id(), src.baseline()); // from "now": no backfill
            iv.retryAt.put(src.id(), wall + SOURCE_RETRY_MS);
        }
        iv.engine.tick(wall, nanos.getAsLong(), iv.health);
        cur = iv;
        activeSession = s.sessionId();
        samples.clear();
        liveFindings = List.of();
        return true;
    }

    private void step(long wall) {
        Interval iv = cur;
        long nano = nanos.getAsLong();
        if (!unsaved.isEmpty()) {
            degrade("local storage error", null);
            return; // back-pressure: events stay in the journal until results can be saved
        }
        unsaved.addAll(iv.engine.advance(wall));
        flushUnsaved();
        if (!unsaved.isEmpty()) {
            return;
        }
        List<TelemetrySample> drained = new ArrayList<>();
        samples.drainTo(drained);
        for (TelemetrySample t : drained) {
            if (t.sessionId().equals(iv.sessionId)) {
                iv.engine.sample(t);
            }
        }
        Object mark = iv.engine.mark();
        Map<String, String> startPos = new LinkedHashMap<>();
        Map<String, SourceHealth> health = new LinkedHashMap<>(iv.health);
        for (LogSource src : iv.sources) {
            startPos.put(src.id(), src.position());
            pollSource(iv, src, health, wall);
        }
        iv.engine.tick(wall, nano, health);
        try {
            checkStorage();
            sink.writeAnalysisOpen(iv.sessionId, iv.engine.live(wall, "in progress").toJson());
        } catch (IOException | RuntimeException e) {
            iv.engine.rollback(mark);
            for (LogSource src : iv.sources) {
                src.restore(startPos.get(src.id()));
            }
            degrade("local storage error", e);
            return;
        }
        iv.health.clear();
        iv.health.putAll(health);
        error = null;
        publish(iv, wall);
    }

    private void pollSource(Interval iv, LogSource src, Map<String, SourceHealth> health, long wall) {
        SourceHealth known = health.get(src.id());
        if (known == null || !known.usable()) {
            if (wall >= iv.retryAt.getOrDefault(src.id(), 0L)) {
                health.put(src.id(), src.baseline()); // a late source starts from "now" too
                iv.retryAt.put(src.id(), wall + SOURCE_RETRY_MS);
            }
            return;
        }
        for (int loop = 0; loop < o.maxBacklogPolls(); loop++) {
            LogSource.Poll p = src.poll(o.maxEntriesPerPoll());
            lastPollAt = wall;
            health.put(src.id(), p.health());
            iv.engine.events(p.events(), wall);
            iv.engine.polled(p.filtered(), p.malformed(), p.oversize(), p.stale(), p.cursorReset(), false);
            src.commit(p);
            if (!p.health().usable() || p.cursorReset()) {
                return;
            }
            if (!p.capped()) {
                return;
            }
        }
        // Still more than one cycle can take: shed the rest instead of falling behind forever.
        SourceHealth after = src.skipToTail();
        iv.engine.polled(0, 0, 0, 0, false, true);
        health.put(src.id(), after.state() == SourceHealth.State.OK
                ? new SourceHealth(SourceHealth.State.DEGRADED, "an event storm was shed") : after);
    }

    private void publish(Interval iv, long wall) {
        eventsProcessed = iv.engine.eventsProcessed();
        droppedEvents = iv.engine.dropped();
        lastEventAt = iv.engine.lastEventAt();
        Map<String, Object> src = new LinkedHashMap<>();
        boolean degraded = false;
        for (LogSource s : iv.sources) {
            SourceHealth h = iv.health.get(s.id());
            degraded |= h == null || h.state() != SourceHealth.State.OK;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", h == null ? "UNAVAILABLE" : h.state().name());
            m.put("detail", h == null ? "not read yet" : h.detail());
            src.put(s.id(), m);
        }
        sourceStatus = src;
        state = degraded ? State.DEGRADED : State.RUNNING;
        reason = degraded ? "a log source is limited or unavailable" : "observing";
        WindowRecord live = iv.engine.live(wall, "in progress");
        List<Map<String, Object>> f = new ArrayList<>();
        live.findings().forEach(x -> f.add(summary(x)));
        liveFindings = f;
    }

    private static Map<String, Object> summary(Finding f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule_id", f.ruleId());
        m.put("kind", f.kind());
        m.put("severity", f.severity());
        m.put("evidence_quality", f.evidenceQuality());
        m.put("identifier", f.identifier());
        m.put("window_end", f.windowEnd());
        m.put("explanation", f.explanation());
        m.put("limitations", f.limitations());
        return m;
    }

    // ---- persistence ----

    private void checkStorage() throws IOException {
        if (sink.storageBytes() >= maxStoreBytes) {
            throw new IOException("local evidence limit reached");
        }
        sink.ensureWritable();
    }

    /** Saves finalized windows; anything that cannot be saved stays queued, never dropped. */
    private void flushUnsaved() {
        while (!unsaved.isEmpty()) {
            WindowRecord w = unsaved.get(0);
            try {
                checkStorage();
                sink.appendAnalysisWindow(w.sessionId(), w.toJson());
            } catch (IOException | RuntimeException e) {
                degrade("local storage error", e);
                return;
            }
            unsaved.remove(0);
            windowsFinalized++;
            if ("window".equals(w.scope())) {
                observedSumMs += num(w.coverage().get("observed_ms"));
                lengthSumMs += num(w.coverage().get("window_ms"));
            }
            if (!w.findings().isEmpty()) {
                w.findings().forEach(f -> {
                    recentFindings.addFirst(summary(f));
                    while (recentFindings.size() > 8) {
                        recentFindings.removeLast();
                    }
                });
            }
        }
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    /** Ends the interval: the final partial window is queued and saved, the snapshot cleared. */
    private void closeInterval(long endMs, String why) {
        Interval iv = cur;
        if (iv == null) {
            return;
        }
        for (LogSource src : iv.sources) { // last look, bounded by the end of the observed period
            SourceHealth h = iv.health.get(src.id());
            if (h != null && h.usable()) {
                try {
                    LogSource.Poll p = src.poll(o.maxEntriesPerPoll());
                    List<LogEvent> inside = new ArrayList<>();
                    for (LogEvent e : p.events()) {
                        if (e.atMs() <= endMs) {
                            inside.add(e);
                        }
                    }
                    iv.engine.events(inside, endMs);
                } catch (RuntimeException ignored) {
                    // Best effort.
                }
            }
        }
        iv.engine.tick(endMs, nanos.getAsLong(), iv.health);
        unsaved.addAll(iv.engine.advance(endMs));
        unsaved.add(iv.engine.close(endMs, why));
        cur = null;
        activeSession = null;
        samples.clear();
        flushUnsaved();
        if (unsaved.isEmpty()) {
            try {
                sink.clearAnalysisOpen(iv.sessionId);
            } catch (IOException ignored) {
                // A stale snapshot is recognised by its window id and skipped.
            }
        }
        liveFindings = List.of();
    }

    /**
     * Called synchronously when a session is closed, before uploads start:
     * finalizes the window in progress and the session summary. Never throws.
     */
    public void finalizeSession(Session closed) {
        boolean got = false;
        try {
            got = lock.tryLock(8, TimeUnit.SECONDS);
            if (!got) {
                return;
            }
            if (cur != null && cur.sessionId.equals(closed.sessionId())) {
                long end = closed.clockOutEpochMilli() == null ? wallMs.getAsLong()
                        : Math.min(wallMs.getAsLong(), closed.clockOutEpochMilli());
                closeInterval(end, "clock-out");
            }
            flushUnsaved();
            if (unsaved.isEmpty()) {
                AnalysisSummary.ensure(sink, closed.sessionId());
            }
        } catch (IOException | RuntimeException e) {
            fail("could not finalize analysis");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (got) {
                lock.unlock();
            }
        }
    }

    /**
     * Run once at agent start, before uploads: a snapshot left by a crash or
     * stop becomes a final partial window flagged as interrupted. Idempotent.
     */
    public void recoverLeftovers() {
        lock.lock();
        try {
            for (String sid : sink.sessionsWithAnalysisOpen()) {
                String json = sink.readAnalysisOpen(sid);
                if (json != null) {
                    WindowRecord rec = WindowRecord.fromJson(json);
                    boolean known = false;
                    for (String w : sink.analysisWindows(sid)) {
                        known |= WindowRecord.fromJson(w).id().equals(rec.id());
                    }
                    if (!known) {
                        Map<String, Object> cov = new LinkedHashMap<>(rec.coverage());
                        cov.put("interrupted", true);
                        cov.put("complete", false);
                        sink.appendAnalysisWindow(sid, new WindowRecord(rec.id(), rec.sessionId(), rec.scope(),
                                rec.start(), rec.end(), true, "interrupted: the agent stopped unexpectedly",
                                rec.measurements(), cov, rec.findings()).toJson());
                    }
                }
                sink.clearAnalysisOpen(sid);
            }
        } catch (IOException | RuntimeException e) {
            fail("could not recover earlier analysis");
        } finally {
            lock.unlock();
        }
    }

    // ---- status ----

    private void degrade(String why, Exception cause) {
        state = State.DEGRADED;
        reason = why;
        error = cause instanceof KeyUnavailableException ? cause.getMessage() : why;
    }

    private void fail(String why) {
        state = State.DEGRADED;
        reason = why;
        error = why;
    }

    public State state() {
        return state;
    }

    /** Everything the CLI and window show. Contains no log content. */
    public Map<String, Object> status() {
        MonitoringSettings.State st = settings.load();
        Map<String, Object> m = new LinkedHashMap<>();
        State shown = state;
        String why = reason;
        if (!st.enabled()) {
            shown = State.DISABLED;
            why = "monitoring is off";
        } else if (shown == State.DISABLED) {
            shown = State.WAITING;
            why = "starting";
        }
        m.put("enabled", st.enabled());
        m.put("enabledAt", st.enabled() ? st.enabledAtMs() : null);
        m.put("state", shown.name());
        m.put("reason", why);
        m.put("sources", sourceStatus);
        m.put("configuredSources", new java.util.TreeSet<>(st.sources()));
        m.put("lastPollAt", lastPollAt == 0 ? null : lastPollAt);
        m.put("lastEventAt", lastEventAt == 0 ? null : lastEventAt);
        m.put("eventsProcessed", eventsProcessed);
        m.put("droppedEvents", droppedEvents);
        m.put("windowsFinalized", windowsFinalized);
        m.put("coverageRatio", lengthSumMs == 0 ? null : Math.round(1000.0 * observedSumMs / lengthSumMs) / 1000.0);
        m.put("findings", liveFindings.isEmpty() ? new ArrayList<>(recentFindings) : liveFindings);
        m.put("error", error);
        m.put("nextAction", error == null ? null : nextAction(error));
        return m;
    }

    private static String nextAction(String error) {
        if (error.contains("storage") || error.contains("limit")) {
            return "free disk space or let pending uploads finish; analysis resumes by itself";
        }
        if (error.toLowerCase().contains("key")) {
            return "unlock the key store, then run: keyring recover";
        }
        return "run: keyring logs";
    }
}
