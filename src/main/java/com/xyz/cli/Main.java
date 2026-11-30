package com.xyz.cli;

import com.xyz.agent.AgentException;
import com.xyz.agent.Session;
import com.xyz.agent.SessionState;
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
import com.xyz.sync.AppContext;
import com.xyz.sync.Outbox;
import com.xyz.sync.Recovery;
import com.xyz.sync.Uploader;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * {@code xyz} command line. Thin wrapper over {@link com.xyz.agent.AgentService}
 * and the Milestone B sync layer: no independent session state lives here.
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
            AppContext ctx = AppContext.open();
            switch (cmd) {
                case "status": {
                    printStatus(ctx);
                    return 0;
                }
                case "login": {
                    return login(ctx, flag(args, "--timeout-minutes"));
                }
                case "logout": {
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
                    Session s = ctx.agent().clockIn(ws, ctx.employeeFor(ws == null ? "" : ws.trim()));
                    System.out.println("clocked in: session " + s.sessionId()
                            + " workspace " + s.workspaceCode()
                            + (s.employeeId() == null ? " (local-only: not signed in)" : ""));
                    return 0;
                }
                case "break": {
                    String msg = flag(args, "-m");
                    if (msg == null) {
                        msg = flag(args, "--message");
                    }
                    Session s = ctx.agent().startBreak(msg);
                    System.out.println("on break: " + s.breakReason()
                            + " (collection paused)");
                    return 0;
                }
                case "resume": {
                    Session s = ctx.agent().resume();
                    System.out.println("resumed: session " + s.sessionId());
                    return 0;
                }
                case "--clock-out":
                case "clock-out": {
                    Session s = ctx.agent().clockOut();
                    System.out.println("clocked out: session " + s.sessionId()
                            + " (local closure; upload with xyz upload)");
                    return 0;
                }
                case "upload": {
                    String only = args.length >= 2 ? args[1] : null;
                    return upload(ctx, only);
                }
                case "recover": {
                    return recover(ctx);
                }
                case "collect": {
                    return collect(ctx, args);
                }
                case "shots": {
                    return shots(ctx);
                }
                case "fetch-shot": {
                    return fetchShot(ctx, args);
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
        } catch (IOException e) {
            System.err.println("storage error: " + e.getMessage());
            return 1;
        }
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
                System.out.println("note: sign-in is memory-only for this process "
                        + "(auth.persist-tokens=false).");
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

    static int fetchShot(AppContext ctx, String[] args) {
        if (args.length < 2 || args[1].startsWith("-")) {
            System.err.println("usage: xyz fetch-shot <shot-id> [--out path]");
            return 2;
        }
        String shotId = args[1];
        String out = flag(args, "--out");
        try {
            SupabaseConfig config = ctx.config();
            if (config == null) {
                System.err.println("config/auth: no xyz.properties (see xyz login).");
                return 4;
            }
            if (ctx.auth().current() == null) {
                System.err.println("config/auth: not signed in. Run xyz login first.");
                return 4;
            }
            EvidenceStore.IndexEntry entry = ctx.evidence().findShot(shotId);
            if (entry == null) {
                System.err.println("error: unknown shot " + shotId
                        + " (not captured on this machine).");
                return 3;
            }
            Session session = findSession(ctx, entry.sessionId());
            if (session == null || !ctx.bindingFor(session).bound()) {
                System.err.println("error: shot's session is not attributable to you.");
                return 3;
            }
            SupabaseClient client = new SupabaseClient(config);
            AuthState login = ctx.auth().current();
            byte[] bytes = client.downloadObject(login.accessToken(), entry.objectPath());
            String sha = RobotScreenshots.sha256Hex(bytes);
            if (!sha.equals(entry.sha256())) {
                System.err.println("error: checksum mismatch (transfer corrupt).");
                return 1;
            }
            java.nio.file.Path dest = out == null
                    ? ctx.store().dir().resolve("retrieved-" + shotId + ".jpg")
                    : java.nio.file.Paths.get(out);
            java.nio.file.Files.write(dest, bytes);
            try {
                java.nio.file.Files.setPosixFilePermissions(dest, java.util.Set.of(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
            } catch (IOException | UnsupportedOperationException ignored) {
                // Best effort.
            }
            System.out.println("retrieved " + shotId + " (" + bytes.length
                    + " bytes, sha256 verified) -> " + dest);
            return 0;
        } catch (AuthException e) {
            System.err.println("config/auth: " + e.getMessage());
            return 4;
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            return 1;
        }
    }

    private static Session findSession(AppContext ctx, String sessionId) throws IOException {
        Session current = ctx.agent().status();
        if (sessionId.equals(current.sessionId())) {
            return current;
        }
        for (Outbox.Pending p : ctx.outbox().pending()) {
            if (sessionId.equals(p.session().sessionId())) {
                return p.session();
            }
        }
        return null;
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

    static int recover(AppContext ctx) {
        try {
            Recovery.Notice notice = Recovery.pending(ctx.store().dir());
            if (notice == null || "?".equals(notice.sessionId())) {
                System.out.println("nothing to recover: no interrupted session on this machine.");
                return 0;
            }
            System.out.println(Recovery.summarize(notice, ctx.evidence()));
            if (Recovery.acknowledge(ctx.store().dir())) {
                System.out.println("acknowledged: collection may resume from now on.");
            } else {
                System.out.println("already acknowledged: waiting for the collector to resume.");
            }
            return 0;
        } catch (Exception e) {
            System.err.println("error: cannot recover (" + e.getMessage() + ").");
            return 1;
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

    static void printStatus(AppContext ctx) throws IOException {
        Session s = ctx.agent().status();
        SupabaseConfig config = ctx.config();
        AuthState login = ctx.auth().current();
        System.out.println(config == null
                ? "supabase: not configured (local mode)"
                : "supabase: " + hostOf(config.url()));
        System.out.println(login == null
                ? "identity: not signed in"
                : "identity: " + describeIdentity(login)
                        + (login.isExpired() ? " (expired: refresh on next upload)" : ""));
        if (login != null) {
            List<Membership> cached = ctx.memberships().load(login.userId());
            System.out.println("memberships: " + (cached.isEmpty() ? "none cached (login refreshes)"
                    : String.join(", ", cached.stream().map(Membership::workspaceCode).toList())));
        }
        System.out.println("state: " + s.state());
        if (!"none".equals(s.sessionId())) {
            System.out.println("session: " + s.sessionId());
            System.out.println("workspace: " + s.workspaceCode());
            if (s.clockInTime() != null) {
                System.out.println("clock-in: " + s.clockInTime());
                Instant end = s.clockOutEpochMilli() == null
                        ? Instant.now() : Instant.ofEpochMilli(s.clockOutEpochMilli());
                Duration d = Duration.between(s.clockInTime(), end);
                System.out.println("elapsed: " + format(d)
                        + (s.clockOutEpochMilli() == null ? " (ongoing)" : " (final)"));
            }
            if (s.state() == SessionState.ON_BREAK) {
                System.out.println("break: " + s.breakReason());
            }
            System.out.println("collection: " + (s.isCollectionPaused() ? "paused" : "allowed"));
            if (s.clockOutEpochMilli() != null && !"none".equals(s.sessionId())) {
                Outbox outbox = ctx.outbox();
                boolean up = outbox.isUploaded(s.sessionId());
                boolean pend = outbox.pending().stream()
                        .anyMatch(p -> p.session().sessionId().equals(s.sessionId()));
                System.out.println("upload: " + (up ? "confirmed by server"
                        : pend ? "pending (xyz upload to retry)"
                        : s.employeeId() == null ? "local-only (recorded before sign-in)"
                        : "awaiting snapshot (xyz upload regenerates)"));
            } else if (s.isActive()) {
                System.out.println("note: session is open (no clock-out recorded yet).");
            }
            if (s.clockOutEpochMilli() == null && s.state() == SessionState.CLOCKED_OUT) {
                System.out.println("note: never clocked in on this machine.");
            }
        } else {
            System.out.println("no session on this machine yet.");
        }
        Outbox.LastUpload last = ctx.outbox().lastUpload();
        Outbox.Failure failure = ctx.outbox().lastFailure();
        boolean failed = failure != null
                && (last == null || failure.atEpochMilli() >= last.atEpochMilli());
        System.out.println("pending uploads: " + ctx.outbox().pendingCount());
        System.out.println("upload state: "
                + (ctx.outbox().uploadInProgress() ? "in-progress (another process is uploading)"
                : failed ? "failed"
                : last == null ? "idle (nothing confirmed yet)" : "ok (last run clean)"));
        System.out.println("last upload: " + (last == null ? "n/a"
                : last.sessionId() + " at " + Instant.ofEpochMilli(last.atEpochMilli())));
        if (failed) {
            System.out.println("last failure: "
                    + (failure.sessionId() == null ? "" : failure.sessionId() + " ")
                    + "at " + Instant.ofEpochMilli(failure.atEpochMilli())
                    + ": " + failure.message());
            System.out.println("next action: " + Outbox.suggestAction(failure.message()));
        } else if (ctx.outbox().pendingCount() > 0 && ctx.auth().current() == null) {
            System.out.println("next action: run xyz login, then xyz upload");
        }
        Recovery.Notice notice = Recovery.pending(ctx.store().dir());
        if (notice != null && "?".equals(notice.sessionId())) {
            System.out.println("recovery: local recovery state is unreadable; "
                    + "run xyz recover to clear it, or inspect recovery.json (nothing deleted).");
        } else {
            if (s.isActive() && !heartbeatActive(ctx)) {
                // No live collector: an open session means an unrecorded gap.
                Recovery.noteIfAbsent(ctx.store().dir(), s);
                notice = Recovery.pending(ctx.store().dir());
            }
            if (notice != null && notice.sessionId().equals(s.sessionId())) {
                System.out.println("recovery: " + Recovery.summarize(notice, ctx.evidence()));
            }
        }
        printCollector(ctx, s);
    }

    static boolean heartbeatActive(AppContext ctx) {
        var hb = CollectorEngine.readHeartbeat(ctx.store().dir());
        return hb.isPresent() && hb.get().active();
    }

    static void printCollector(AppContext ctx, Session s) {
        try {
            var hb = CollectorEngine.readHeartbeat(ctx.store().dir());
            if (hb.isPresent() && hb.get().active()) {
                System.out.println("collector: running (pid " + hb.get().pid()
                        + ", last tick " + (hb.get().lastTickEpochMilli() == null ? "?"
                        : Instant.ofEpochMilli(hb.get().lastTickEpochMilli()))
                        + (hb.get().lastError() == null ? "" : " [! " + hb.get().lastError() + "]")
                        + ")");
            } else {
                System.out.println("collector: not running (start with xyz collect)"
                        + (hb.isPresent() && hb.get().lastError() != null
                        ? " [! " + hb.get().lastError() + "]" : ""));
            }
            EvidenceStore evidence = ctx.evidence();
            int samples = 0;
            int pendingShots = 0;
            int totalShots = 0;
            String lastSample = "none yet";
            String lastCapture = "none yet";
            for (String sid : evidence.sessionsWithEvidence()) {
                var list = evidence.pendingSamples(sid);
                samples += list.size();
                if (sid.equals(s.sessionId()) && !list.isEmpty()) {
                    var latest = list.get(list.size() - 1);
                    lastSample = (latest.cpuPct() == null ? "cpu n/a"
                            : String.format("cpu %.0f%%", latest.cpuPct()))
                            + (latest.memUsedBytes() == null || latest.memTotalBytes() == null
                            ? ", mem n/a" : ", mem " + latest.memUsedBytes() / 1048576
                            + "/" + latest.memTotalBytes() / 1048576 + "MB")
                            + (latest.error() == null ? "" : " (" + latest.error() + ")");
                }
                var all = evidence.allShots(sid);
                totalShots += all.size();
                for (var shot : all) {
                    if (!"done".equals(shot.uploadState())) {
                        pendingShots++;
                    }
                    if (sid.equals(s.sessionId())) {
                        lastCapture = shot.atEpochMilli() + " " + shot.widthPx() + "x"
                                + shot.heightPx() + " " + shot.uploadState()
                                + (shot.lastError() == null ? "" : " (" + shot.lastError() + ")");
                    }
                }
            }
            System.out.println("telemetry: " + samples + " pending samples"
                    + ("none".equals(s.sessionId()) ? "" : " · last: " + lastSample));
            System.out.println("screenshots: " + pendingShots + "/" + totalShots + " pending"
                    + ("none".equals(s.sessionId()) ? "" : " · last: " + lastCapture));
            long maxBytes = ctx.config() == null ? 256L * 1024L * 1024L
                    : ctx.config().maxStoreBytes();
            System.out.println("evidence storage: " + evidence.storageBytes()
                    + " / " + maxBytes + " bytes");
        } catch (IOException e) {
            System.out.println("collector: ? (" + e.getMessage() + ")");
        }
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

    private static String hostOf(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (Exception e) {
            return url;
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

    private static String format(Duration d) {
        long s = d.getSeconds();
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private static void usage() {
        System.out.println("usage: xyz <status|login|logout|--clock-in --workspace CODE|"
                + "break -m MSG|resume|--clock-out|upload [session-id]|recover|collect|shots|fetch-shot ID>");
        System.out.println("Milestone B: email sign-in is pending; login uses the configured OAuth provider.");
        System.out.println("collect: foreground daemon (Ctrl-C stops); only one collector runs at a time.");
        System.out.println("recover: acknowledge an interrupted session so collection may resume.");
    }
}
