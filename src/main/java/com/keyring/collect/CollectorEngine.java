package com.keyring.collect;

import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.sync.Outbox;
import com.keyring.util.ProcessLock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

/**
 * Smallest sufficient collection host. One single-thread scheduler per
 * process; leadership via an exclusive {@code collector.lock} (tryLock —
 * a second collector refuses to start). Each tick re-reads
 * {@code session.json}, so UI/CLI clock-in/out/break/resume take effect
 * without any collector restart, and closing those frontends never stops
 * an independently running {@code keyring collect} — closing <i>it</i> stops
 * collection (reboot/service persistence belongs to Phase 2).
 *
 * <p>Rules enforced here: collect only for bound RUNNING sessions; pause on
 * break; stop on clock-out; cancel pending captures on stop; reject stale
 * (post-stop or previous-session) captures; at most one capture in flight.
 * The engine performs local file I/O only — never network.
 */
public final class CollectorEngine {
    /** Supplies the upload binding for a session (AppContext in prod, lambda in tests). */
    public interface BindingSource {
        Outbox.Binding bindingFor(Session session);
    }

    /**
     * @param pin     where the selected display's signature is remembered (null: no pinning, tests)
     * @param consent whether the employee enabled screenshots (null: allowed, tests)
     */
    public record Options(int sampleSec, int shotSec, IntSupplier displayIndex,
                          float quality, long maxStoreBytes, DisplayTarget pin,
                          java.util.function.BooleanSupplier consent) {
        public Options(int sampleSec, int shotSec, IntSupplier displayIndex, float quality, long maxStoreBytes) {
            this(sampleSec, shotSec, displayIndex, quality, maxStoreBytes, null, null);
        }
    }

    /** What the last screenshot attempt found, in one fixed word plus the reason. */
    public enum ShotState { OFF, IDLE, OK, PAUSED, UNSUPPORTED, DENIED, FAILED }

    private volatile ShotState shotState = ShotState.IDLE;
    private volatile String shotDetail = "no capture attempted yet";

    /** The state of screenshot capture: distinguishes paused, unsupported, denied and failed. */
    public ShotState shotState() {
        return shotState;
    }

    public String shotDetail() {
        return shotDetail;
    }

    private void shot(ShotState state, String detail) {
        shotState = state;
        shotDetail = detail;
        if (state != ShotState.OK && state != ShotState.OFF) {
            lastError = "screenshots " + state.name().toLowerCase() + ": " + detail;
        }
    }

    static final String RECOVERY_MESSAGE =
            "recovered session: collection paused until acknowledged "
                    + "(keyring recover); the interruption gap is not recorded as coverage";

    private final SessionStore store;
    private final BindingSource bindings;
    private final Sensor sensor;
    private final ScreenshotProvider shots;
    private final EvidenceStore evidence;
    private final Options options;
    private final java.util.function.Supplier<String> userId; // storage folder owner

    private ScheduledExecutorService executor;
    private ProcessLock lock;
    private volatile boolean stopped = true;
    private volatile long generation = 0;
    private volatile String preExistingSessionId; // active session found at start(): needs ack
    private volatile boolean startStateUnknown; // session unreadable at start(): check later
    private volatile long lastShotAt = 0;
    private volatile long lastTickAt = 0; // wall clock of the previous collecting tick
    private volatile boolean wasRunning = false;
    private volatile boolean pausedForRecovery = false;
    private volatile String lastError;
    private volatile java.util.function.Consumer<TelemetrySample> sampleListener;
    private java.util.List<com.keyring.collect.probe.Probe> probeList = java.util.List.of();
    private java.util.concurrent.Executor probeExecutor; // null = own single thread
    private java.util.concurrent.ExecutorService ownProbeThread;
    private volatile ProbeRunner probeRunner;
    private volatile Long interruptedSince; // last tick known before an interruption
    private long minFreeBytes = DEFAULT_MIN_FREE_BYTES;
    private java.util.concurrent.Callable<Long> freeSpace;

    public CollectorEngine(SessionStore store, BindingSource bindings, Sensor sensor,
                           ScreenshotProvider shots, EvidenceStore evidence,
                           Options options, java.util.function.Supplier<String> userId) {
        this.store = store;
        this.bindings = bindings;
        this.sensor = sensor;
        this.shots = shots;
        this.evidence = evidence;
        this.options = options;
        this.userId = userId;
    }

    /** Evidence stops below this much free disk, leaving room for session records. */
    static final long DEFAULT_MIN_FREE_BYTES = 100L * 1024 * 1024;
    /** A longer silence between collecting ticks is an interruption. */
    static final long INTERRUPTION_MILLIS = 120_000;

    /** Test seam for low-disk behaviour. */
    void diskLimits(long minFree, java.util.concurrent.Callable<Long> free) {
        this.minFreeBytes = minFree;
        this.freeSpace = free;
    }

    /** Test and assembly seam: optional collectors, run one batch at a time. */
    public synchronized void probes(java.util.List<com.keyring.collect.probe.Probe> probes,
                                    java.util.concurrent.Executor executor) {
        probeList = java.util.List.copyOf(probes);
        probeExecutor = executor;
    }

    /**
     * Receives each telemetry sample after it was stored, so on-device analysis can
     * correlate it with log events. Must not block; exceptions are ignored.
     */
    public void onSample(java.util.function.Consumer<TelemetrySample> listener) {
        this.sampleListener = listener;
    }

    /** Latest status per optional collector. */
    public synchronized java.util.Map<String, String> probeStates() {
        return probeRunner == null ? java.util.Map.of() : probeRunner.states();
    }

    /** Claims collector leadership without scheduling. Tests drive {@link #tickOnce}. */
    public synchronized void start() throws IOException, CollectorBusyException {
        if (!stopped) {
            return;
        }
        EvidenceStore.ensureDir(store.dir());
        lock = ProcessLock.tryAcquire(store.dir().resolve("collector.lock"));
        if (lock == null) {
            throw CollectorBusyException.alreadyRunning(store.dir());
        }
        stopped = false;
        generation++;
        preExistingSessionId = null;
        startStateUnknown = false;
        pausedForRecovery = false;
        lastShotAt = 0;
        lastTickAt = 0;
        wasRunning = false;
        lastError = null;
        interruptedSince = readHeartbeat(store.dir())
                .map(Heartbeat::lastTickEpochMilli).orElse(null);
        java.util.concurrent.Executor runOn = probeExecutor;
        if (runOn == null) {
            ownProbeThread = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "keyring-probe");
                t.setDaemon(true);
                return t;
            });
            runOn = ownProbeThread;
        }
        probeRunner = new ProbeRunner(probeList, runOn);
        try {
            Session s = new com.keyring.agent.AgentService(store).status();
            if (s.isActive()) {
                holdForRecovery(s);
            }
        } catch (IOException e) {
            startStateUnknown = true; // first readable session is treated as unresolved
        }
    }

    /**
     * A session that was already open when this run started is unresolved:
     * write a fresh (unacknowledged) notice so only an acknowledgement given
     * to this run can resume collection.
     */
    private void holdForRecovery(Session s) {
        preExistingSessionId = s.sessionId();
        pausedForRecovery = true;
        lastTickAt = 0;
        wasRunning = false;
        com.keyring.sync.Recovery.clear(store.dir());
        com.keyring.sync.Recovery.noteIfAbsent(store.dir(), s);
        lastError = RECOVERY_MESSAGE;
        writeHeartbeat(interruptedSince == null ? 0L : interruptedSince, s, false);
    }

    /** True while an unresolved session is waiting for the employee. */
    public boolean awaitingRecovery() {
        return !stopped && pausedForRecovery;
    }

    /** Last collection problem, or null. */
    public String lastError() {
        return lastError;
    }

    /** Starts leadership plus the background scheduler (production entry point). */
    public synchronized void startScheduler() throws IOException, CollectorBusyException {
        start();
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "keyring-collect");
            t.setDaemon(true);
            return t;
        });
        long periodMs = Math.max(1, options.sampleSec()) * 1000L;
        final long gen = generation;
        executor.scheduleAtFixedRate(() -> {
            try {
                tickOnce(System.currentTimeMillis(), gen);
            } catch (Exception e) {
                lastError = "tick failed: " + e.getMessage();
            }
        }, 0, periodMs, TimeUnit.MILLISECONDS);
    }

    /** Current generation; ticks carrying an older one are stale and ignored. */
    public long generation() {
        return generation;
    }

    /** Stops scheduling; the in-flight capture (if any) is discarded, never stored. */
    public synchronized void stop() {
        stopped = true;
        generation++; // invalidates any in-flight capture
        if (executor != null) {
            executor.shutdown();
            try {
                executor.awaitTermination(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                executor.shutdownNow();
                executor = null;
            }
        }
        if (ownProbeThread != null) {
            ownProbeThread.shutdownNow(); // an unfinished reading is discarded
            ownProbeThread = null;
        }
        writeHeartbeat(lastTickAt, null, true);
        closeLock();
    }

    public boolean isRunning() {
        return !stopped;
    }

    /** One collection step. Test-visible: pass explicit timestamps, no waiting. */
    public void tickOnce(long now, long gen) {
        if (stopped || gen != generation) {
            return; // stale tick (previous generation)
        }
        Session session;
        try {
            session = new com.keyring.agent.AgentService(store).status();
        } catch (IOException e) {
            lastError = "cannot read session: " + e.getMessage();
            writeHeartbeat(now, null, false);
            return;
        }
        if (startStateUnknown) {
            startStateUnknown = false;
            if (session.isActive()) {
                holdForRecovery(session);
            }
        }
        if (preExistingSessionId != null && (!session.isActive()
                || !session.sessionId().equals(preExistingSessionId))) {
            preExistingSessionId = null; // closed or replaced: nothing left to recover
            pausedForRecovery = false;
            lastError = null;
        }
        // Suspend, hibernation, a stalled process or a clock jump: time passed
        // that nobody observed, so the employee must acknowledge before more
        // monitoring happens.
        long limit = Math.max(INTERRUPTION_MILLIS, 3000L * options.sampleSec());
        if (wasRunning && session.isActive() && lastTickAt > 0 && now - lastTickAt > limit) {
            interruptedSince = lastTickAt;
            preExistingSessionId = session.sessionId();
            holdForRecovery(session);
        }
        if (now < lastShotAt) {
            lastShotAt = now; // clock moved backwards: do not stall the schedule
        }
        Outbox.Binding binding = safeBinding(session);
        boolean collectable = session.state() == com.keyring.agent.SessionState.RUNNING
                && binding != null && binding.bound();
        if (collectable && session.sessionId().equals(preExistingSessionId)) {
            // Unfinished session from before this collector run: pause until
            // the employee explicitly acknowledges the interruption.
            com.keyring.sync.Recovery.Notice notice =
                    com.keyring.sync.Recovery.pending(store.dir());
            if (notice == null || !session.sessionId().equals(notice.sessionId())) {
                com.keyring.sync.Recovery.noteIfAbsent(store.dir(), session);
                notice = com.keyring.sync.Recovery.pending(store.dir());
            }
            if (notice != null && session.sessionId().equals(notice.sessionId())
                    && notice.acknowledged()) {
                // Acknowledged during this run: consume and resume.
                com.keyring.sync.Recovery.clear(store.dir());
                preExistingSessionId = null;
                pausedForRecovery = false;
                lastError = null;
                session = recordAcknowledgement(session);
            } else {
                wasRunning = false;
                pausedForRecovery = true;
                lastError = RECOVERY_MESSAGE;
                writeHeartbeat(now, session, false);
                return;
            }
        }
        if (!collectable) {
            wasRunning = false; // restart the screenshot clock on next RUNNING entry
            if (session.isActive() && (binding == null || !binding.bound())) {
                lastError = "session unbound (not signed in, no membership, or offline "
                        + "authorization expired): not collecting";
            }
            writeHeartbeat(now, session, false);
            return;
        }
        if (!wasRunning) {
            lastShotAt = now; // entering RUNNING: first capture after a full interval
            wasRunning = true;
        }
        lastTickAt = now;
        String blocked = cannotStore();
        if (blocked != null) {
            lastError = blocked;
        } else {
            sample(session, now, gen);
            maybeCapture(session, now, gen, binding);
            Session interval = session;
            probeRunner.runDue(session.sessionId(), now, observation -> {
                commitWhileRunning(interval, gen,
                        () -> evidence.appendObservation(observation));
            });
        }
        writeHeartbeat(now, session, false);
    }

    /** Puts the gap on the session record so it is visible wherever the session is. */
    private Session recordAcknowledgement(Session session) {
        String since = interruptedSince == null || interruptedSince <= 0 ? "an unknown time"
                : java.time.Instant.ofEpochMilli(interruptedSince).toString();
        interruptedSince = null;
        try {
            return new com.keyring.agent.AgentService(store).noteEvent(session.sessionId(),
                    "RECOVERY_ACK", "collection interrupted after " + since
                            + "; the gap was not recorded");
        } catch (IOException | com.keyring.agent.AgentException e) {
            lastError = "cannot note the interruption on the session: " + e.getMessage();
            return session;
        }
    }

    /** Why evidence cannot be stored right now, or null. Checked before reading. */
    private String cannotStore() {
        try {
            long used = evidence.storageBytes();
            if (used >= options.maxStoreBytes()) {
                return "local evidence limit reached (" + used + " bytes); not collecting "
                        + "until pending records are uploaded";
            }
            long free = freeSpace != null ? freeSpace.call() : evidence.usableSpace();
            if (free < minFreeBytes) {
                return "disk almost full (" + free / 1048576 + " MB free); not collecting";
            }
            evidence.ensureWritable();
            return null;
        } catch (Exception e) {
            return "cannot store evidence: " + e.getMessage();
        }
    }

    private Outbox.Binding safeBinding(Session session) {
        try {
            return bindings.bindingFor(session);
        } catch (Exception e) {
            lastError = "binding check failed: " + e.getMessage();
            return null;
        }
    }

    private void sample(Session session, long now, long gen) {
        Sensor.Reading reading;
        try {
            reading = sensor.read();
        } catch (Exception e) {
            reading = new Sensor.Reading(null, null, null, "sensor threw: " + e.getMessage());
        }
        if (reading == null) {
            reading = new Sensor.Reading(null, null, null, "sensor returned nothing");
        }
        Long used = (reading.memTotalBytes() != null && reading.memAvailBytes() != null)
                ? reading.memTotalBytes() - reading.memAvailBytes() : null;
        TelemetrySample sample = new TelemetrySample(UUID.randomUUID().toString(),
                session.sessionId(), now, reading.cpuLoad01(),
                reading.memTotalBytes(), reading.memAvailBytes(), used, reading.error());
        try {
            if (!commitWhileRunning(session, gen, () -> evidence.appendSample(sample))) {
                lastError = "sample discarded: session changed or collector stopped";
                return;
            }
            java.util.function.Consumer<TelemetrySample> listener = sampleListener;
            if (listener != null) {
                try {
                    listener.accept(sample);
                } catch (RuntimeException ignored) {
                    // Analysis must never disturb collection.
                }
            }
            if (reading.error() != null
                    && (reading.cpuLoad01() != null || reading.memTotalBytes() != null)) {
                lastError = "partial reading: " + reading.error();
            } else if (reading.cpuLoad01() == null && reading.memTotalBytes() == null) {
                lastError = "reading unavailable: " + reading.error();
            }
        } catch (IOException e) {
            lastError = "cannot store sample: " + e.getMessage();
        }
    }

    private void maybeCapture(Session session, long now, long gen, Outbox.Binding binding) {
        if (options.consent() != null && !options.consent().getAsBoolean()) {
            shot(ShotState.OFF, "screenshots are off (enable: keyring screenshots on)");
            return; // nothing is captured, probed or scheduled without the employee's consent
        }
        long intervalMs = Math.max(1, options.shotSec()) * 1000L;
        if (now - lastShotAt < intervalMs) {
            return;
        }
        lastShotAt = now; // one attempt per interval, whatever the outcome
        int displayIndex = options.displayIndex().getAsInt();
        List<ScreenshotProvider.Display> displays;
        try {
            ScreenshotProvider.Probe probe = shots.probe();
            if (probe.status() != ScreenshotProvider.Outcome.OK) {
                shot(ShotState.valueOf(probe.status().name()), probe.error() == null ? "no detail" : probe.error());
                return;
            }
            displays = probe.displays();
        } catch (Exception e) {
            shot(ShotState.FAILED, "display probe failed: " + e.getMessage());
            return;
        }
        boolean auto = displayIndex < 0;
        ScreenshotProvider.Display chosen;
        String pinned = null;
        if (auto) {
            // Automatic: exactly ONE display, the primary one, detected now (never several, never pinned: if the primary changes, the new primary is the one display captured).
            if (displays.isEmpty()) {
                shot(ShotState.PAUSED, "no display detected; nothing is captured");
                return;
            }
            chosen = displays.get(0);
            for (ScreenshotProvider.Display d : displays) {
                if (d.primary()) {
                    chosen = d;
                    break;
                }
            }
            displayIndex = chosen.index();
        } else {
            if (displayIndex >= displays.size()) {
                // The selected display is gone. Never fall back to another one: pause and say so.
                shot(ShotState.PAUSED, "selected display " + displayIndex + " is not present (have " + displays.size()
                        + "); no other display is captured instead; select a display again, or use automatic detection (keyring screenshots display auto)");
                return;
            }
            chosen = displays.get(displayIndex);
            pinned = options.pin() == null ? null : options.pin().signature();
            if (pinned != null && !pinned.equals(chosen.signature())) {
                shot(ShotState.PAUSED, "display " + displayIndex + " is no longer the one you selected (was " + pinned
                        + ", now " + chosen.signature() + "); capture is paused until it matches or you select again");
                return;
            }
        }
        ScreenshotProvider.Capture capture;
        try {
            capture = shots.capture(chosen);
        } catch (Exception e) {
            shot(ShotState.FAILED, "capture threw: " + e.getMessage());
            return;
        }
        if (capture == null) {
            shot(ShotState.FAILED, "no capture result");
            return;
        }
        if (capture.outcome() != ScreenshotProvider.Outcome.OK || capture.imageBytes() == null) {
            shot(capture.outcome() == ScreenshotProvider.Outcome.OK ? ShotState.FAILED
                    : ShotState.valueOf(capture.outcome().name()), capture.error() == null ? "no detail" : capture.error());
            return; // never store a blank/error image as evidence
        }
        String invalid = invalidFrame(capture);
        if (invalid != null) {
            shot(ShotState.FAILED, "invalid frame discarded: " + invalid);
            return;
        }
        if (stopped || gen != generation) {
            lastError = "capture discarded: collector stopped mid-capture";
            return; // stale in-flight result, post-cutoff
        }
        String uid = userId.get();
        if (uid == null || uid.isBlank()) {
            lastError = "capture discarded: signed out before capture completed";
            return;
        }
        try {
            long current = evidence.storageBytes();
            if (current + capture.imageBytes().length > options.maxStoreBytes()) {
                shot(ShotState.FAILED, "local evidence limit reached (" + current + " bytes); "
                        + "capture skipped, upload with keyring upload to free space");
                return;
            }
            String path = uid + "/" + session.sessionId() + "/" + capture.id() + ".jpg";
            ScreenshotProvider.Capture done = capture;
            if (!commitWhileRunning(session, gen,
                    () -> evidence.storeCapture(session.sessionId(), done, path))) {
                lastError = "capture discarded: session changed during capture";
                return;
            }
            if (!auto && pinned == null && options.pin() != null) {
                try {
                    options.pin().pin(chosen.signature()); // the first capture after a selection pins it
                } catch (IOException e) {
                    lastError = "cannot remember the selected display: " + e.getMessage();
                }
            }
            shot(ShotState.OK, "captured display " + displayIndex + (auto ? " (automatic: primary display, " : " (") + chosen.signature() + ")");
        } catch (IOException e) {
            shot(ShotState.FAILED, "cannot store capture: " + e.getMessage());
        }
    }

    /** Why a frame must not become evidence, or null: empty, not a JPEG, or a checksum that does not match. */
    static String invalidFrame(ScreenshotProvider.Capture c) {
        byte[] b = c.imageBytes();
        if (b.length < 4) {
            return "empty image";
        }
        if ((b[0] & 0xff) != 0xff || (b[1] & 0xff) != 0xd8) {
            return "not a JPEG";
        }
        if (c.widthPx() <= 0 || c.heightPx() <= 0) {
            return "no dimensions";
        }
        if (c.sha256Hex() == null || !c.sha256Hex().equals(RobotScreenshots.sha256Hex(b))) {
            return "checksum does not match the image bytes";
        }
        return null;
    }

    private interface Write {
        void run() throws IOException;
    }

    /**
     * Stores evidence only if the session is still the same uninterrupted
     * RUNNING interval it was when the reading began. The check and the write
     * share the session lock, so a break or clock-out is ordered strictly
     * before or after them, never in between.
     */
    private boolean commitWhileRunning(Session before, long gen, Write write)
            throws IOException {
        try {
            return store.withLock(() -> {
                try {
                    Session now = new com.keyring.agent.AgentService(store).status();
                    if (stopped || gen != generation
                            || now.state() != com.keyring.agent.SessionState.RUNNING
                            || !now.sessionId().equals(before.sessionId())
                            || now.events().size() != before.events().size()) {
                        return false;
                    }
                    write.run();
                    return true;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    // ---- leadership + heartbeat ----

    private void closeLock() {
        if (lock != null) {
            lock.close();
            lock = null;
        }
    }

    private void writeHeartbeat(long now, Session session, boolean stopping) {
        try {
            String json = "{\"running\":" + (!stopped && !stopping)
                    + ",\"pid\":" + ProcessHandle.current().pid()
                    + ",\"startedAt\":" + System.currentTimeMillis()
                    + ",\"lastTick\":" + now
                    + ",\"sessionId\":" + q(session == null ? null : session.sessionId())
                    + ",\"lastError\":" + q(lastError) + "}";
            Path hb = store.dir().resolve("collector.json");
            com.keyring.util.Durable.write(hb, json);
        } catch (IOException ignored) {
            // Heartbeat is best effort; collection state stays on disk regardless.
        }
    }

    /** Reads another (or this) process's heartbeat; empty when absent/corrupt. */
    public static java.util.Optional<Heartbeat> readHeartbeat(Path homeDir) {
        Path hb = homeDir.resolve("collector.json");
        try {
            if (!Files.isRegularFile(hb)) {
                return java.util.Optional.empty();
            }
            String json = Files.readString(hb, StandardCharsets.UTF_8);
            boolean running = json.contains("\"running\":true");
            long pid = Long.parseLong(req(json, "pid"));
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            boolean locked = ProcessLock.isHeld(homeDir.resolve("collector.lock"));
            return java.util.Optional.of(new Heartbeat(running && alive && locked, pid,
                    lng(req(json, "lastTick")), req(json, "sessionId"), req(json, "lastError")));
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
    }

    public record Heartbeat(boolean active, long pid, Long lastTickEpochMilli,
                            String sessionId, String lastError) {}

    private static String q(String v) {
        return com.keyring.util.JsonOut.quote(v);
    }

    private static String req(String json, String key) {
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return null;
        }
        int s = i + k.length();
        while (s < json.length() && Character.isWhitespace(json.charAt(s))) {
            s++;
        }
        if (s < json.length() && json.charAt(s) == '"') {
            int e = json.indexOf('"', s + 1);
            return e < 0 ? null : json.substring(s + 1, e);
        }
        int e = s;
        while (e < json.length() && ",}".indexOf(json.charAt(e)) < 0) {
            e++;
        }
        String tok = json.substring(s, e).trim();
        return "null".equals(tok) ? null : tok;
    }

    private static Long lng(String v) {
        try {
            return v == null ? null : Long.valueOf(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
