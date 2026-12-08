package com.keyring.daemon;

import com.keyring.agent.Session;
import com.keyring.agent.SessionState;
import com.keyring.auth.AuthState;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.CollectorEngine;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.RobotScreenshots;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.sync.AppContext;
import com.keyring.sync.Outbox;
import com.keyring.sync.Recovery;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One description of local state for every frontend. Built by the agent for
 * its clients, and by the CLI itself when no agent is running. Read-only.
 */
public final class StatusReport {
    private StatusReport() {}

    /** For the CLI without an agent: loads the stored sign-in first. */
    public static Map<String, Object> buildLocal(AppContext ctx) throws IOException {
        ctx.auth().current();
        return build(ctx);
    }

    public static Map<String, Object> build(AppContext ctx) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        Session s;
        try {
            s = ctx.agent().status();
        } catch (IOException e) {
            s = Session.idle();
            m.put("recovery", e.getMessage() + ". Run keyring recover to set it aside.");
        }
        SupabaseConfig config = ctx.config();
        AuthState login = ctx.auth().cached(); // never block on a keyring
        m.put("connection", config == null
                ? "not configured (local mode)" : hostOf(config.url()));
        m.put("identity", login == null ? "not signed in"
                : (login.email() == null ? login.userId()
                : login.email() + " (" + login.userId() + ")")
                + (login.isExpired() ? " (expired: refresh on next upload)" : ""));
        m.put("signedIn", login != null);
        if (login != null && ctx.auth().signInNeeded()) {
            m.put("identity", m.get("identity") + " — sign-in needed (keyring login)");
        }
        if (login != null && ctx.offlineExpiry(login.userId()) != null) {
            m.put("authorization", ctx.offlineExpiry(login.userId()));
        }
        String memberships = null;
        if (login != null) {
            List<Membership> cached = ctx.memberships().load(login.userId());
            memberships = cached.isEmpty() ? "none cached (login refreshes)"
                    : String.join(", ", cached.stream().map(Membership::workspaceCode).toList());
        }
        m.put("memberships", memberships);

        boolean exists = !"none".equals(s.sessionId());
        m.put("state", s.state().name());
        m.put("active", s.isActive());
        m.put("sessionId", exists ? s.sessionId() : null);
        m.put("workspace", exists ? s.workspaceCode() : null);
        m.put("clockIn", exists && s.clockInTime() != null ? s.clockInEpochMilli() : null);
        m.put("clockOut", s.clockOutEpochMilli());
        m.put("breakReason", s.state() == SessionState.ON_BREAK ? s.breakReason() : null);

        Recovery.Notice notice = Recovery.pending(ctx.store().dir());
        boolean relevant = notice != null
                && ("?".equals(notice.sessionId())
                || (s.isActive() && notice.sessionId().equals(s.sessionId())));
        m.put("recoveryNeeded", relevant && !notice.acknowledged());
        if (!m.containsKey("recovery")) m.put("recovery", !relevant ? null : "?".equals(notice.sessionId())
                ? "local recovery state is unreadable (recovery.json kept)"
                : notice.acknowledged() ? "acknowledged; collection resumes while running"
                : safeSummary(ctx, notice));

        var hb = CollectorEngine.readHeartbeat(ctx.store().dir());
        boolean collectorUp = hb.isPresent() && hb.get().active();
        m.put("collectorActive", collectorUp);
        m.put("collectorPid", collectorUp ? hb.get().pid() : null);
        m.put("collectorLastTick", collectorUp ? hb.get().lastTickEpochMilli() : null);
        m.put("collectorError", hb.isPresent() ? hb.get().lastError() : null);

        if (ctx.auth().problem() != null) {
            m.put("authorization", ctx.auth().problem());
        }
        com.keyring.analysis.MonitoringSettings.State monitoring = ctx.monitoring().load();
        m.put("monitoringEnabled", monitoring.enabled());
        m.put("activityEnabled", ctx.activity().allowed());
        m.put("appsEnabled", ctx.apps().allowed());
        m.put("domainsEnabled", ctx.domains().allowed());
        m.put("screenshotsEnabled", ctx.screenshots().allowed());
        m.put("screenshotsRenewal", ctx.screenshots().renewalRequired());
        m.put("liveEnabled", ctx.live().allowed());
        m.put("liveRenewal", ctx.live().renewalRequired());
        m.put("liveEvidenceEnabled", ctx.liveEvidence().allowed());
        m.put("liveScreenshotsEnabled", ctx.liveScreenshots().allowed());
        evidence(ctx, s, m);
        uploads(ctx, s, m);
        return m;
    }

    private static String safeSummary(AppContext ctx, Recovery.Notice notice) {
        return Recovery.summarize(notice, ctx.evidence());
    }

    private static void evidence(AppContext ctx, Session s, Map<String, Object> m) {
        try {
            if (ctx.protector() != null && ctx.protector().problem() != null) {
                throw new IOException(ctx.protector().problem());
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
                    if (!com.keyring.collect.EvidenceStore.isFinished(shot)) {
                        pendingShots++;
                    }
                    if (sid.equals(s.sessionId())) {
                        lastCapture = Instant.ofEpochMilli(shot.atEpochMilli()) + " "
                                + shot.widthPx() + "x" + shot.heightPx() + " "
                                + shot.uploadState() + (shot.lastError() == null
                                ? "" : " (" + shot.lastError() + ")");
                    }
                }
            }
            long max = ctx.config() == null ? 256L * 1024L * 1024L : ctx.config().maxStoreBytes();
            int damaged = 0;
            for (String sid : evidence.sessionsWithEvidence()) {
                damaged += evidence.damagedRecords(sid);
            }
            m.put("damagedRecords", damaged);
            m.put("encryption", ctx.protector() == null ? "off"
                    : "on (key in " + ctx.protector().backend() + ")");
            int analysisPending = 0;
            for (String sid : evidence.sessionsWithEvidence()) {
                analysisPending += evidence.analysisWindowCount(sid);
            }
            m.put("analysisWindowsPending", analysisPending);
            int activityPending = 0;
            for (String sid : evidence.sessionsWithEvidence()) {
                activityPending += evidence.activityWindowCount(sid);
            }
            m.put("activityWindowsPending", activityPending);
            m.put("analysisWindowsConfirmed", ctx.uploader().analysisWindowsConfirmed());
            m.put("samplesPending", samples);
            m.put("lastSample", lastSample);
            m.put("shotsPending", pendingShots);
            m.put("shotsTotal", totalShots);
            m.put("lastCapture", lastCapture);
            m.put("storageBytes", evidence.storageBytes());
            m.put("storageMaxBytes", max);
        } catch (IOException | RuntimeException e) {
            m.put("evidenceError", String.valueOf(e.getMessage()));
        }
        float quality = ctx.config() == null ? 0.7f : ctx.config().shotQuality();
        ScreenshotProvider.Probe probe = new RobotScreenshots(quality).probe();
        m.put("screenshotProvider", probe.status().name().toLowerCase()
                + (probe.error() == null ? "" : " (" + probe.error() + ")"));
    }

    private static void uploads(AppContext ctx, Session s, Map<String, Object> m) {
        Outbox outbox = ctx.outbox();
        Outbox.PendingResult pending = outbox.pendingLenient();
        m.put("pendingSessions", pending.pendings().size());
        m.put("partialSessions", (int) pending.pendings().stream()
                .filter(p -> outbox.isPartial(p.session().sessionId())).count());
        m.put("corruptSnapshots", pending.errors().size());
        if (!"none".equals(s.sessionId()) && s.clockOutEpochMilli() != null) {
            boolean waiting = pending.pendings().stream()
                    .anyMatch(p -> p.session().sessionId().equals(s.sessionId()));
            m.put("sessionUpload", outbox.isUploaded(s.sessionId()) ? "confirmed by server"
                    : waiting && outbox.isPartial(s.sessionId())
                    ? "partial (times confirmed by server; evidence pending)"
                    : waiting ? "pending (nothing confirmed yet)"
                    : s.employeeId() == null ? "local-only (recorded before sign-in)"
                    : "awaiting snapshot (keyring upload regenerates)");
        }
        Outbox.LastUpload last = outbox.lastUpload();
        Outbox.Failure failure = outbox.lastFailure();
        boolean failed = failure != null
                && (last == null || failure.atEpochMilli() >= last.atEpochMilli());
        m.put("uploadState", outbox.uploadInProgress() ? "in-progress"
                : failed ? "failed"
                : last == null ? "idle (nothing confirmed yet)" : "ok (last run clean)");
        m.put("lastUpload", last == null ? null
                : last.sessionId() + " at " + Instant.ofEpochMilli(last.atEpochMilli()));
        if (failed) {
            m.put("lastFailure", (failure.sessionId() == null ? "" : failure.sessionId() + " ")
                    + "at " + Instant.ofEpochMilli(failure.atEpochMilli())
                    + ": " + failure.message());
            m.put("nextAction", Outbox.suggestAction(failure.message()));
        } else if (!pending.pendings().isEmpty() && ctx.auth().cached() == null) {
            m.put("nextAction", "run keyring login, then keyring upload");
        }
    }

    /** Plain-text rendering used by {@code keyring status}. */
    public static String render(Map<String, Object> m) {
        StringBuilder out = new StringBuilder();
        if (m.get("agent") instanceof Map<?, ?> agent) {
            line(out, "agent", "running (pid " + agent.get("pid") + ")");
        } else {
            line(out, "agent", "not running (start with keyring agent start)");
        }
        line(out, "supabase", m.get("connection"));
        line(out, "identity", m.get("identity"));
        optional(out, "memberships", m.get("memberships"));
        optional(out, "authorization", m.get("authorization"));
        line(out, "state", m.get("state"));
        if (m.get("sessionId") != null) {
            line(out, "session", m.get("sessionId"));
            line(out, "workspace", m.get("workspace"));
            if (m.get("clockIn") instanceof Number in) {
                line(out, "clock-in", Instant.ofEpochMilli(in.longValue()));
                boolean ongoing = !(m.get("clockOut") instanceof Number);
                long end = ongoing ? System.currentTimeMillis()
                        : ((Number) m.get("clockOut")).longValue();
                long secs = Duration.ofMillis(end - in.longValue()).getSeconds();
                line(out, "elapsed", String.format("%d:%02d:%02d", secs / 3600,
                        (secs % 3600) / 60, secs % 60) + (ongoing ? " (ongoing)" : " (final)"));
            }
            optional(out, "break", m.get("breakReason"));
            line(out, "collection", "RUNNING".equals(m.get("state")) ? "allowed" : "paused");
            optional(out, "upload", m.get("sessionUpload"));
        } else {
            out.append("no session on this machine yet.\n");
        }
        line(out, "pending uploads", m.get("pendingSessions")
                + (m.get("partialSessions") instanceof Number n && n.intValue() > 0
                ? " (" + n + " partial)" : ""));
        if (m.get("sync") instanceof Map<?, ?> sync) {
            line(out, "sync", sync.get("state") + " - " + sync.get("detail")
                    + (sync.get("retryAt") == null ? "" : " (retry at " + sync.get("retryAt") + ")"));
        }
        if (m.get("corruptSnapshots") instanceof Number c && c.intValue() > 0) {
            line(out, "corrupt snapshots", c + " (kept under outbox/pending for inspection)");
        }
        line(out, "upload state", m.get("uploadState"));
        line(out, "last upload", m.get("lastUpload") == null ? "n/a" : m.get("lastUpload"));
        optional(out, "last failure", m.get("lastFailure"));
        optional(out, "next action", m.get("nextAction"));
        optional(out, "recovery", m.get("recovery"));
        if (Boolean.TRUE.equals(m.get("collectorActive"))) {
            Object tick = m.get("collectorLastTick");
            line(out, "collector", "running (pid " + m.get("collectorPid") + ", last tick "
                    + (tick instanceof Number t && t.longValue() > 0
                    ? Instant.ofEpochMilli(t.longValue()) : "?")
                    + (m.get("collectorError") == null ? "" : " [! " + m.get("collectorError") + "]")
                    + ")");
        } else {
            line(out, "collector", "not running"
                    + (Boolean.TRUE.equals(m.get("active")) ? " (this interval is not recorded)" : ""));
        }
        if (m.get("collectors") instanceof Map<?, ?> collectors) {
            collectors.forEach((kind, state) -> line(out, kind.toString(), state));
        }
        renderMonitoring(out, m);
        if (m.get("evidenceError") != null) {
            line(out, "evidence", "unreadable: " + m.get("evidenceError"));
        } else {
            optional(out, "encryption", m.get("encryption"));
            if (m.get("damagedRecords") instanceof Number d && d.intValue() > 0) {
                line(out, "damaged records", d + " (kept for diagnosis, not uploaded)");
            }
            line(out, "telemetry", m.get("samplesPending") + " pending samples · last: "
                    + m.get("lastSample"));
            line(out, "screenshots", m.get("shotsPending") + "/" + m.get("shotsTotal")
                    + " pending · last: " + m.get("lastCapture")
                    + " · provider " + m.get("screenshotProvider"));
            line(out, "evidence storage", m.get("storageBytes") + " / "
                    + m.get("storageMaxBytes") + " bytes");
        }
        return out.toString();
    }

    /** Just the work-activity part of the status (for "keyring activity" and "keyring apps"). */
    @SuppressWarnings("unchecked")
    /** Shown instead of a bare "OFF" when an opt-in exists for older screenshot wording: it is not honoured, so nothing is captured. */
    static final String RENEWAL_TEXT = "OFF - renewed acknowledgment required: your earlier opt-in was given for older wording and is NOT honoured; "
            + "nothing is captured (read the current text and acknowledge it: keyring screenshots on)";

    private static String liveEvidenceDetail(Map<String, Object> m) {
        if (!(m.get("liveEvidence") instanceof Map<?, ?> l)) {
            return "";
        }
        return " - " + l.get("state") + (l.get("detail") == null ? "" : ": " + l.get("detail")) + " (" + l.get("minutesSent") + " minute batches sent, " + l.get("minutesWaiting") + " waiting)";
    }

    private static String liveDetail(Map<String, Object> m) {
        if (!(m.get("live") instanceof Map<?, ?> l)) {
            return "";
        }
        return " - " + l.get("state") + (l.get("detail") == null ? "" : ": " + l.get("detail"))
                + " (" + l.get("sent") + " sent, " + l.get("waiting") + " waiting)";
    }

    public static String renderActivity(Map<String, Object> m) {
        StringBuilder out = new StringBuilder();
        boolean idleOn = Boolean.TRUE.equals(m.get("activityEnabled"));
        boolean appsOn = Boolean.TRUE.equals(m.get("appsEnabled"));
        if (!(m.get("activity") instanceof Map<?, ?> raw)) {
            line(out, "activity monitoring", idleOn ? "ON, but the agent is not running" : "OFF (enable: keyring activity on)");
            line(out, "application monitoring", appsOn ? "ON, but the agent is not running" : "OFF (enable: keyring apps on)");
            line(out, "browser domain monitoring", Boolean.TRUE.equals(m.get("domainsEnabled")) ? "ON, but the agent is not running" : "OFF (enable: keyring domains on)");
            line(out, "screenshots", Boolean.TRUE.equals(m.get("screenshotsEnabled")) ? "ON, but the agent is not running"
                    : Boolean.TRUE.equals(m.get("screenshotsRenewal")) ? RENEWAL_TEXT : "OFF (enable: keyring screenshots on)");
            line(out, "live evidence", Boolean.TRUE.equals(m.get("liveEvidenceEnabled")) ? "ON, but the agent is not running" : "OFF (enable: keyring live-evidence on)");
            line(out, "live screenshots", Boolean.TRUE.equals(m.get("liveScreenshotsEnabled")) ? "ON, but the agent is not running" : "OFF (enable: keyring live-screenshots on)");
            line(out, "live updates", Boolean.TRUE.equals(m.get("liveEnabled")) ? "ON, but the agent is not running"
                    : Boolean.TRUE.equals(m.get("liveRenewal")) ? "OFF - renewed acknowledgment required (keyring live on)" : "OFF (enable: keyring live on)");
            return out.toString();
        }
        Map<String, Object> a = (Map<String, Object>) raw;
        line(out, "worker", a.get("state") + ", " + a.get("reason"));
        if (Boolean.TRUE.equals(a.get("enabled"))) {
            line(out, "activity monitoring", "ON - source " + a.get("source") + " (" + a.get("sourceState")
                    + (a.get("sourceDetail") == null ? "" : ": " + a.get("sourceDetail")) + ")");
            line(out, "  now", (a.get("current") == null ? "not measuring" : String.valueOf(a.get("current")))
                    + " (below-threshold = input within the last " + a.get("idleThresholdSec") + " s; idle = longer)");
        } else {
            line(out, "activity monitoring", "OFF (enable: keyring activity on)");
        }
        if (Boolean.TRUE.equals(a.get("appsEnabled"))) {
            line(out, "application monitoring", "ON - source " + a.get("appSource") + " (" + a.get("appSourceState")
                    + (a.get("appSourceDetail") == null ? "" : ": " + a.get("appSourceDetail")) + ")");
            line(out, "  foreground", a.get("currentApp") == null ? "not recording" : String.valueOf(a.get("currentApp")));
        } else {
            line(out, "application monitoring", "OFF (enable: keyring apps on)");
        }
        if (Boolean.TRUE.equals(a.get("domainsEnabled"))) {
            line(out, "browser domain monitoring", "ON - " + (a.get("currentDomain") == null ? "not recording"
                    : String.valueOf(a.get("currentDomain"))));
        } else {
            line(out, "browser domain monitoring", "OFF (enable: keyring domains on)");
        }
        line(out, "screenshots", (Boolean.TRUE.equals(m.get("screenshotsEnabled")) ? "ON"
                : Boolean.TRUE.equals(m.get("screenshotsRenewal")) ? RENEWAL_TEXT : "OFF (enable: keyring screenshots on)")
                + (m.get("screenshotState") == null ? "" : " - capture " + m.get("screenshotState")
                + (m.get("screenshotDetail") == null ? "" : ": " + m.get("screenshotDetail"))));
        line(out, "live updates", Boolean.TRUE.equals(a.get("liveEnabled")) ? "ON" + liveDetail(m)
                : Boolean.TRUE.equals(a.get("liveRenewal")) ? "OFF - renewed acknowledgment required (keyring live on)" : "OFF (enable: keyring live on)");
        line(out, "live evidence", Boolean.TRUE.equals(a.get("liveEvidenceEnabled")) ? "ON" + liveEvidenceDetail(m) : "OFF (enable: keyring live-evidence on)");
        line(out, "live screenshots", Boolean.TRUE.equals(a.get("liveScreenshotsEnabled")) ? "ON" : "OFF (enable: keyring live-screenshots on)");
        line(out, "windows", a.get("windowsFinalized") + " stored, " + a.get("droppedWindows") + " dropped"
                + (m.get("activityWindowsPending") == null ? "" : ", " + m.get("activityWindowsPending") + " waiting for upload"));
        line(out, "note", "unknown time is never counted as idle; input recency is not a count of inputs or a measure"
                + " of work; results are device-reported, not tamper-proof");
        return out.toString();
    }

    /** Just the log-monitoring part of the status (for "keyring monitor"). */
    public static String renderMonitoring(Map<String, Object> m) {
        StringBuilder out = new StringBuilder();
        renderMonitoring(out, m);
        return out.toString();
    }

    @SuppressWarnings("unchecked")
    private static void renderMonitoring(StringBuilder out, Map<String, Object> m) {
        boolean enabled = Boolean.TRUE.equals(m.get("monitoringEnabled"));
        if (!(m.get("analysis") instanceof Map<?, ?> raw)) {
            line(out, "log monitoring", (enabled ? "ON, but the agent is not running" : "OFF")
                    + (enabled ? "" : " (enable: keyring monitor on)"));
            return;
        }
        Map<String, Object> a = (Map<String, Object>) raw;
        boolean on = Boolean.TRUE.equals(a.get("enabled"));
        line(out, "log monitoring", (on ? "ON" : "OFF (enable: keyring monitor on)") + " - "
                + a.get("state") + ", " + a.get("reason"));
        if (!on) {
            return;
        }
        if (a.get("sources") instanceof Map<?, ?> src && !src.isEmpty()) {
            src.forEach((id, s) -> line(out, "  source " + id, ((Map<?, ?>) s).get("state") + " ("
                    + ((Map<?, ?>) s).get("detail") + ")"));
        }
        Object last = a.get("lastEventAt");
        line(out, "  activity", "last event " + (last instanceof Number n
                ? Instant.ofEpochMilli(n.longValue()) : "none yet (no events is normal)")
                + " · " + a.get("eventsProcessed") + " processed · " + a.get("droppedEvents") + " dropped · "
                + a.get("windowsFinalized") + " windows · coverage "
                + (a.get("coverageRatio") instanceof Number c ? Math.round(c.doubleValue() * 1000) / 10.0 + "%" : "n/a"));
        if (m.get("analysisWindowsPending") != null) {
            line(out, "  analysis uploads", m.get("analysisWindowsPending") + " windows waiting, "
                    + m.get("analysisWindowsConfirmed") + " confirmed since the agent started");
        } else {
            line(out, "  analysis uploads", "unknown: local evidence storage is not available");
        }
        if (a.get("findings") instanceof java.util.List<?> fs) {
            if (fs.isEmpty()) {
                line(out, "  findings", "none (device logs only; no productivity assessment is made)");
            }
            for (Object f : fs.stream().limit(3).toList()) {
                Map<?, ?> fm = (Map<?, ?>) f;
                line(out, "  finding", "[" + fm.get("kind") + ", evidence " + fm.get("evidence_quality") + "] "
                        + fm.get("explanation"));
            }
        }
        if (a.get("error") != null) {
            line(out, "  problem", a.get("error") + " -> " + a.get("nextAction"));
        }
    }

    private static void line(StringBuilder out, String key, Object value) {
        out.append(key).append(": ").append(value).append('\n');
    }

    private static void optional(StringBuilder out, String key, Object value) {
        if (value != null) {
            line(out, key, value);
        }
    }

    private static String hostOf(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }
}
