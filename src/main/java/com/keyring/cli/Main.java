package com.keyring.cli;

import com.keyring.agent.AgentException;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.CollectorBusyException;
import com.keyring.collect.CollectorEngine;
import com.keyring.collect.Collectors;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.RobotScreenshots;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.daemon.AgentClient;
import com.keyring.daemon.AgentDaemon;
import com.keyring.daemon.AgentLauncher;
import com.keyring.daemon.StatusReport;
import com.keyring.platform.Autostart;
import com.keyring.sync.AppContext;
import com.keyring.sync.Outbox;
import com.keyring.sync.Retrieval;
import com.keyring.sync.Uploader;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@code KeyRing} command line: a client of the background agent, and the entry
 * point that runs it ({@code keyring agent run}). No session state lives here.
 *
 * <p>Usage:
 * <pre>
 * keyring status
 * keyring login [--timeout-minutes N]
 * keyring logout
 * keyring --clock-in --workspace CODE | keyring clock-in --workspace CODE
 * keyring break -m "reason"
 * keyring resume
 * keyring --clock-out | keyring clock-out
 * keyring upload [session-id]
 * keyring collect [--interval N] [--shot M] [--display D]
 * keyring shots
 * keyring fetch-shot &lt;shot-id&gt; [--out path]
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
            switch (cmd) { // everyday short forms
                case "start", "stop" -> {
                    return agent(new String[] {"agent", cmd});
                }
                case "restart" -> {
                    int code = agent(new String[] {"agent", "stop"});
                    return code != 0 ? code : agent(new String[] {"agent", "start"});
                }
                case "ui" -> {
                    return openWindow();
                }
                case "logs" -> {
                    return logs();
                }
                default -> { }
            }
            AppContext ctx = AppContext.open();
            AgentClient client = new AgentClient(ctx.store().dir());
            switch (cmd) {
                case "status": {
                    return status(ctx, client);
                }
                case "login": {
                    return passwordLogin(ctx, args);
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
                        ws = args[1]; // keyring clock-in CODE
                    }
                    return print(client.call("clock-in",
                            Collections.singletonMap("workspace", ws)));
                }
                case "break": {
                    String msg = flag(args, "-m");
                    if (msg == null) {
                        msg = flag(args, "--message");
                    }
                    if (msg == null && args.length >= 2 && !args[1].startsWith("-")) {
                        msg = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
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
                case "monitor": {
                    return monitor(ctx, client, args);
                }
                case "activity": {
                    return activity(ctx, client, args, "activity", "activity-disclosure", "activity-set");
                }
                case "apps": {
                    return activity(ctx, client, args, "apps", "apps-disclosure", "apps-set");
                }
                case "rating": {
                    return rating(ctx);
                }
                case "screenshots": {
                    return activity(ctx, client, args, "screenshots", "screenshots-disclosure", "screenshots-set");
                }
                case "live": {
                    return activity(ctx, client, args, "live", "live-disclosure", "live-set");
                }
                case "live-evidence": {
                    return activity(ctx, client, args, "live-evidence", "live-evidence-disclosure", "live-evidence-set");
                }
                case "live-screenshots": {
                    return activity(ctx, client, args, "live-screenshots", "live-screenshots-disclosure", "live-screenshots-set");
                }
                case "domains": {
                    return activity(ctx, client, args, "domains", "domains-disclosure", "domains-set");
                }
                case "data": {
                    return data(ctx, client, args);
                }
                case "browser": {
                    return com.keyring.activity.BrowserInstaller.run(args, System.out, System.err);
                }
                case "native-host": {
                    return com.keyring.activity.NativeHost.run(System.in, System.out, ctx.store().dir());
                }
                case "findings": {
                    return findings(ctx, client);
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

    /**
     * {@code keyring data [status|delete]}: what local data exists, and its explicit deletion. Uninstalling
     * never deletes it. Deletion refuses while the agent runs or a session is open, needs a typed
     * confirmation, only removes KeyRing-owned names, and never touches the server.
     */
    static int data(AppContext ctx, AgentClient client, String[] args) throws IOException {
        String sub = args.length >= 2 ? args[1] : "status";
        Path home = ctx.store().dir().toAbsolutePath().normalize();
        com.keyring.platform.LocalData.Plan plan = com.keyring.platform.LocalData.plan(home);
        switch (sub) {
            case "status": {
                System.out.println("local data folder: " + home);
                System.out.println("KeyRing items found: " + plan.owned().size()
                        + (plan.foreign().isEmpty() ? "" : " (other items present, never touched: " + plan.foreign().size() + ")"));
                System.out.println("records waiting to upload: " + (plan.unsentEvidence() ? "yes" : "none found"));
                System.out.println("Uninstalling keeps this data. Delete it only with: keyring data delete");
                return 0;
            }
            case "delete": {
                if (client.isRunning()) {
                    System.err.println("error: the agent is running. Stop it first (keyring agent stop); "
                            + "nothing was deleted.");
                    return 2;
                }
                if (ctx.agent().status().isActive()) {
                    System.err.println("error: a session is open. Clock out first; nothing was deleted.");
                    return 2;
                }
                System.out.println("This will delete the local KeyRing data in " + home + " and the profile key "
                        + "in " + ctx.protector().vault().describe() + ": " + plan.owned().size() + " items.");
                if (plan.unsentEvidence()) {
                    System.out.println("WARNING: records waiting to upload exist. They will be LOST and cannot be recovered.");
                }
                System.out.println("It does NOT delete anything on the server: records already uploaded stay there.");
                String typed = flag(args, "--confirm");
                if (typed == null) {
                    Console console = System.console();
                    if (console == null) {
                        System.err.println("error: no terminal to confirm in; nothing was deleted. Run: keyring data "
                                + "delete --confirm \"" + com.keyring.platform.LocalData.CONFIRMATION + "\"");
                        return 2;
                    }
                    typed = console.readLine("Type '" + com.keyring.platform.LocalData.CONFIRMATION + "' to continue: ");
                }
                if (typed == null || !typed.trim().equalsIgnoreCase(com.keyring.platform.LocalData.CONFIRMATION)) {
                    System.out.println("not confirmed; nothing was deleted.");
                    return 0;
                }
                for (String line : com.keyring.platform.LocalData.delete(home, ctx.protector().vault(),
                        ctx.protector().keyName())) {
                    System.out.println(line);
                }
                return 0;
            }
            default:
                System.err.println("usage: keyring data [status|delete [--confirm \"" + com.keyring.platform.LocalData.CONFIRMATION + "\"]]");
                return 2;
        }
    }

    /**
     * An enable attempt for a feature this operating system does not offer is refused BEFORE any
     * disclosure or consent, so no consent is recorded and nothing can be collected. Linux: never refuses.
     */
    static boolean refuseUnsupported(String feature) {
        String reason = com.keyring.platform.PlatformCapabilities.refusal(
                com.keyring.platform.HostOs.current(), feature);
        if (reason == null) {
            return false;
        }
        System.err.println("error: " + feature + " " + reason + ". Nothing was turned on and no consent was recorded.");
        return true;
    }

    /** {@code keyring monitor [status|on|off]}: explicit, visible log monitoring. */
    static int monitor(AppContext ctx, AgentClient client, String[] args) throws IOException {
        String sub = args.length >= 2 ? args[1] : "status";
        if (sub.equals("on") && refuseUnsupported("monitor")) {
            return 2;
        }
        boolean running = client.isRunning();
        switch (sub) {
            case "status": {
                Map<String, Object> data = statusData(ctx, client);
                System.out.print(StatusReport.renderMonitoring(data));
                return 0;
            }
            case "on": {
                String text = running
                        ? String.valueOf(client.call("monitor-disclosure").data().get("text"))
                        : com.keyring.analysis.LogSources.disclosure(ctx.config());
                System.out.println(text);
                if (!Arrays.asList(args).contains("--yes")) {
                    Console console = System.console();
                    if (console == null) {
                        System.err.println("error: no terminal to confirm in; read the text above and "
                                + "run: keyring monitor on --yes");
                        return 2;
                    }
                    String answer = console.readLine("Type 'yes' to enable log monitoring: ");
                    if (answer == null || !answer.trim().equalsIgnoreCase("yes")) {
                        System.out.println("not enabled.");
                        return 0;
                    }
                }
                if (running) {
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("enabled", true);
                    request.put("disclosure", com.keyring.analysis.MonitoringSettings.disclosureVersion());
                    return print(client.call("monitor-set", request));
                }
                java.util.Set<String> sources = com.keyring.analysis.LogSources.configuredSources(ctx.config());
                if (sources.isEmpty()) {
                    System.err.println("error: no log source is configured (logs.sources).");
                    return 2;
                }
                ctx.monitoring().enable(sources, System.currentTimeMillis());
                System.out.println("log monitoring is ON. The agent is not running: it takes effect when the "
                        + "agent runs and a session is running (keyring start).");
                return 0;
            }
            case "off": {
                if (running) {
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("enabled", false);
                    return print(client.call("monitor-set", request));
                }
                ctx.monitoring().disable(System.currentTimeMillis());
                System.out.println("log monitoring is OFF.");
                return 0;
            }
            default:
                System.err.println("usage: keyring monitor [status|on [--yes]|off]");
                return 2;
        }
    }

    /** {@code keyring activity|apps [status|on|off]}: explicit, separately consented activity monitoring. */
    static int activity(AppContext ctx, AgentClient client, String[] args, String noun, String disclosureCmd,
                        String setCmd) throws IOException {
        String sub = args.length >= 2 ? args[1] : "status";
        if (sub.equals("on") && refuseUnsupported(noun)) {
            return 2;
        }
        boolean apps = noun.equals("apps");
        boolean domains = noun.equals("domains");
        boolean shots = noun.equals("screenshots");
        boolean live = noun.equals("live");
        boolean lev = noun.equals("live-evidence");
        boolean lsh = noun.equals("live-screenshots");
        com.keyring.activity.ActivitySettings chosen = lev ? ctx.liveEvidence() : lsh ? ctx.liveScreenshots() : live ? ctx.live() : shots ? ctx.screenshots()
                : domains ? ctx.domains() : apps ? ctx.apps() : ctx.activity();
        boolean running = client.isRunning();
        switch (sub) {
            case "status": {
                System.out.print(StatusReport.renderActivity(statusData(ctx, client)));
                return 0;
            }
            case "on": {
                String text = running ? String.valueOf(client.call(disclosureCmd).data().get("text"))
                        : lev ? com.keyring.activity.ActivitySettings.liveEvidenceDisclosure()
                        : lsh ? com.keyring.activity.ActivitySettings.liveScreenshotsDisclosure()
                        : live ? com.keyring.activity.ActivitySettings.liveDisclosure()
                        : shots ? com.keyring.daemon.AgentDaemon.screenshotsDisclosureFor(ctx)
                        : domains ? com.keyring.daemon.AgentDaemon.domainsDisclosureFor(ctx.config())
                        : apps ? com.keyring.daemon.AgentDaemon.appsDisclosureFor(ctx.config())
                        : com.keyring.daemon.AgentDaemon.activityDisclosure(ctx.config());
                System.out.println(text);
                if (!Arrays.asList(args).contains("--yes")) {
                    Console console = System.console();
                    if (console == null) {
                        System.err.println("error: no terminal to confirm in; read the text above and "
                                + "run: keyring " + noun + " on --yes");
                        return 2;
                    }
                    String answer = console.readLine("Type 'yes' to enable " + (lev ? "live evidence" : lsh ? "live screenshots" : live ? "live update" : shots ? "screenshot" : domains ? "browser domain" : apps ? "application" : "activity")
                            + (live ? "s: " : (lev || lsh) ? ": " : " monitoring: "));
                    if (answer == null || !answer.trim().equalsIgnoreCase("yes")) {
                        System.out.println("not enabled.");
                        return 0;
                    }
                }
                if (running) {
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("enabled", true);
                    request.put("disclosure", (lev || lsh || live) ? chosen.version() : shots ? ctx.screenshots().version() : domains ? ctx.domains().version() : apps ? ctx.apps().version()
                            : com.keyring.activity.ActivitySettings.DISCLOSURE_VERSION);
                    return print(client.call(setCmd, request));
                }
                chosen.enable(System.currentTimeMillis());
                System.out.println(lev || lsh || live ? noun + " is ON. It applies from your next clock-in, once the agent runs (keyring start)."
                        : noun + " monitoring is ON. The agent is not running: it takes effect when the "
                        + "agent runs and a session is running (keyring start).");
                return 0;
            }
            case "off": {
                if (running) {
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("enabled", false);
                    return print(client.call(setCmd, request));
                }
                chosen.disable();
                System.out.println(lev || lsh || live ? noun + " is OFF." : noun + " monitoring is OFF.");
                return 0;
            }
            case "display": {
                if (!shots) {
                    System.err.println("usage: keyring " + noun + " [status|on [--yes]|off]");
                    return 2;
                }
                String which = args.length >= 3 ? args[2] : "";
                if (!which.equals("auto") && !which.matches("\\d{1,2}")) {
                    System.err.println("usage: keyring screenshots display auto|N   (auto: the primary display, detected at every capture; N: one display you choose)");
                    return 2;
                }
                if (running) {
                    Map<String, Object> request = new LinkedHashMap<>();
                    if (which.equals("auto")) {
                        request.put("mode", "auto");
                    } else {
                        request.put("index", Integer.parseInt(which));
                    }
                    return print(client.call("set-display", request));
                }
                com.keyring.collect.DisplayTarget target = com.keyring.collect.Collectors.displayTarget(ctx);
                if (which.equals("auto")) {
                    target.setAuto();
                } else {
                    target.set(Integer.parseInt(which));
                }
                System.out.println("display target: " + (which.equals("auto") ? "automatic (the primary display, detected at every capture)" : "display " + which)
                        + ". Changing it changes what you consent to: acknowledge the screenshot text again (keyring screenshots on).");
                return 0;
            }
            default:
                System.err.println("usage: keyring " + noun + " [status|on [--yes]|off]" + (shots ? " | display auto|N" : ""));
                return 2;
        }
    }

    /** {@code keyring rating}: the latest activity-based rating with its breakdown and coverages. */
    static int rating(AppContext ctx) throws IOException {
        String json = ctx.evidence().readLastRating();
        if (json == null) {
            System.out.println("No activity-based rating yet. One is produced at clock-out only when a category policy "
                    + "applies (a synthetic policy.json in the profile in this phase), activity and application monitoring "
                    + "were both on, and enough was observed. Everything is uncategorized without a policy.");
            return 0;
        }
        System.out.println(com.keyring.activity.RatingEngine.Rating.fromJson(json).describe());
        return 0;
    }

    /** {@code keyring findings}: the latest explainable results, with their limits. */
    @SuppressWarnings("unchecked")
    static int findings(AppContext ctx, AgentClient client) throws IOException {
        Map<String, Object> data = statusData(ctx, client);
        if (!(data.get("analysis") instanceof Map<?, ?> a)) {
            System.out.println("no analysis is running (the agent is not running, or monitoring is off).");
            return 0;
        }
        java.util.List<Map<String, Object>> fs = (java.util.List<Map<String, Object>>) ((Map<String, Object>) a).get("findings");
        if (fs == null || fs.isEmpty()) {
            System.out.println("no findings. This is device-log analysis only: it makes no productivity "
                    + "assessment, and an absence of findings is not a statement about your work.");
            return 0;
        }
        for (Map<String, Object> f : fs) {
            System.out.println("[" + f.get("kind") + " · " + f.get("severity") + " · evidence "
                    + f.get("evidence_quality") + "] " + f.get("explanation"));
            System.out.println("    limits: " + f.get("limitations"));
        }
        return 0;
    }

    private static Map<String, Object> statusData(AppContext ctx, AgentClient client) throws IOException {
        try {
            AgentClient.Reply reply = client.call("status");
            if (reply.ok()) {
                return reply.data();
            }
        } catch (AgentClient.NotRunning e) {
            // fall through to local state
        }
        return StatusReport.buildLocal(ctx);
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
        if (sub.equals("run") || sub.equals("start") || sub.equals("install")) {
            try {
                com.keyring.platform.HostOs.Host.current().requireDeclared(System.getenv());
            } catch (com.keyring.platform.HostOs.UnsupportedPlatformException e) {
                System.err.println("error: " + e.getMessage());
                return 2;
            }
        }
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
                long pid = ((Number) client.call("ping").data().get("pid")).longValue();
                int code = print(client.call("shutdown"));
                if (code == 0 && !waitForExit(pid)) {
                    System.err.println("error: the agent (pid " + pid + ") is still stopping.");
                    return 1;
                }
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
                System.err.println("usage: keyring agent <run|start|stop|status|install|uninstall>");
                return 2;
        }
    }

    /** The profile is only free once the agent process is gone. */
    private static boolean waitForExit(long pid) {
        var handle = ProcessHandle.of(pid);
        if (handle.isEmpty()) {
            return true;
        }
        try {
            handle.get().onExit().get(30, TimeUnit.SECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException e) {
            return false;
        }
    }

    /** Starts the window that sits beside this launcher in a packaged build. */
    private static int openWindow() throws IOException {
        String launcher = System.getProperty("jpackage.app-path");
        Path ui = launcher == null ? null : Path.of(launcher).toRealPath().resolveSibling(
                launcher.endsWith(".exe") ? "keyring-ui.exe" : "keyring-ui");
        if (ui == null || !Files.isExecutable(ui)) {
            System.err.println("error: the window launcher is only available in a packaged build "
                    + "(from source: scripts/run-ui.sh).");
            return 1;
        }
        ProcessBuilder builder = new ProcessBuilder(ui.toString());
        // Left in place, this makes the second launcher behave like this one and exit.
        builder.environment().remove("_JPACKAGE_LAUNCHER");
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        System.out.println("window opening.");
        return 0;
    }

    private static int logs() throws IOException {
        Path log = SessionStore.resolveHome().resolve("agent.log");
        if (!Files.isRegularFile(log)) {
            System.out.println("no agent log yet (" + log + ").");
            return 0;
        }
        List<String> lines = Files.readAllLines(log);
        lines.subList(Math.max(0, lines.size() - 50), lines.size()).forEach(System.out::println);
        return 0;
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
        }, "keyring-agent-stop");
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

    /**
     * {@code keyring login [address]} (or {@code --email address}). The password is
     * typed hidden, or piped with {@code --password-stdin}; it is never accepted as
     * an argument, where other processes and the shell history could see it.
     */
    /**
     * A program that pipes text in can put a UTF-8 byte-order mark in front of it (Windows PowerShell and .NET's process
     * input writer do, whenever the console code page is UTF-8). It is not part of the password, so a leading U+FEFF is dropped.
     */
    static String stripByteOrderMark(String line) {
        return line != null && !line.isEmpty() && line.charAt(0) == '\uFEFF' ? line.substring(1) : line;
    }

    static int passwordLogin(AppContext ctx, String[] args) {
        SupabaseConfig config = ctx.config();
        if (config == null) {
            return notConfigured();
        }
        boolean fromStdin = Arrays.asList(args).contains("--password-stdin");
        String email = flag(args, "--email");
        if (email != null && email.startsWith("-")) {
            email = null;
        }
        if (email == null && args.length >= 2 && !args[1].startsWith("-")) {
            email = args[1]; // keyring login you@example.com
        }
        Console console = System.console();
        if (email == null && console != null && !fromStdin) {
            email = console.readLine("email: ");
        }
        if (email == null || email.isBlank()) {
            System.err.println("usage: keyring login you@example.com");
            return 2;
        }
        char[] password;
        try {
            if (fromStdin) {
                String line = stripByteOrderMark(new BufferedReader(new InputStreamReader(System.in,
                        StandardCharsets.UTF_8)).readLine());
                password = line == null ? null : line.toCharArray();
            } else if (console != null) {
                password = console.readPassword("password (not shown): ");
            } else {
                System.err.println("error: no terminal to type the password in; "
                        + "run this in a terminal, or pipe it with --password-stdin.");
                return 2;
            }
        } catch (IOException e) {
            System.err.println("error: cannot read the password: " + e.getMessage());
            return 2;
        }
        if (password == null || password.length == 0) {
            System.err.println("error: no password entered.");
            return 2;
        }
        try {
            return finishSignIn(ctx, config,
                    new SupabaseClient(config).signInWithPassword(email.trim(), password));
        } catch (AuthException | IOException e) {
            System.err.println("sign-in failed: " + e.getMessage());
            return 4;
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static int notConfigured() {
        System.err.println("config/auth: no keyring.properties. Copy config/keyring.sample.properties to "
                + new SessionStore().dir().resolve("keyring.properties")
                + " and fill in supabase.url and supabase.anon.key.");
        return 4;
    }

    /** Hands a completed sign-in to the running agent, or stores it locally. */
    private static int finishSignIn(AppContext ctx, SupabaseConfig config, AuthState state)
            throws AuthException, IOException {
        AgentClient agentClient = new AgentClient(ctx.store().dir());
        if (agentClient.isRunning()) {
            System.out.println("signed in as " + describeIdentity(state));
            return print(agentClient.signIn(state));
        }
        ctx.auth().save(state);
        List<Membership> memberships = ctx.refreshMemberships(new SupabaseClient(config), state);
        System.out.println("signed in as " + describeIdentity(state));
        printMemberships(memberships);
        System.out.println(ctx.auth().isPersisting()
                ? "sign-in stored encrypted with the key in your OS key store."
                : "note: sign-in is memory-only and no agent is running, so it ends now. "
                + "Run keyring start, then sign in again.");
        return 0;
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
        }, "keyring-collect-stop"));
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
                long pending = all.stream().filter(s -> !EvidenceStore.isFinished(s)).count();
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
            System.err.println("usage: keyring fetch-shot <shot-id> [--out path]");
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
                    + "Provision membership, then run keyring upload.");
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
        System.out.println("usage: keyring <command>");
        System.out.println("  start | stop | restart     the background agent that records");
        System.out.println("  login [EMAIL]              sign in with email and password");
        System.out.println("  logout                     remove the sign-in");
        System.out.println("  status | logs | ui         what is happening; the window");
        System.out.println("  clock-in CODE              start work in workspace CODE");
        System.out.println("  break REASON | resume      pause and continue collection");
        System.out.println("  clock-out                  finish; upload follows automatically");
        System.out.println("  recover                    acknowledge an interrupted session");
        System.out.println("  monitor [on|off|status]    log monitoring (off until you enable it)");
        System.out.println("  activity [on|off|status]   idle time and input recency (off until you enable it)");
        System.out.println("  apps [on|off|status]       foreground application usage (off until you enable it)");
        System.out.println("  screenshots [on|off|status] screen images of one display (off until you enable it)");
        System.out.println("  screenshots display auto|N  auto (default): the primary display, detected at every capture; N: one display you choose");
        System.out.println("  domains [on|off|status]    browser domains via the Chromium extension (off until you enable it)");
        System.out.println("  live [on|off|status]       send start/break/resume/finish while a session runs, not after (off until you enable it)");
        System.out.println("  live-evidence [on|off|status]     send the evidence you enabled in one-minute batches while a session runs (off until you enable it)");
        System.out.println("  live-screenshots [on|off|status]  also send screenshots while a session runs (a further, separate choice)");
        System.out.println("  data [status|delete]       local data kept by uninstall; delete it only on request (stops first, asks to confirm, never touches the server)");
        System.out.println("  browser install|uninstall  register the native-messaging host (--extension-id ID [--browser NAME])");
        System.out.println("  rating                     the latest activity-based rating, with its breakdown and coverage");
        System.out.println("  findings                   latest explainable results of log monitoring");
        System.out.println("  upload [session-id]        retry pending uploads now");
        System.out.println("  shots | fetch-shot ID      local and uploaded screenshots");
        System.out.println("  agent install | uninstall  start at login");
        System.out.println("  collect                    foreground diagnostic collector (no agent)");
    }
}
