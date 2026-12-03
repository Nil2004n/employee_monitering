package com.keyring.activity;

import com.keyring.agent.Session;
import com.keyring.agent.SessionState;
import com.keyring.agent.SessionStore;
import com.keyring.sync.Recovery;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Samples the idle-time source beside the collector, inside the agent. It runs only while all of these
 * hold: the employee enabled it (for the current disclosure), the session is RUNNING, bound to the
 * signed-in employee, and no interruption awaits acknowledgement. Each time they begin to hold, a new
 * interval starts at "now": nothing earlier is read or inferred. When they stop holding, the windows in
 * progress are closed as partial windows. A failure degrades this feature and is reported; it never reaches
 * clock-out, session commands or the other collectors.
 *
 * <p>A crash loses at most the unfinalized minute; that time is simply not observed.
 */
public final class ActivityWorker implements AutoCloseable {
    public interface Binding {
        boolean bound(Session session);
    }

    public enum State { DISABLED, WAITING, RUNNING, DEGRADED }

    public static final long WINDOW_MS = 60_000;

    private final SessionStore store;
    private final ActivitySettings settings;
    private final ActivityStore sink;
    private final Supplier<IdleSource> sourceFactory;
    private final Binding binding;
    private final long thresholdMs;
    private final long sampleMs;
    private final long maxStoreBytes;
    private final LongSupplier wallMs;
    private final LongSupplier nanos;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<ActivityWindow> unsaved = new ArrayList<>();

    private IdleSource source;
    private ActivityEngine engine;
    private String engineSession;
    private volatile State state = State.DISABLED;
    private volatile String reason = "activity monitoring is off";
    private volatile String error;
    private volatile String storageProblem; // set by a failed or refused save, cleared by a successful one
    private volatile String sourceState = "none";
    private volatile String sourceDetail;
    private volatile String sourceName = "none";
    private volatile String lastClass; // active | idle | unknown
    private volatile long windowsFinalized;
    private volatile long droppedWindows;
    private Thread thread;
    private volatile boolean closed;
    private final Object signal = new Object();
    private boolean wakeRequested;

    public ActivityWorker(SessionStore store, ActivitySettings settings, ActivityStore sink,
                          Supplier<IdleSource> sourceFactory, Binding binding, long thresholdMs,
                          long sampleMs, long maxStoreBytes, LongSupplier wallMs, LongSupplier nanos) {
        this.store = store;
        this.settings = settings;
        this.sink = sink;
        this.sourceFactory = sourceFactory;
        this.binding = binding;
        this.thresholdMs = thresholdMs;
        this.sampleMs = sampleMs;
        this.maxStoreBytes = maxStoreBytes;
        this.wallMs = wallMs;
        this.nanos = nanos;
    }

    public synchronized void start() {
        if (thread != null) {
            return;
        }
        thread = new Thread(this::loop, "keyring-activity");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        while (!closed) {
            try {
                cycle();
            } catch (Throwable t) {
                fail("activity error (" + t.getClass().getSimpleName() + ")");
            }
            synchronized (signal) {
                if (!wakeRequested && !closed) {
                    try {
                        signal.wait(sampleMs);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                wakeRequested = false;
            }
        }
    }

    /** Run a cycle now (consent changed, clock-in, resume). */
    public void wake() {
        synchronized (signal) {
            wakeRequested = true;
            signal.notifyAll();
        }
    }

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
                t.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lock.lock();
        try {
            closeInterval(wallMs.getAsLong(), "agent stopping");
            flush();
        } catch (RuntimeException ignored) {
            // Shutdown must complete.
        } finally {
            lock.unlock();
        }
    }

    /** One step. Package-visible so tests drive it with a fake clock. */
    void cycle() {
        lock.lock();
        try {
            flush();
            long wall = wallMs.getAsLong();
            ActivitySettings.State st = settings.load();
            Session s = readSession();
            String stop = stopReason(st, s);
            if (engine != null && (stop != null || !engineSession.equals(s.sessionId()))) {
                closeInterval(endBound(s, wall), stop == null ? "session changed" : stop);
            }
            if (stop != null) {
                state = st.enabled() ? State.WAITING : State.DISABLED;
                reason = stop;
                lastClass = null;
                return;
            }
            if (engine == null) {
                source = sourceFactory.get();
                sourceName = source.name();
                engine = new ActivityEngine(s.sessionId(), wall, WINDOW_MS, thresholdMs, sampleMs, source.name());
                engineSession = s.sessionId();
            }
            IdleSource.Reading r = source.read();
            // The session may have changed while the source was read: such a reading is discarded.
            if (stopReason(settings.load(), readSession()) != null) {
                return;
            }
            sourceState = r.state().name().toLowerCase();
            sourceDetail = r.detail();
            lastClass = r.state() != IdleSource.State.OK ? "unknown" : r.idleMs() >= thresholdMs ? "idle" : "active";
            engine.sample(wallMs.getAsLong(), nanos.getAsLong() / 1_000_000L, r);
            enqueue(engine.finalizeEnded(wallMs.getAsLong()));
            if (storageProblem != null) {
                state = State.DEGRADED;
                reason = storageProblem;
                error = storageProblem;
            } else {
                state = r.state() == IdleSource.State.OK ? State.RUNNING : State.DEGRADED;
                reason = r.state() == IdleSource.State.OK ? "sampling" : "idle-time source " + sourceState
                        + (r.detail() == null ? "" : ": " + r.detail());
                error = null;
            }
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

    private String stopReason(ActivitySettings.State st, Session s) {
        if (!st.allows(ActivitySettings.FEATURE_IDLE)) {
            return "activity monitoring is off";
        }
        if (s == null || !s.isActive()) {
            return "no work session is running";
        }
        if (s.state() == SessionState.ON_BREAK) {
            return "on a break: nothing is measured during breaks";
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

    private long endBound(Session s, long wall) {
        if (s != null && engineSession != null && engineSession.equals(s.sessionId())) {
            if (s.state() == SessionState.ON_BREAK && s.breakStartEpochMilli() != null) {
                return Math.min(wall, s.breakStartEpochMilli());
            }
            if (s.state() == SessionState.CLOCKED_OUT && s.clockOutEpochMilli() != null) {
                return Math.min(wall, s.clockOutEpochMilli());
            }
        }
        return wall;
    }

    private void closeInterval(long end, String why) {
        if (engine == null) {
            return;
        }
        List<ActivityWindow> last = engine.close(end, why);
        engine = null;
        engineSession = null;
        enqueue(last);
    }

    private void enqueue(List<ActivityWindow> windows) {
        unsaved.addAll(windows);
        flush();
    }

    /** Saves finalized windows; what cannot be saved stays queued, bounded, never silently dropped. */
    private void flush() {
        if (unsaved.isEmpty()) {
            return;
        }
        try {
            sink.ensureWritable();
            if (sink.storageBytes() >= maxStoreBytes) {
                droppedWindows += unsaved.size();
                unsaved.clear();
                storageProblem = "local evidence limit reached: new activity windows are dropped";
                fail(storageProblem);
                return;
            }
            while (!unsaved.isEmpty()) {
                ActivityWindow w = unsaved.get(0);
                sink.appendActivityWindow(w.sessionId(), w.toJson());
                unsaved.remove(0);
                windowsFinalized++;
            }
            storageProblem = null;
        } catch (IOException e) {
            if (unsaved.size() > 600) {
                droppedWindows += unsaved.size() - 600;
                unsaved.subList(0, unsaved.size() - 600).clear();
            }
            storageProblem = "activity results cannot be stored yet ("
                    + (e.getMessage() == null ? "storage error" : e.getMessage()) + ")";
            state = State.DEGRADED;
            reason = storageProblem;
            error = storageProblem;
        }
    }

    /** Called synchronously when a session closes, before uploads: closes and stores the last windows. */
    public void finalizeSession(Session done) {
        lock.lock();
        try {
            if (engine != null && engineSession.equals(done.sessionId())) {
                long end = done.clockOutEpochMilli() == null ? wallMs.getAsLong()
                        : Math.min(wallMs.getAsLong(), done.clockOutEpochMilli());
                closeInterval(end, "clock-out");
            }
            flush();
        } catch (RuntimeException ignored) {
            // Best effort by design; clock-out never fails because of this.
        } finally {
            lock.unlock();
        }
    }

    private void fail(String why) {
        state = State.DEGRADED;
        reason = why;
        error = why;
    }

    public State state() {
        return state;
    }

    /** What the CLI and window show. Contains no input content. */
    public Map<String, Object> status() {
        ActivitySettings.State st = settings.load();
        Map<String, Object> m = new LinkedHashMap<>();
        State shown = state;
        String why = reason;
        boolean on = st.allows(ActivitySettings.FEATURE_IDLE);
        if (!on) {
            shown = State.DISABLED;
            why = "activity monitoring is off";
        } else if (shown == State.DISABLED) {
            shown = State.WAITING;
            why = "starting";
        }
        m.put("enabled", on);
        m.put("state", shown.name());
        m.put("reason", why);
        m.put("source", sourceName);
        m.put("sourceState", sourceState);
        m.put("sourceDetail", sourceDetail);
        m.put("idleThresholdSec", thresholdMs / 1000);
        m.put("current", lastClass);
        m.put("windowsFinalized", windowsFinalized);
        m.put("droppedWindows", droppedWindows);
        m.put("error", error);
        return m;
    }
}
