package com.xyz.cli;

import com.xyz.agent.AgentException;
import com.xyz.agent.Session;
import com.xyz.agent.SessionStore;
import com.xyz.auth.AuthException;
import com.xyz.auth.AuthState;
import com.xyz.auth.BrowserLogin;
import com.xyz.auth.ConfigException;
import com.xyz.auth.Membership;
import com.xyz.auth.SupabaseClient;
import com.xyz.auth.SupabaseConfig;
import com.xyz.collect.CollectorBusyException;
import com.xyz.collect.CollectorEngine;
import com.xyz.collect.Collectors;
import com.xyz.collect.EvidenceStore;
import com.xyz.collect.RobotScreenshots;
import com.xyz.collect.ScreenshotProvider;
import com.xyz.daemon.AgentClient;
import com.xyz.daemon.AgentDaemon;
import com.xyz.daemon.AgentLauncher;
import com.xyz.daemon.StatusReport;
import com.xyz.platform.Autostart;
import com.xyz.sync.AppContext;
import com.xyz.sync.Outbox;
import com.xyz.sync.Retrieval;
import com.xyz.sync.Uploader;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * {@code xyz} command line: a client of the background agent, and the entry
 * point that runs it ({@code xyz agent run}). No session state lives here.
 *
 * <p>Usage:
 * <pre>
 * xyz status
 * xyz login [--timeout-minutes N]
 * xyz logout
 * xyz --clock-in --workspace CODE | xyz clock-in --workspace CODE
 * xyz break -m "reason"
 * xyz resume
 * xyz --clock-out | xyz clock-out
 * xyz upload [session-id]
 * xyz collect [--interval N] [--shot M] [--display D]
 * xyz shots
 * xyz fetch-shot &lt;shot-id&gt; [--out path]
 * </pre>
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int code = run(args);
        System.exit(code);
    }

    static int run(String[] args) {
        if (args.length == 0) {
            usage();
            return 2;
        }
        String cmd = args[0];
        try {
            if ("agent".equals(cmd)) {
                return agent(args);
            }
            AppContext ctx = AppContext.open();
            AgentClient client = new AgentClient(ctx.store().dir());
            switch (cmd) {
                case "status": {
                    return status(ctx, client);
                }
                case "login": {
                    return login(ctx, flag(args, "--timeout-minutes"));
                }
                case "logout": {
                    if (client.isRunning()) {
                        return print(client.call("logout"));
                    }
                    ctx.auth().clear();
                    ctx.memberships().clear();
                    System.out.println("signed out locally. Pending uploads are kept.");
                    return 0;
                }
                case "--clock-in":
                case "clock-in": {
                    String ws = flag(args, "--workspace");
                    if (ws == null && args.length >= 2 && !args[1].startsWith("-")) {
                        ws = args[1]; // xyz clock-in CODE
                    }
                    return print(client.call("clock-in",
                            Collections.singletonMap("workspace", ws)));
                }
                case "break": {
                    String msg = flag(args, "-m");
                    if (msg == null) {
                        msg = flag(args, "--message");
                    }
                    try {
                        return print(client.call("break",
                                Collections.singletonMap("reason", msg)));
                    } catch (AgentClient.NotRunning e) {
                        // Stopping collection must work even without the agent.
                        Session s = ctx.agent().startBreak(msg);
                        System.out.println("on break: " + s.breakReason()
                                + " (recorded locally; the agent is not running)");
                        return 0;
                    }
                }
                case "resume": {
                    return print(client.call("resume"));
                }
                case "--clock-out":
                case "clock-out": {
                    try {
                        return print(client.call("clock-out"));
                    } catch (IOException e) {
                        // Clock-out is local and must never depend on the agent.
                        Session s = ctx.agent().clockOut();
                        System.out.println("clocked out: session " + s.sessionId()
                                + " (recorded locally; " + e.getMessage() + ")");
                        return 0;
                    }
                }
                case "upload": {
                    String only = args.length >= 2 ? args[1] : null;
                    if (client.isRunning()) {
                        return print(client.call("upload",
                                Collections.singletonMap("session", only), AgentClient.LONG));
                    }
                    return upload(ctx, only);
                }
                case "recover": {
                    return print(client.call("recover"));
                }
                case "collect": {
                    return collect(ctx, args);
                }
                case "shots": {
                    return shots(ctx);
                }
                case "fetch-shot": {
                    return fetchShot(ctx, client, args);
                }
                case "--help":
                case "-h":
                case "help": {
                    usage();
                    return 0;
                }
                default: {
                    System.err.println("unknown command: " + cmd);
                    usage();
                    return 2;
                }
            }
        } catch (AgentException e) {
            System.err.println("error: " + e.getMessage());
            return 3;
        } catch (ConfigException e) {
            System.err.println("config/auth: " + e.getMessage());
            return 4;
        } catch (AgentClient.NotRunning e) {
            System.err.println("error: " + e.getMessage());
            return 3;
        } catch (IOException e) {
            System.err.println("storage error: " + e.getMessage());
            return 1;
        }
    }

    private static int print(AgentClient.Reply reply) {
        (reply.ok() ? System.out : System.err)
                .println((reply.ok() ? "" : "error: ") + reply.message());
        return reply.code();
    }

    static int status(AppContext ctx, AgentClient client) throws IOException {
        Map<String, Object> data;
        try {
            AgentClient.Reply reply = client.call("status");
            if (!reply.ok()) {
                return print(reply);
            }
            data = reply.data();
        } catch (AgentClient.NotRunning e) {
            data = StatusReport.buildLocal(ctx);
        }
        System.out.print(StatusReport.render(data));
        return 0;
    }

    static int agent(String[] args) throws IOException, ConfigException {
        String sub = args.length >= 2 ? args[1] : "status";
        Path home = SessionStore.resolveHome();
        AgentClient client = new AgentClient(home);
        switch (sub) {
            case "run":
                return runAgent();
            case "start": {
                if (client.isRunning()) {
                    System.out.println("agent already running.");
                    return 0;
                }
                AgentLauncher.startDetached(home);
                System.out.println("agent started (log: " + home.resolve("agent.log") + ")");
                Map<String, Object> data = client.call("status").data();
                if (data.get("recovery") != null) {
                    System.out.println("recovery: " + data.get("recovery"));
                }
                return 0;
            }
            case "stop": {
                if (!client.isRunning()) {
                    System.out.println("agent is not running.");
                    return 0;
                }
                Map<String, Object> data = client.call("status").data();
                int code = print(client.call("shutdown"));
                if (Boolean.TRUE.equals(data.get("active"))) {
                    System.out.println("warning: the session is still open (not clocked out); "
                            + "nothing is recorded while the agent is stopped.");
                }
                return code;
            }
            case "status": {
                if (!client.isRunning()) {
                    System.out.println("agent: not running");
                    return 3;
                }
                System.out.println("agent: running (pid "
                        + client.call("ping").data().get("pid") + ")");
                return 0;
            }
            case "install":
            case "uninstall": {
                Autostart autostart = new Autostart(Autostart.currentOs(),
                        Path.of(System.getProperty("user.home")), Autostart.processRunner(),
                        AgentLauncher.agentCommand());
                List<String> notes = "install".equals(sub)
                        ? autostart.install() : autostart.uninstall();
                notes.forEach(System.out::println);
                return 0;
            }
            default:
                System.err.println("usage: xyz agent <run|start|stop|status|install|uninstall>");
                return 2;
        }
    }

    /** The agent itself, in the foreground (what startup integration launches). */
    private static int runAgent() throws IOException, ConfigException {
        AppContext ctx = AppContext.open();
        AgentDaemon daemon;
        try {
            daemon = AgentDaemon.start(ctx, c -> Collectors.engine(c, null, null, null));
        } catch (AgentDaemon.AlreadyRunning | CollectorBusyException e) {
            System.err.println("error: " + e.getMessage());
            return 3;
        }
        System.out.println(Instant.now() + " agent running (pid "
                + ProcessHandle.current().pid() + ", profile " + ctx.store().dir() + ")");
        CountDownLatch finished = new CountDownLatch(1);
        Thread hook = new Thread(() -> {
            daemon.requestShutdown(); // SIGTERM / logout: let main close cleanly
            try {
                finished.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "xyz-agent-stop");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            daemon.awaitShutdown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            daemon.close();
            System.out.println(Instant.now() + " agent stopped.");
            finished.countDown();
        }
        return 0;
    }

    static int login(AppContext ctx, String timeoutMinutes) {
        SupabaseConfig config = ctx.config();
        if (config == null) {
            System.err.println("config/auth: no xyz.properties. Copy config/xyz.sample.properties to "
                    + new com.xyz.agent.SessionStore().dir().resolve("xyz.properties")
                    + " and fill in supabase.url and supabase.anon.key.");
            return 4;
        }
        Duration timeout = Duration.ofMinutes(2);
        if (timeoutMinutes != null) {
            try {
                timeout = Duration.ofMinutes(Long.parseLong(timeoutMinutes));
            } catch (NumberFormatException e) {
                System.err.println("config/auth: --timeout-minutes must be a number.");
                return 2;
            }
        }
        System.out.println("opening the browser for " + config.provider()
                + " sign-in (callback " + config.redirectUri() + ") ...");
        try {
            AuthState state = BrowserLogin.login(config, new SupabaseClient(config),
                    BrowserLogin.desktopOpener(), timeout);
            AgentClient agentClient = new AgentClient(ctx.store().dir());
            if (agentClient.isRunning()) {
                System.out.println("signed in as " + describeIdentity(state));
                return print(agentClient.signIn(state));
            }
            ctx.auth().save(state);
            List<Membership> memberships =
                    ctx.refreshMemberships(new SupabaseClient(config), state);
            System.out.println("signed in as " + describeIdentity(state));
            printMemberships(memberships);
            if (ctx.auth().isPersisting()) {
                System.out.println("warning: refresh token persisted in "
                        + new com.xyz.agent.SessionStore().dir().resolve("auth.json")
                        + " (mode 0600, dev-only; OS-keyring integration is pending).");
            } else {
                System.out.println("note: sign-in is memory-only and no agent is running, so "
                        + "it ends now. Run xyz agent start, then xyz login.");
            }
            return 0;
        } catch (AuthException | IOException e) {
            System.err.println("sign-in failed: " + e.getMessage());
            return 4;
        }
    }

    static int collect(AppContext ctx, String[] args) {
        Integer interval = intFlag(args, "--interval");
        Integer shot = intFlag(args, "--shot");
        Integer display = intFlag(args, "--display");
        if (interval == null && shot == null && display == null) {
            for (String a : args) {
                if (a.startsWith("-") && !"collect".equals(a)) {
                    System.err.println("error: unknown collect flag " + a);
                    return 2;
                }
            }
        }
        if ((interval != null && interval < 1) || (shot != null && shot < 10)
                || (display != null && display < 0)) {
            System.err.println("error: --interval >= 1, --shot >= 10, --display >= 0.");
            return 2;
        }
        ctx.auth().current(); // load a stored sign-in for this foreground run
        CollectorEngine engine;
        try {
            engine = Collectors.engine(ctx, display, interval, shot);
            engine.startScheduler();
        } catch (CollectorBusyException e) {
            System.err.println("error: " + e.getMessage());
            return 3;
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("error: cannot start collector: " + e.getMessage());
            return 1;
        }
        System.out.println("collecting (Ctrl-C stops; closing other windows does not).");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            engine.stop();
            System.out.println("collector stopped.");
        }, "xyz-collect-stop"));
        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return 0;
    }

    static int shots(AppContext ctx) {
        try {
            float quality = ctx.config() == null ? 0.7f : ctx.config().shotQuality();
            ScreenshotProvider.Probe probe = new RobotScreenshots(quality).probe();
            System.out.println("screenshots: " + probe.status().name().toLowerCase()
                    + (probe.error() == null ? "" : " (" + probe.error() + ")"));
            for (ScreenshotProvider.Display d : probe.displays()) {
                System.out.println("display: " + d.id() + " " + d.widthPx() + "x" + d.heightPx()
                        + (d.primary() ? " (primary)" : ""));
            }
            EvidenceStore evidence = ctx.evidence();
            long maxBytes = ctx.config() == null ? 256L * 1024L * 1024L
                    : ctx.config().maxStoreBytes();
            System.out.println("storage: " + evidence.storageBytes() + " / " + maxBytes + " bytes");
            List<String> sessions = evidence.sessionsWithEvidence();
            if (sessions.isEmpty()) {
                System.out.println("no local evidence.");
            }
            for (String sid : sessions) {
                List<EvidenceStore.Shot> all = evidence.allShots(sid);
                long pending = all.stream().filter(s -> !"done".equals(s.uploadState())).count();
                System.out.println("session " + sid + ": "
                        + evidence.sampleCount(sid) + " samples, "
                        + pending + "/" + all.size() + " shots pending"
                        + (ctx.outbox().isUploaded(sid) ? " (session uploaded)" : ""));
            }
            return 0;
        } catch (IOException e) {
            System.err.println("storage error: " + e.getMessage());
            return 1;
        }
    }

    static int fetchShot(AppContext ctx, AgentClient client, String[] args)
            throws IOException {
        if (args.length < 2 || args[1].startsWith("-")) {
            System.err.println("usage: xyz fetch-shot <shot-id> [--out path]");
            return 2;
        }
        String shotId = args[1];
        String out = flag(args, "--out");
        String absolute = out == null ? null : Path.of(out).toAbsolutePath().toString();
        if (client.isRunning()) {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("shotId", shotId);
            request.put("out", absolute);
            return print(client.call("fetch-shot", request, AgentClient.LONG));
        }
        try {
            System.out.println(Retrieval.fetch(ctx, shotId, absolute));
            return 0;
        } catch (AgentException e) {
            System.err.println("error: " + e.getMessage());
            return 3;
        } catch (ConfigException | AuthException e) {
            System.err.println("config/auth: " + e.getMessage());
            return 4;
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            return 1;
        }
    }

    private static Integer intFlag(String[] args, String name) {
        String v = flag(args, name);
        if (v == null) {
            return null;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE; // validated by callers
        }
    }

    static int upload(AppContext ctx, String only) {
        List<Uploader.Result> results;
        try {
            results = ctx.uploader().upload(only);
        } catch (ConfigException e) {
            ctx.outbox().recordFailure(only, e.getMessage());
            System.err.println("config/auth: " + e.getMessage());
            System.err.println("next action: " + Outbox.suggestAction(e.getMessage()));
            return 4;
        } catch (IOException e) {
            ctx.outbox().recordFailure(only, e.getMessage());
            System.err.println("upload failed: " + e.getMessage() + " (pending kept for retry)");
            System.err.println("next action: " + Outbox.suggestAction(e.getMessage()));
            return 1;
        }
        boolean failed = false;
        if (results.isEmpty()) {
            System.out.println("nothing pending for upload.");
        }
        for (Uploader.Result r : results) {
            System.out.println((r.uploaded() ? "ok: " : r.skipped() ? "skip: " : "fail: ")
                    + r.message());
            failed |= !r.uploaded() && !r.skipped();
        }
        return failed ? 1 : 0;
    }

    private static String describeIdentity(AuthState state) {
        return state.email() == null ? state.userId()
                : state.email() + " (" + state.userId() + ")";
    }

    private static void printMemberships(List<Membership> memberships) {
        if (memberships.isEmpty()) {
            System.out.println("no workspace memberships found for this user. "
                    + "Provision membership, then run xyz upload.");
            return;
        }
        for (Membership m : memberships) {
            System.out.println("workspace: " + m.workspaceCode() + " — " + m.workspaceName());
        }
    }

    private static String flag(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
            if (args[i].startsWith(name + "=")) {
                return args[i].substring(name.length() + 1);
            }
        }
        return null;
    }

    private static void usage() {
        System.out.println("usage: xyz <agent run|start|stop|status|install|uninstall>");
        System.out.println("       xyz <status|login|logout|clock-in --workspace CODE|break -m MSG|"
                + "resume|clock-out|recover|upload [session-id]|shots|fetch-shot ID|collect>");
        System.out.println("agent: records in the background; this command and the UI control it.");
        System.out.println("recover: acknowledge an interrupted session so collection may resume.");
        System.out.println("collect: foreground diagnostic collector (only when no agent runs).");
    }
}
