package com.keyring.daemon;

import com.keyring.agent.AgentException;
import com.keyring.agent.Session;
import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Json;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseClient;
import com.keyring.collect.CollectorBusyException;
import com.keyring.collect.CollectorEngine;
import com.keyring.sync.AppContext;
import com.keyring.sync.Recovery;
import com.keyring.sync.Retrieval;
import com.keyring.sync.SyncWorker;
import com.keyring.sync.Uploader;
import com.keyring.util.JsonOut;
import com.keyring.util.ProcessLock;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import jdk.net.ExtendedSocketOptions;
import jdk.net.UnixDomainPrincipal;

/**
 * The long-running employee agent: the one process per local profile that
 * owns the collector and serves UI/CLI clients over a private local socket.
 * It runs as the signed-in OS user inside that user's desktop session.
 */
public final class AgentDaemon implements AutoCloseable {
    /** Builds the collector; tests substitute synthetic sensors and displays. */
    public interface EngineFactory {
        CollectorEngine create(AppContext ctx) throws IOException;
    }

    /** Another agent already serves this profile. */
    public static final class AlreadyRunning extends IOException {
        AlreadyRunning(String message) {
            super(message);
        }
    }

    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final int MAX_CONNECTIONS = 16;
    private static final long REQUEST_READ_TIMEOUT_MILLIS = 5_000;

    private final AppContext ctx;
    private volatile TaskCommands taskCommands;
    private final long startedAt = System.currentTimeMillis();
    private final CountDownLatch stopRequested = new CountDownLatch(1);
    private final Semaphore connections = new Semaphore(MAX_CONNECTIONS);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timeouts =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "keyring-agent-timeout");
                t.setDaemon(true);
                return t;
            });

    private ProcessLock instanceLock;
    private CollectorEngine engine;
    private SyncWorker sync;
    private com.keyring.sync.LiveSync live;
    private com.keyring.sync.LiveEvidence liveEvidence;
    private com.keyring.analysis.AnalysisWorker analysis;
    private com.keyring.activity.ActivityWorker activity;
    private ServerSocketChannel server;
    private Path socket;
    private Thread acceptor;
    private boolean closed;

    private AgentDaemon(AppContext ctx) {
        this.ctx = ctx;
    }

    public static AgentDaemon start(AppContext ctx, EngineFactory engines)
            throws IOException, CollectorBusyException {
        return start(ctx, engines, SyncWorker.Policy.standard());
    }

    public static AgentDaemon start(AppContext ctx, EngineFactory engines,
                                    SyncWorker.Policy syncPolicy)
            throws IOException, CollectorBusyException {
        AgentDaemon d = new AgentDaemon(ctx);
        try {
            d.sync = new SyncWorker(ctx, syncPolicy);
            d.open(engines);
            return d;
        } catch (IOException | CollectorBusyException | RuntimeException e) {
            d.close();
            throw e;
        }
    }

    private void open(EngineFactory engines) throws IOException, CollectorBusyException {
        Path home = ctx.store().dir();
        protectDirectory(home);
        instanceLock = ProcessLock.tryAcquire(home.resolve("daemon.lock"));
        if (instanceLock == null) {
            throw new AlreadyRunning("a KeyRing agent is already running for " + home);
        }
        engine = engines.create(ctx);
        engine.startScheduler(); // refuses while a foreground "keyring collect" owns the profile
        analysis = new com.keyring.analysis.AnalysisWorker(ctx.store(), ctx.monitoring(), ctx.evidence(),
                com.keyring.analysis.LogSources.forConfig(ctx.config()),
                s -> ctx.collectionBinding(s).bound(), com.keyring.analysis.AnalysisOptions.defaults(),
                ctx.config() == null ? 256L * 1024 * 1024 : ctx.config().maxStoreBytes(),
                System::currentTimeMillis, System::nanoTime);
        com.keyring.auth.SupabaseConfig cfg = ctx.config();
        int thresholdSec = cfg == null ? 300 : cfg.idleThresholdSec();
        int sampleSec = cfg == null ? 2 : cfg.activitySampleSec();
        activity = new com.keyring.activity.ActivityWorker(ctx.store(), ctx.activity(), ctx.apps(), ctx.domains(),
                ctx.domainTracker(), cfg == null ? java.util.Set.of("google-chrome", "chromium", "chromium-browser")
                : cfg.browsers(), cfg == null ? "allowlist" : cfg.domainNames(),
                cfg == null ? java.util.Set.of() : cfg.activityDomains(), ctx.evidence(),
                () -> com.keyring.activity.IdleSources.detect(System.getProperty("os.name", ""), System.getenv(),
                        cfg == null ? null : cfg.idleCommand(), com.keyring.activity.IdleSources.processRunner()),
                () -> com.keyring.activity.AppSources.detect(System.getProperty("os.name", ""), System.getenv(),
                        com.keyring.activity.IdleSources.processRunner()),
                cfg == null ? "allowlist" : cfg.appNames(), cfg == null ? java.util.Set.of() : cfg.activityApps(),
                s -> ctx.collectionBinding(s).bound(), thresholdSec * 1000L, sampleSec * 1000L,
                cfg == null ? 256L * 1024 * 1024 : cfg.maxStoreBytes(),
                System::currentTimeMillis, System::nanoTime);
        socket = AgentSocket.path(home);
        Files.deleteIfExists(socket); // stale: we hold the instance lock
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        try {
            Files.setPosixFilePermissions(socket, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Windows: the directory ACL restricts access.
        }
        acceptor = new Thread(this::acceptLoop, "keyring-agent-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        // Before any upload: a window left by a crash is finalized, and a closing session
        // finalizes its analysis before its pending-upload record exists.
        analysis.recoverLeftovers();
        ctx.onSessionClosed(done -> {
            analysis.finalizeSession(done);
            activity.finalizeSession(done);
            new com.keyring.activity.RatingService(ctx.store().dir(), ctx.evidence(),
                    ctx.config() == null ? "employee" : ctx.config().role()).finalizeSession(done);
        });
        engine.onSample(analysis::onSample);
        analysis.start();
        activity.start();
        live = com.keyring.sync.LiveSync.of(ctx);
        live.start();
        liveEvidence = com.keyring.sync.LiveEvidence.of(ctx);
        liveEvidence.start();
        sync.start();
        workers.execute(() -> ctx.auth().current()); // load a stored sign-in early
        // After the socket is up: a locked keyring must not delay start-up.
        workers.execute(this::migrateStorage);
    }

    /**
     * Encrypts records from earlier versions (atomic per file, so it is safe
     * beside the collector). Failure leaves old records untouched.
     */
    private void migrateStorage() {
        try {
            System.out.println("storage: " + ctx.migrateStorage());
        } catch (IOException e) {
            System.out.println("storage: existing records left as they are: " + e.getMessage());
        }
    }

    /** Owner-only profile directory: POSIX mode, or a verified single-owner ACL on Windows. */
    private static void protectDirectory(Path home) throws IOException {
        com.keyring.platform.ProfileAccess.secureDirectory(home);
    }

    public void awaitShutdown() throws InterruptedException {
        stopRequested.await();
    }

    public void requestShutdown() {
        stopRequested.countDown();
    }

    private void acceptLoop() {
        while (server.isOpen()) {
            try {
                SocketChannel client = server.accept();
                if (!connections.tryAcquire()) {
                    client.close();
                    continue;
                }
                workers.execute(() -> serve(client));
            } catch (IOException e) {
                if (!server.isOpen()) {
                    return;
                }
            }
        }
    }

    private void serve(SocketChannel client) {
        try (client) {
            if (!sameUser(client)) {
                return;
            }
            ScheduledFuture<?> guard = timeouts.schedule(() -> {
                try {
                    client.close();
                } catch (IOException ignored) {
                    // Closing is the goal.
                }
            }, REQUEST_READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            String line;
            try {
                line = Wire.readLine(client, MAX_REQUEST_BYTES);
            } finally {
                guard.cancel(false);
            }
            Map<String, Object> reply = handle(line);
            Wire.writeLine(client, JsonOut.write(reply));
            if (Boolean.TRUE.equals(reply.get("shutdown"))) {
                requestShutdown();
            }
        } catch (IOException ignored) {
            // Client went away; the agent is unaffected.
        } finally {
            connections.release();
        }
    }

    /** Peer-credential check where the OS offers it (Linux, macOS). */
    private boolean sameUser(SocketChannel client) {
        try {
            UnixDomainPrincipal peer = client.getOption(ExtendedSocketOptions.SO_PEERCRED);
            return peer.user().equals(Files.getOwner(ctx.store().dir()));
        } catch (UnsupportedOperationException e) {
            return true; // Windows: the owner-only directory is the boundary.
        } catch (IOException e) {
            return false;
        }
    }

    private Map<String, Object> handle(String line) {
        try {
            Map<String, Object> req = Json.obj(Json.parse(line), "request");
            return dispatch(String.valueOf(req.get("cmd")), req);
        } catch (AgentException e) {
            return fail(3, e.getMessage());
        } catch (CollectorBusyException e) {
            return fail(3, e.getMessage());
        } catch (ConfigException | AuthException e) {
            return fail(4, e.getMessage());
        } catch (IOException e) {
            return fail(1, e.getMessage());
        } catch (RuntimeException e) {
            return fail(1, "agent error: " + e);
        }
    }

    private Map<String, Object> dispatch(String cmd, Map<String, Object> req)
            throws AgentException, ConfigException, AuthException, IOException,
            CollectorBusyException {
        if (cmd.endsWith("-set") && Boolean.TRUE.equals(req.get("enabled"))) {
            // Same refusal as the CLI, for every client of the control channel (window included).
            String feature = cmd.substring(0, cmd.length() - "-set".length());
            String reason = com.keyring.platform.PlatformCapabilities.refusal(
                    com.keyring.platform.HostOs.current(), feature);
            if (reason != null) {
                return fail(2, feature + " " + reason + ". Nothing was turned on and no consent was recorded.");
            }
        }
        switch (cmd) {
            case "ping":
                return ok("running", Map.of("pid", ProcessHandle.current().pid(),
                        "startedAt", startedAt));
            case "status":
                return ok("ok", status());
            case "clock-in": {
                String ws = Json.str(req, "workspace");
                Session s = ctx.agent().clockIn(ws, ctx.employeeFor(ws == null ? "" : ws.trim()));
                analysis.wake(); // baseline at clock-in, not up to a poll later
                activity.wake();
                return ok("clocked in: session " + s.sessionId() + " workspace "
                        + s.workspaceCode() + (s.employeeId() == null
                        ? " (local-only: not signed in)" : ""), Map.of());
            }
            case "tasks":
                return tasksCommands().list();
            case "task-detail":
                return tasksCommands().detail(Json.str(req, "taskId"));
            case "task-start":
                return tasksCommands().start(Json.str(req, "taskId"));
            case "task-stop":
                return tasksCommands().stop();
            case "break": {
                Session s = ctx.agent().startBreak(Json.str(req, "reason"));
                return ok("on break: " + s.breakReason() + " (collection paused)", Map.of());
            }
            case "resume": {
                Session s = ctx.agent().resume();
                analysis.wake();
                activity.wake();
                return ok("resumed: session " + s.sessionId()
                        + (unacknowledged(s)
                        ? " (collection still paused: run keyring recover)" : ""), Map.of());
            }
            case "clock-out": {
                Session s = ctx.agent().clockOut(); // local only: never waits on the network
                sync.wake();
                return ok("clocked out: session " + s.sessionId() + " (local closure)", Map.of());
            }
            case "recover":
                return recover();
            case "upload":
                return upload(Json.str(req, "session"));
            case "monitor-disclosure": {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("text", com.keyring.analysis.LogSources.disclosure(ctx.config()));
                d.put("version", com.keyring.analysis.MonitoringSettings.disclosureVersion());
                return ok("disclosure", d);
            }
            case "monitor-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    // Consent is only valid for the exact text that was shown.
                    if (!com.keyring.analysis.MonitoringSettings.disclosureVersion()
                            .equals(Json.str(req, "disclosure"))) {
                        return fail(2, "log monitoring is enabled only after its disclosure is shown "
                                + "and accepted (keyring monitor on)");
                    }
                    java.util.Set<String> sources = com.keyring.analysis.LogSources.configuredSources(ctx.config());
                    if (sources.isEmpty()) {
                        return fail(2, "no log source is configured (logs.sources)");
                    }
                    ctx.monitoring().enable(sources, System.currentTimeMillis());
                    analysis.wake();
                    return ok("log monitoring is ON for " + String.join(", ", sources)
                            + ". It reads logs only while a session is running.", Map.of());
                }
                ctx.monitoring().disable(System.currentTimeMillis());
                analysis.wake();
                return ok("log monitoring is OFF. Nothing more is read.", Map.of());
            }
            case "activity-disclosure": {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("text", activityDisclosure());
                d.put("version", com.keyring.activity.ActivitySettings.DISCLOSURE_VERSION);
                return ok("disclosure", d);
            }
            case "activity-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    // Consent is only valid for the exact text that was shown.
                    if (!com.keyring.activity.ActivitySettings.DISCLOSURE_VERSION.equals(Json.str(req, "disclosure"))) {
                        return fail(2, "activity monitoring is enabled only after its disclosure is shown "
                                + "and accepted (keyring activity on)");
                    }
                    ctx.activity().enable(System.currentTimeMillis());
                    activity.wake();
                    return ok("activity monitoring is ON (idle time and input recency). It measures only while a "
                            + "session is running.", Map.of());
                }
                ctx.activity().disable();
                activity.wake();
                return ok("activity monitoring is OFF. Nothing more is measured.", Map.of());
            }
            case "domain-report": {
                // From the browser extension through the native-messaging host, over this private socket.
                // Accepted only while domain consent is on; validated as a bare domain; kept in memory only.
                if (!ctx.domains().allowed()) {
                    return ok("ignored: browser domain monitoring is off", Map.of("accepted", false));
                }
                String why = ctx.domainTracker().accept(Boolean.TRUE.equals(req.get("focused")),
                        Json.str(req, "domain"), Json.str(req, "reason"));
                return why == null ? ok("accepted", Map.of("accepted", true))
                        : ok("refused: " + why, Map.of("accepted", false));
            }
            case "screenshots-disclosure": {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("text", screenshotsDisclosure(ctx));
                d.put("version", ctx.screenshots().version());
                return ok("disclosure", d);
            }
            case "screenshots-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    if (!ctx.screenshots().version().equals(Json.str(req, "disclosure"))) {
                        return fail(2, "screenshots are enabled only after their disclosure is shown "
                                + "and accepted (keyring screenshots on)");
                    }
                    ctx.screenshots().enable(System.currentTimeMillis());
                    int shown = com.keyring.collect.Collectors.displayTarget(ctx).get();
                    return ok("screenshots are ON for " + (shown < 0 ? "the primary display (automatic)" : "display " + shown)
                            + ". They are captured only while a session is running.", Map.of());
                }
                ctx.screenshots().disable();
                return ok("screenshots are OFF. Nothing more is captured.", Map.of());
            }
            case "live-evidence-disclosure":
            case "live-screenshots-disclosure": {
                boolean ev = cmd.startsWith("live-evidence");
                Map<String, Object> dd = new LinkedHashMap<>();
                dd.put("text", ev ? com.keyring.activity.ActivitySettings.liveEvidenceDisclosure() : com.keyring.activity.ActivitySettings.liveScreenshotsDisclosure());
                dd.put("version", (ev ? ctx.liveEvidence() : ctx.liveScreenshots()).version());
                return ok("disclosure", dd);
            }
            case "live-evidence-set":
            case "live-screenshots-set": {
                boolean ev = cmd.startsWith("live-evidence");
                com.keyring.activity.ActivitySettings st = ev ? ctx.liveEvidence() : ctx.liveScreenshots();
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    if (!st.version().equals(Json.str(req, "disclosure"))) {
                        return fail(2, (ev ? "live evidence" : "live screenshots") + " is enabled only after its disclosure is shown and accepted (keyring "
                                + (ev ? "live-evidence" : "live-screenshots") + " on)");
                    }
                    st.enable(System.currentTimeMillis());
                    liveEvidence.wake();
                    return ok((ev ? "live evidence" : "live screenshots") + " is ON. It applies from your next clock-in.", Map.of());
                }
                st.disable();
                liveEvidence.wake();
                return ok((ev ? "live evidence" : "live screenshots") + " is OFF. Nothing more is sent live on this path; evidence still uploads after clock-out.", Map.of());
            }
            case "live-disclosure": {
                Map<String, Object> dd = new LinkedHashMap<>();
                dd.put("text", com.keyring.activity.ActivitySettings.liveDisclosure());
                dd.put("version", ctx.live().version());
                return ok("disclosure", dd);
            }
            case "live-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    if (!ctx.live().version().equals(Json.str(req, "disclosure"))) {
                        return fail(2, "live updates are enabled only after their disclosure is shown "
                                + "and accepted (keyring live on)");
                    }
                    ctx.live().enable(System.currentTimeMillis());
                    live.wake();
                    return ok("live updates are ON. They apply from your next clock-in, and send only start, break, resume and finish.", Map.of());
                }
                ctx.live().disable();
                live.wake();
                return ok("live updates are OFF. Nothing more is sent while a session runs.", Map.of());
            }
            case "domains-disclosure": {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("text", domainsDisclosure(ctx.config()));
                d.put("version", ctx.domains().version());
                return ok("disclosure", d);
            }
            case "domains-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    if (!ctx.domains().version().equals(Json.str(req, "disclosure"))) {
                        return fail(2, "browser domain monitoring is enabled only after its disclosure is shown "
                                + "and accepted (keyring domains on)");
                    }
                    ctx.domains().enable(System.currentTimeMillis());
                    activity.wake();
                    return ok("browser domain monitoring is ON. It needs application monitoring and the registered "
                            + "browser extension; it records only while a session is running.", Map.of());
                }
                ctx.domains().disable();
                ctx.domainTracker().clear();
                activity.wake();
                return ok("browser domain monitoring is OFF. Nothing more is recorded.", Map.of());
            }
            case "apps-disclosure": {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("text", appsDisclosure(ctx.config()));
                d.put("version", ctx.apps().version());
                return ok("disclosure", d);
            }
            case "apps-set": {
                if (Boolean.TRUE.equals(req.get("enabled"))) {
                    if (!ctx.apps().version().equals(Json.str(req, "disclosure"))) {
                        return fail(2, "application monitoring is enabled only after its disclosure is shown "
                                + "and accepted (keyring apps on)");
                    }
                    ctx.apps().enable(System.currentTimeMillis());
                    activity.wake();
                    return ok("application monitoring is ON. It records the foreground application only while a "
                            + "session is running.", Map.of());
                }
                ctx.apps().disable();
                activity.wake();
                return ok("application monitoring is OFF. Nothing more is recorded.", Map.of());
            }
            case "fetch-shot":
                return ok(Retrieval.fetch(ctx, Json.str(req, "shotId"), Json.str(req, "out")),
                        Map.of());
            case "auth-set":
                return signIn(req);
            case "logout":
                ctx.auth().clear();
                ctx.memberships().clear();
                return ok("signed out locally. Pending uploads are kept.", Map.of());
            case "set-display": {
                if ("auto".equals(req.get("index")) || "auto".equals(req.get("mode"))) {
                    com.keyring.collect.Collectors.displayTarget(ctx).setAuto();
                    return ok("display target: automatic (the primary display, detected at every capture). If you had accepted the screenshot text for another mode, "
                            + "it must be acknowledged again (keyring screenshots on).", Map.of());
                }
                if (!(req.get("index") instanceof Number n)) {
                    return fail(2, "display index must be a number, or \"auto\"");
                }
                com.keyring.collect.Collectors.displayTarget(ctx).set(n.intValue());
                return ok("display target: display-" + n.intValue()
                        + " (used from the next capture)", Map.of());
            }
            case "shutdown": {
                Map<String, Object> reply = ok("agent stopping", Map.of());
                reply.put("shutdown", true);
                return reply;
            }
            default:
                return fail(2, "unknown agent command: " + cmd);
        }
    }

    private Map<String, Object> status() throws IOException {
        Map<String, Object> data = StatusReport.build(ctx);
        Map<String, Object> agent = new LinkedHashMap<>();
        agent.put("pid", ProcessHandle.current().pid());
        agent.put("startedAt", startedAt);
        data.put("agent", agent);
        data.put("activeTask", tasksCommands().activeTask(ctx.agent().status()));
        try {
            data.put("tracked", ctx.agent().tracked(System.currentTimeMillis(), java.time.ZoneId.systemDefault()).toMap());
        } catch (IOException e) {
            data.put("tracked", null);
        }
        data.put("sync", sync.status());
        data.put("collectors", engine.probeStates());
        data.put("analysis", analysis.status());
        Map<String, Object> act = new LinkedHashMap<>(activity.status());
        act.put("screenshotsEnabled", ctx.screenshots().allowed());
        act.put("screenshotsRenewal", ctx.screenshots().renewalRequired());
        act.put("liveEnabled", ctx.live().allowed());
        act.put("liveRenewal", ctx.live().renewalRequired());
        act.put("liveEvidenceEnabled", ctx.liveEvidence().allowed());
        act.put("liveScreenshotsEnabled", ctx.liveScreenshots().allowed());
        data.put("activity", act);
        data.put("live", live == null ? null : live.status().toMap());
        data.put("liveEvidence", liveEvidence == null ? null : liveEvidence.status().toMap());
        try {
            String lr = ctx.evidence().readLastRating();
            data.put("lastRating", lr == null ? null : com.keyring.activity.RatingEngine.Rating.fromJson(lr).summary());
        } catch (IOException e) {
            data.put("lastRating", null);
        }
        data.put("screenshotState", engine == null ? "unknown" : engine.shotState().name().toLowerCase());
        data.put("screenshotDetail", engine == null ? null : engine.shotDetail());
        data.put("displayIndex", com.keyring.collect.Collectors.displayTarget(ctx).get());
        return data;
    }

    private boolean unacknowledged(Session s) {
        Recovery.Notice notice = Recovery.pending(ctx.store().dir());
        return notice != null && s.sessionId().equals(notice.sessionId())
                && !notice.acknowledged();
    }

    /** The task commands, built on first use (they need the sign-in, which may not exist when the agent starts). */
    private TaskCommands tasksCommands() {
        TaskCommands t = taskCommands;
        if (t == null) {
            synchronized (this) {
                t = taskCommands;
                if (t == null) {
                    com.keyring.tasks.TaskBoard board = new com.keyring.tasks.TaskBoard(ctx.config() == null
                            ? new com.keyring.tasks.TaskBoard.Remote() {
                                private java.io.IOException off() { return new java.io.IOException("the server is not configured (keyring.properties)"); }
                                @Override public List<Map<String, Object>> list(String w, String e) throws java.io.IOException { throw off(); }
                                @Override public Map<String, Object> detail(String id) throws java.io.IOException { throw off(); }
                                @Override public Map<String, Object> time(String id) throws java.io.IOException { throw off(); }
                            }
                            : new com.keyring.tasks.SupabaseTaskRemote(ctx.config(), ctx.auth()));
                    t = new TaskCommands(ctx.agent(), board,
                            () -> {
                                AuthState login = ctx.auth().current();
                                return login == null ? List.of() : ctx.memberships().load(login.userId());
                            },
                            ctx::employeeFor,
                            () -> {
                                analysis.wake();
                                activity.wake();
                            });
                    taskCommands = t;
                }
            }
        }
        return t;
    }

    private Map<String, Object> recover() throws IOException {
        if (ctx.protector() != null) {
            ctx.protector().retryNow(); // e.g. the employee just unlocked the keyring
        }
        Path moved = ctx.store().quarantineIfCorrupt();
        if (moved != null) {
            Recovery.clear(ctx.store().dir());
            return ok("the unreadable session file was kept at " + moved
                    + "; you can clock in again.", Map.of());
        }
        Recovery.Notice notice = Recovery.pending(ctx.store().dir());
        if (notice == null || "?".equals(notice.sessionId())) {
            if ("?".equals(notice == null ? null : notice.sessionId())) {
                return fail(1, "recovery state is unreadable; restart the agent to rewrite it");
            }
            return ok("nothing to recover: no interrupted session on this machine.", Map.of());
        }
        workers.execute(this::migrateStorage);
        String summary = Recovery.summarize(notice, ctx.evidence());
        boolean fresh = Recovery.acknowledge(ctx.store().dir());
        return ok(summary + "\n" + (fresh
                ? "acknowledged: collection may resume from now on."
                : "already acknowledged: waiting for the session to be running."), Map.of());
    }

    private Map<String, Object> upload(String sessionId) throws ConfigException, IOException {
        if (ctx.protector() != null) {
            ctx.protector().retryNow();
        }
        List<Uploader.Result> results = sync.syncNow(sessionId);
        StringBuilder sb = new StringBuilder();
        boolean failed = false;
        if (results.isEmpty()) {
            sb.append("nothing pending for upload.");
        }
        for (Uploader.Result r : results) {
            sb.append(sb.length() == 0 ? "" : "\n")
                    .append(r.uploaded() ? "ok: " : r.skipped() ? "skip: " : "fail: ")
                    .append(r.message());
            failed |= !r.uploaded() && !r.skipped();
        }
        return failed ? fail(1, sb.toString()) : ok(sb.toString(), Map.of());
    }

    private Map<String, Object> signIn(Map<String, Object> req) throws IOException {
        String userId = Json.str(req, "userId");
        String token = Json.str(req, "accessToken");
        if (userId == null || token == null || !(req.get("expiresAt") instanceof Number exp)) {
            return fail(2, "incomplete sign-in data");
        }
        AuthState state = new AuthState(userId, Json.str(req, "email"), token,
                Json.str(req, "refreshToken"), exp.longValue());
        if (ctx.config() == null) {
            return fail(4, "the agent has no keyring.properties; add it and restart the agent");
        }
        ctx.auth().save(state);
        sync.wake();
        try {
            List<Membership> ms = ctx.refreshMemberships(new SupabaseClient(ctx.config()), state);
            String workspaces = ms.isEmpty()
                    ? "no workspace memberships found; ask for access"
                    : "workspaces: " + String.join(", ",
                    ms.stream().map(Membership::workspaceCode).toList());
            return ok("signed in; " + workspaces
                    + (ctx.auth().isPersisting() ? ""
                    : " (memory-only: sign-in lasts until the agent stops)"), Map.of());
        } catch (IOException e) {
            return fail(1, "signed in, but memberships could not be fetched: " + e.getMessage());
        }
    }

    private static Map<String, Object> ok(String message, Map<String, ?> data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("code", 0);
        m.put("message", message);
        m.put("data", data);
        return m;
    }

    private static Map<String, Object> fail(int code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    /** The disclosure for this machine's idle-time source and threshold. */
    String activityDisclosure() {
        com.keyring.auth.SupabaseConfig cfg = ctx.config();
        return activityDisclosure(cfg);
    }

    static String screenshotsDisclosure(AppContext ctx) throws IOException {
        return screenshotsDisclosureFor(ctx);
    }

    public static String screenshotsDisclosureFor(AppContext ctx) throws IOException {
        com.keyring.auth.SupabaseConfig cfg = ctx.config();
        int display = com.keyring.collect.Collectors.displayTarget(ctx).get();
        return com.keyring.activity.ActivitySettings.screenshotsDisclosure(cfg == null ? 300 : cfg.shotSec(),
                cfg == null ? 0 : cfg.blurPx(), display < 0 ? "automatic" : "display " + display);
    }

    static String domainsDisclosure(com.keyring.auth.SupabaseConfig cfg) {
        return domainsDisclosureFor(cfg);
    }

    public static String domainsDisclosureFor(com.keyring.auth.SupabaseConfig cfg) {
        return com.keyring.activity.ActivitySettings.domainsDisclosure(cfg == null ? "allowlist" : cfg.domainNames(),
                cfg == null ? java.util.Set.of() : cfg.activityDomains(),
                cfg == null ? java.util.Set.of("google-chrome", "chromium", "chromium-browser") : cfg.browsers());
    }

    static String appsDisclosure(com.keyring.auth.SupabaseConfig cfg) {
        return appsDisclosureFor(cfg);
    }

    public static String appsDisclosureFor(com.keyring.auth.SupabaseConfig cfg) {
        com.keyring.activity.AppSource src = com.keyring.activity.AppSources.detect(
                System.getProperty("os.name", ""), System.getenv(), com.keyring.activity.IdleSources.processRunner());
        return com.keyring.activity.ActivitySettings.appsDisclosure(src.name(), cfg == null ? "allowlist" : cfg.appNames(),
                cfg == null ? java.util.Set.of() : cfg.activityApps());
    }

    public static String activityDisclosure(com.keyring.auth.SupabaseConfig cfg) {
        com.keyring.activity.IdleSource src = com.keyring.activity.IdleSources.detect(
                System.getProperty("os.name", ""), System.getenv(), cfg == null ? null : cfg.idleCommand(),
                com.keyring.activity.IdleSources.processRunner());
        return com.keyring.activity.ActivitySettings.disclosure(cfg == null ? 300 : cfg.idleThresholdSec(),
                src.name());
    }

    public CollectorEngine engine() {
        return engine;
    }

    /** Stops collection, closes the socket and releases the profile. Idempotent. */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        stopRequested.countDown();
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
                // Best effort.
            }
            try {
                Files.deleteIfExists(socket);
            } catch (IOException ignored) {
                // The next start removes it.
            }
        }
        if (engine != null) {
            engine.stop();
        }
        if (analysis != null) {
            analysis.close(); // finalizes the window in progress
        }
        if (activity != null) {
            activity.close();
        }
        if (sync != null) {
            if (live != null) {
                live.close();
            }
            if (liveEvidence != null) {
                liveEvidence.close();
            }
            sync.close();
        }
        workers.shutdown();
        try {
            workers.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        workers.shutdownNow();
        timeouts.shutdownNow();
        if (instanceLock != null) {
            instanceLock.close();
        }
    }
}
