package com.xyz.sync;

import com.xyz.agent.Session;
import com.xyz.collect.EvidenceStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Restart-recovery marker for unfinished sessions. When a collector starts
 * and finds an <i>already-running</i> session (clock-in predates this
 * collector run), collection stays paused until the employee explicitly
 * acknowledges the interruption ({@code xyz recover} or the UI button).
 * The original session record is never modified; only this sidecar changes.
 * Nothing is recorded as observed coverage for the gap.
 */
public final class Recovery {
    public record Notice(String sessionId, String state, long clockInEpochMilli,
                         long noticedAtEpochMilli, boolean acknowledged) {
        public Notice(String sessionId, String state, long clockInEpochMilli,
                      long noticedAtEpochMilli) {
            this(sessionId, state, clockInEpochMilli, noticedAtEpochMilli, false);
        }
    }

    private Recovery() {}

    static Path file(Path homeDir) {
        return homeDir.resolve("recovery.json");
    }

    /**
     * Records the interruption once per session (keeps the first notice for
     * the same session, replaces a stale notice for a different one).
     */
    public static void noteIfAbsent(Path homeDir, Session session) {
        try {
            if (session == null || !session.isActive()) {
                return;
            }
            Notice existing = pending(homeDir);
            if (existing != null && session.sessionId().equals(existing.sessionId())) {
                return;
            }
            write(homeDir, session);
        } catch (IOException ignored) {
            // Marker is best effort; the engine error path still pauses safely.
        }
    }

    static void write(Path homeDir, Session session) throws IOException {
        String json = "{\"sessionId\":" + q(session.sessionId())
                + ",\"state\":" + q(session.state().name())
                + ",\"clockIn\":" + session.clockInEpochMilli()
                + ",\"noticedAt\":" + System.currentTimeMillis() + "}";
        Path f = file(homeDir);
        Files.writeString(f, json, StandardCharsets.UTF_8);
        EvidenceStore.restrict(f);
    }

    /** Re-marks a stale acknowledgement as pending (safe side: pause again). */
    static void repend(Path homeDir, Session session) {
        try {
            write(homeDir, session);
        } catch (IOException ignored) {
            // Best effort; the engine still pauses via lastError.
        }
    }

    /**
     * Acknowledges a pending interruption (explicit employee action).
     * Returns true when an unacknowledged notice became acknowledged.
     */
    public static boolean acknowledge(Path homeDir) {
        try {
            Notice existing = pending(homeDir);
            if (existing == null || existing.acknowledged()
                    || "?".equals(existing.sessionId())) {
                return false;
            }
            Path f = file(homeDir);
            String json = "{\"sessionId\":" + q(existing.sessionId())
                    + ",\"state\":" + q(existing.state())
                    + ",\"clockIn\":" + existing.clockInEpochMilli()
                    + ",\"noticedAt\":" + System.currentTimeMillis()
                    + ",\"ack\":\"acknowledged\"}";
            Files.writeString(f, json, StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Returns the pending notice, or null. Corrupt files count as pending. */
    public static Notice pending(Path homeDir) {
        Path f = file(homeDir);
        try {
            if (!Files.isRegularFile(f)) {
                return null;
            }
            String json = Files.readString(f, StandardCharsets.UTF_8);
            String sid = raw(json, "sessionId");
            if (sid == null) {
                return new Notice("?", "UNKNOWN", 0L, System.currentTimeMillis(), false);
            }
            String clockIn = raw(json, "clockIn");
            String noticed = raw(json, "noticedAt");
            return new Notice(sid, raw(json, "state"),
                    clockIn == null ? 0L : Long.parseLong(clockIn),
                    noticed == null ? 0L : Long.parseLong(noticed),
                    "acknowledged".equals(raw(json, "ack")));
        } catch (Exception e) {
            return new Notice("?", "UNKNOWN", 0L, System.currentTimeMillis(), false);
        }
    }

    public static void clear(Path homeDir) {
        try {
            Files.deleteIfExists(file(homeDir));
        } catch (IOException ignored) {
            // Best effort.
        }
    }

    /**
     * Honest interruption summary: last persisted state, last recorded
     * evidence (if any), and an explicit statement that the gap in between
     * was NOT recorded. Never invents an end time.
     */
    public static String summarize(Notice notice, EvidenceStore evidence) {
        StringBuilder sb = new StringBuilder();
        sb.append("Session ").append(notice.sessionId())
                .append(" was ").append(notice.state());
        if (notice.clockInEpochMilli() > 0) {
            sb.append(" since ").append(Instant.ofEpochMilli(notice.clockInEpochMilli()));
        }
        sb.append(" when a restart was noticed.");
        try {
            List<String> lines = lastEvidence(evidence, notice.sessionId());
            if (lines.isEmpty()) {
                sb.append(" No telemetry or screenshots were recorded for it on this machine.");
            } else {
                sb.append(" Last recorded evidence: ").append(String.join("; ", lines));
                sb.append(". The gap between then and now is NOT coverage: nothing was recorded.");
            }
        } catch (IOException e) {
            sb.append(" Local evidence could not be read (").append(e.getMessage()).append(").");
        }
        sb.append(" Acknowledge to resume collection, or clock out to close the session.");
        return sb.toString();
    }

    private static List<String> lastEvidence(EvidenceStore evidence, String sessionId)
            throws IOException {
        List<com.xyz.collect.TelemetrySample> samples = evidence.pendingSamples(sessionId);
        List<EvidenceStore.Shot> shots = evidence.allShots(sessionId);
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (!samples.isEmpty()) {
            out.add("telemetry at "
                    + Instant.ofEpochMilli(samples.get(samples.size() - 1).atEpochMilli()));
        }
        if (!shots.isEmpty()) {
            out.add("screenshot at "
                    + Instant.ofEpochMilli(shots.get(shots.size() - 1).atEpochMilli()));
        }
        return out;
    }

    private static String q(String v) {
        return v == null ? "null"
                : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String raw(String json, String key) {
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
}
