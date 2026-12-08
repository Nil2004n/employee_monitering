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
    private final ActivitySettings idleSettings;
    private final ActivitySettings appSettings;
    private final Supplier<AppSource> appFactory;
    private final String appMode;
    private final ActivitySettings domainSettings;
    private final DomainTracker tracker;
    private final java.util.Set<String> browsers;
    private final String domainMode;
    private final java.util.Set<String> approvedDomains;
    private final java.util.Set<String> approvedApps;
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
    private AppSource appSource;
    private boolean engineIdleOn;
    private boolean engineAppsOn;
    private boolean engineDomainsOn;
    private volatile String lastDomain;
    private ActivityEngine engine;
    private String engineSession;
    private volatile State state = State.DISABLED;
    private volatile String reason = "activity monitoring is off";
    private volatile String error;
    private volatile String storageProblem; // set by a failed or refused save, cleared by a successful one
    private volatile String sourceState = "none";
    private volatile String sourceDetail;
    private volatile String sourceName = "none";
    private volatile String appSourceState = "none";
    private volatile String appSourceDetail;
    private volatile String appSourceName = "none";
    private volatile String lastApp;
    private volatile String lastClass; // active | idle | unknown
    private volatile long windowsFinalized;
    private volatile long droppedWindows;
    private Thread thread;
    private volatile boolean closed;
    private final Object signal = new Object();
    private boolean wakeRequested;

    public ActivityWorker(SessionStore store, ActivitySettings idleSettings, ActivitySettings appSettings,
                          ActivityStore sink, Supplier<IdleSource> sourceFactory, Supplier<AppSource> appFactory,
                          String appMode, java.util.Set<String> approvedApps, Binding binding, long thresholdMs,
                          long sampleMs, long maxStoreBytes, LongSupplier wallMs, LongSupplier nanos) {
        this(store, idleSettings, appSettings, null, null, java.util.Set.of(), "allowlist", java.util.Set.of(), sink,
                sourceFactory, appFactory, appMode, approvedApps, binding, thresholdMs, sampleMs, maxStoreBytes,
                wallMs, nanos);
    }

    public ActivityWorker(SessionStore store, ActivitySettings idleSettings, ActivitySettings appSettings,
                          ActivitySettings domainSettings, DomainTracker tracker, java.util.Set<String> browsers,
                          String domainMode, java.util.Set<String> approvedDomains,
                          ActivityStore sink, Supplier<IdleSource> sourceFactory, Supplier<AppSource> appFactory,
                          String appMode, java.util.Set<String> approvedApps, Binding binding, long thresholdMs,
                          long sampleMs, long maxStoreBytes, LongSupplier wallMs, LongSupplier nanos) {
        this.domainSettings = domainSettings;
        this.tracker = tracker;
        this.browsers = browsers;
        this.domainMode = domainMode;
        this.approvedDomains = approvedDomains;
        this.store = store;
        this.idleSettings = idleSettings;
        this.appSettings = appSettings;
        this.appFactory = appFactory;
        this.appMode = appMode;
        this.approvedApps = approvedApps;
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

    /** What one step decided under the lock, before the slow reads: the engine, session and sources it will measure with. */
    private record Plan(ActivityEngine engine, String session, IdleSource source, AppSource appSource,
                        boolean idleOn, boolean appsOn, boolean domainsOn) {}

    /**
     * One step. Package-visible so tests drive it with a fake clock.
     *
     * <p>The native reads (which can stall, for example a cold PowerShell start) run with NO lock held, so a clock-out, break or consent
     * change completes without waiting for them. The result is applied only if the engine and session it was read for are still current;
     * a read that began before a boundary is discarded, never applied afterwards.
     */
    void cycle() {
        Plan plan;
        lock.lock();
        try {
            plan = prepare();
        } finally {
            lock.unlock();
        }
        if (plan == null) {
            return;
        }
        IdleSource.Reading r = plan.source() == null ? null : plan.source().read();
        AppSource.Reading ar = plan.appSource() == null ? null : plan.appSource().read();
        lock.lock();
        try {
            apply(plan, r, ar);
        } finally {
            lock.unlock();
        }
    }

    /** Under the lock: settle the state and engine for this step. Null when nothing is to be measured now. */
    private Plan prepare() {
        flush();
        long wall = wallMs.getAsLong();
        boolean idleOn = idleSettings.allowed();
        boolean appsOn = appSettings.allowed();
        boolean domainsOn = appsOn && domainSettings != null && domainSettings.allowed();
        Session s = readSession();
        String stop = stopReason(idleOn, appsOn, s);
        boolean reconfigured = engine != null && (engineIdleOn != idleOn || engineAppsOn != appsOn
                || engineDomainsOn != domainsOn);
        if (engine != null && (stop != null || reconfigured || !engineSession.equals(s.sessionId()))) {
            closeInterval(endBound(s, wall), stop != null ? stop : reconfigured ? "monitoring settings changed"
                    : "session changed");
        }
        if (stop != null) {
            state = (idleOn || appsOn) ? State.WAITING : State.DISABLED;
            reason = stop;
            lastClass = null;
            lastApp = null;
            lastDomain = null;
            if (tracker != null) {
                tracker.clear(); // nothing a browser said outside a measured interval is kept
            }
            return null;
        }
        if (engine == null) {
            source = idleOn ? sourceFactory.get() : null;
            appSource = appsOn ? appFactory.get() : null;
            sourceName = source == null ? "off" : source.name();
            appSourceName = appSource == null ? "off" : appSource.name();
            engineIdleOn = idleOn;
            engineAppsOn = appsOn;
            engineDomainsOn = domainsOn;
            engine = new ActivityEngine(s.sessionId(), wall, WINDOW_MS, thresholdMs, sampleMs, sourceName,
                    appSourceName, idleOn, appsOn, domainsOn);
            engineSession = s.sessionId();
        }
        return new Plan(engine, engineSession, source, appSource, idleOn, appsOn, domainsOn);
    }

    /** Under the lock, after the reads: apply them only if they still belong to the current engine and session. */
    private void apply(Plan plan, IdleSource.Reading r, AppSource.Reading ar) {
        if (engine != plan.engine() || engine == null || !plan.session().equals(engineSession)) {
            return; // a clock-out, break, session change or consent change closed that interval while the read was running
        }
        boolean domainsOn = plan.domainsOn();
        ActivityEngine.Domain dom = ActivityEngine.Domain.NOT_APPLICABLE;
        if (ar != null && ar.state() == IdleSource.State.OK) {
            String rawApp = ar.appId(); // used only here, to decide whether the foreground is a browser
            if (domainsOn && browsers.contains(rawApp)) {
                DomainTracker.Reading dr = tracker.read();
                dom = dr.state() == DomainTracker.Reading.State.FRESH && dr.domain() != null
                        ? ActivityEngine.Domain.of(AppSources.apply(dr.domain(), domainMode, approvedDomains))
                        : ActivityEngine.Domain.UNAVAILABLE;
            }
            ar = AppSource.Reading.ok(AppSources.apply(rawApp, appMode, approvedApps));
        }
        // The session or the consent may have changed while the sources were read: such readings are discarded.
        if (stopReason(idleSettings.allowed(), appSettings.allowed(), readSession()) != null) {
            return;
        }
        if (r != null) {
            sourceState = r.state().name().toLowerCase();
            sourceDetail = r.detail();
            lastClass = r.state() != IdleSource.State.OK ? "unknown" : r.idleMs() >= thresholdMs ? "idle" : "below-threshold";
        } else {
            lastClass = null;
        }
        if (ar != null) {
            appSourceState = ar.state().name().toLowerCase();
            appSourceDetail = ar.detail();
            lastApp = ar.state() == IdleSource.State.OK ? ar.appId() : "unknown";
        } else {
            lastApp = null;
        }
        lastDomain = !domainsOn ? null : !dom.applicable() ? "not a browser" : dom.id() == null ? "unavailable" : dom.id();
        engine.sample(wallMs.getAsLong(), nanos.getAsLong() / 1_000_000L, r, ar, dom);
        enqueue(engine.finalizeEnded(wallMs.getAsLong()));
        boolean allOk = (r == null || r.state() == IdleSource.State.OK)
                && (ar == null || ar.state() == IdleSource.State.OK);
        if (storageProblem != null) {
            state = State.DEGRADED;
            reason = storageProblem;
            error = storageProblem;
        } else if (allOk) {
            state = State.RUNNING;
            reason = "sampling";
            error = null;
        } else {
            state = State.DEGRADED;
            reason = (r != null && r.state() != IdleSource.State.OK ? "idle-time source " + sourceState
                    + (r.detail() == null ? "" : ": " + r.detail()) : "")
                    + (ar != null && ar.state() != IdleSource.State.OK ? (r != null && r.state() != IdleSource.State.OK
                    ? "; " : "") + "application source " + appSourceState
                    + (ar.detail() == null ? "" : ": " + ar.detail()) : "");
            error = null;
        }
    }

    private Session readSession() {
        try {
            return store.load();
        } catch (IOException e) {
            return null;
        }
    }

    private String stopReason(boolean idleOn, boolean appsOn, Session s) {
        if (!idleOn && !appsOn) {
            return "activity and application monitoring are off";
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

    /** What the CLI and window show. Contains no input content and no window titles. */
    public Map<String, Object> status() {
        boolean idleOn = idleSettings.allowed();
        boolean appsOn = appSettings.allowed();
        Map<String, Object> m = new LinkedHashMap<>();
        State shown = state;
        String why = reason;
        if (!idleOn && !appsOn) {
            shown = State.DISABLED;
            why = "activity and application monitoring are off";
        } else if (shown == State.DISABLED) {
            shown = State.WAITING;
            why = "starting";
        }
        m.put("enabled", idleOn);
        m.put("appsEnabled", appsOn);
        m.put("domainsEnabled", domainSettings != null && domainSettings.allowed());
        m.put("currentDomain", lastDomain);
        m.put("state", shown.name());
        m.put("reason", why);
        m.put("source", sourceName);
        m.put("sourceState", sourceState);
        m.put("sourceDetail", sourceDetail);
        m.put("appSource", appSourceName);
        m.put("appSourceState", appSourceState);
        m.put("appSourceDetail", appSourceDetail);
        m.put("idleThresholdSec", thresholdMs / 1000);
        m.put("current", lastClass);
        m.put("currentApp", lastApp);
        m.put("windowsFinalized", windowsFinalized);
        m.put("droppedWindows", droppedWindows);
        m.put("error", error);
        return m;
    }
}
