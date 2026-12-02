package com.keyring.sync;

import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Durable pending-upload queue. Each completed session gets its own snapshot
 * file, so closing the app, clocking in again, or retrying never overwrites
 * or duplicates another session's pending record. Snapshots move to
 * {@code uploaded/} only after the server confirms the write.
 */
public final class Outbox {
    /** Server binding resolved at clock-out. Unbound = pre-login session, never uploaded. */
    public record Binding(boolean bound, String tenantId, String workspaceId,
                          String employeeId, String deviceId) {
        public static Binding unbound() {
            return new Binding(false, null, null, null, null);
        }
    }

    public record Pending(Session session, Binding binding, long snapshotAt) {}

    private final Path pendingDir;
    private final Path uploadedDir;
    private final Path uploadsFile;

    public Outbox(SessionStore store) {
        this(store.dir().resolve("outbox"));
    }

    Outbox(Path outboxDir) {
        this.pendingDir = outboxDir.resolve("pending");
        this.uploadedDir = outboxDir.resolve("uploaded");
        this.uploadsFile = outboxDir.resolve("uploads.json");
    }

    /** Snapshots a completed session. No-op when already uploaded or already pending. */
    public synchronized void snapshot(Session done, Binding binding) throws IOException {
        Objects.requireNonNull(done);
        if (done.state() != com.keyring.agent.SessionState.CLOCKED_OUT
                || done.clockOutEpochMilli() == null) {
            return; // Only completed sessions queue for upload.
        }
        Files.createDirectories(pendingDir);
        Files.createDirectories(uploadedDir);
        if (Files.exists(uploadedDir.resolve(done.sessionId() + ".json"))
                || Files.exists(pendingDir.resolve(done.sessionId() + ".json"))) {
            return;
        }
        String json = SessionStore.toJson(done)
                .replaceFirst("\\}$", ",\"snapshotAt\":" + System.currentTimeMillis()
                        + ",\"binding\":" + bindingJson(binding) + "}");
        com.keyring.util.Durable.write(pendingDir.resolve(done.sessionId() + ".json"),
                json);
    }

    /** Regenerates a missing pending snapshot (e.g. outbox write failed at clock-out). */
    public synchronized void ensureSnapshot(Session current, Binding binding) throws IOException {
        snapshot(current, binding);
    }

    public synchronized List<Pending> pending() throws IOException {
        PendingResult r = pendingLenient();
        if (!r.errors().isEmpty()) {
            throw new IOException("unreadable outbox snapshot: " + r.errors().get(0)
                    + " (kept for inspection, nothing deleted)");
        }
        return r.pendings();
    }

    /** Lenient read: corrupt snapshots are reported, never deleted, never fatal. */
    public record PendingResult(List<Pending> pendings, List<String> errors) {}

    public synchronized PendingResult pendingLenient() {
        List<Pending> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        if (!Files.isDirectory(pendingDir)) {
            return new PendingResult(out, errors);
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(pendingDir, "*.json")) {
            for (Path p : ds) {
                try {
                    String json = Files.readString(p, StandardCharsets.UTF_8);
                    Session s = SessionStore.fromJson(json);
                    out.add(new Pending(s, bindingJson(json), snapshotAt(json)));
                } catch (Exception e) {
                    errors.add(p.getFileName() + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            errors.add("outbox unreadable: " + e.getMessage());
        }
        out.sort(Comparator.comparingLong(Pending::snapshotAt));
        return new PendingResult(out, errors);
    }

    public synchronized boolean isUploaded(String sessionId) {
        return Files.exists(uploadedDir.resolve(sessionId + ".json"));
    }

    /** Records that the server confirmed the session and its events (not yet evidence). */
    public synchronized void markBoundariesConfirmed(String sessionId) throws IOException {
        Files.createDirectories(pendingDir);
        com.keyring.util.Durable.write(pendingDir.resolve(sessionId + ".partial"),
                Long.toString(System.currentTimeMillis()));
    }

    public synchronized boolean isPartial(String sessionId) {
        return Files.exists(pendingDir.resolve(sessionId + ".partial"));
    }

    public synchronized void markUploaded(String sessionId) throws IOException {
        Files.deleteIfExists(pendingDir.resolve(sessionId + ".partial"));
        Path src = pendingDir.resolve(sessionId + ".json");
        Files.createDirectories(uploadedDir);
        if (Files.exists(src)) {
            Files.move(src, uploadedDir.resolve(sessionId + ".json"),
                    StandardCopyOption.REPLACE_EXISTING);
            com.keyring.util.Durable.syncDirectory(uploadedDir);
        }
        com.keyring.util.Durable.write(uploadsFile,
                "{\"lastSessionId\":" + q(sessionId)
                        + ",\"lastUploadAt\":" + System.currentTimeMillis() + "}");
    }

    public synchronized int pendingCount() throws IOException {
        return pending().size();
    }

    /** Last confirmed server upload, or null. */
    public synchronized LastUpload lastUpload() {
        try {
            if (!Files.isRegularFile(uploadsFile)) {
                return null;
            }
            String json = Files.readString(uploadsFile, StandardCharsets.UTF_8);
            String id = raw(json, "lastSessionId");
            String at = raw(json, "lastUploadAt");
            if (id == null || at == null) {
                return null;
            }
            return new LastUpload(id, Long.parseLong(at));
        } catch (Exception e) {
            return null;
        }
    }

    public record LastUpload(String sessionId, long atEpochMilli) {}

    /** Last upload failure kept for status display. Sanitized at write time. */
    public record Failure(String sessionId, long atEpochMilli, String message) {}

    /** Records a failure (sanitized message only, never tokens). */
    public synchronized void recordFailure(String sessionId, String message) {
        try {
            Files.createDirectories(pendingDir.getParent());
            String safe = message == null ? "unknown error" : message;
            if (safe.length() > 500) {
                safe = safe.substring(0, 500);
            }
            com.keyring.util.Durable.write(pendingDir.getParent().resolve("last-failure.json"),
                    "{\"sessionId\":" + q(sessionId)
                            + ",\"at\":" + System.currentTimeMillis()
                            + ",\"message\":" + q(safe) + "}");
        } catch (IOException ignored) {
            // Failure bookkeeping must never fail the upload path itself.
        }
    }

    public synchronized Failure lastFailure() {
        try {
            Path f = pendingDir.getParent().resolve("last-failure.json");
            if (!Files.isRegularFile(f)) {
                return null;
            }
            String json = Files.readString(f, StandardCharsets.UTF_8);
            String msg = raw(json, "message");
            String at = raw(json, "at");
            if (msg == null || at == null) {
                return null;
            }
            return new Failure(raw(json, "sessionId"), Long.parseLong(at), msg);
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void clearFailure() {
        try {
            Files.deleteIfExists(pendingDir.getParent().resolve("last-failure.json"));
        } catch (IOException ignored) {
            // Best effort.
        }
    }

    /** True when another process currently holds the upload lock. */
    public boolean uploadInProgress() {
        Path outbox = pendingDir.getParent(); // <home>/outbox
        Path home = outbox == null || outbox.getParent() == null ? outbox : outbox.getParent();
        return home != null && UploadLock.isHeld(new SessionStore(home));
    }

    /**
     * Maps a failure message to the next useful action. Keyword-based and
     * conservative: unknown errors say retry.
     */
    public static String suggestAction(String message) {
        String m = message == null ? "" : message.toLowerCase();
        if (m.contains("not signed in") || m.contains("login") || m.contains("refresh")) {
            return "run keyring login, then keyring upload";
        }
        if (m.contains("keyring.properties") || m.contains("not configured")
                || m.contains("incomplete supabase")) {
            return "create ~/.keyring-agent/keyring.properties from config/keyring.sample.properties, then retry";
        }
        if (m.contains("membership") || m.contains("invitation")) {
            return "ask for a workspace invitation (human setup), then keyring login and retry";
        }
        if (m.contains("already running")) {
            return "wait for the other upload to finish, then retry";
        }
        if (m.contains("denied") || m.contains("401") || m.contains("403")) {
            return "sign in again as the provisioned test user; if it persists, the server policies need review";
        }
        if (m.contains("corrupt")) {
            return "kept for inspection under outbox/pending; do not delete evidence, report the file";
        }
        return "retry keyring upload; if it persists, check network and Supabase status";
    }

    static String bindingJson(Binding b) {
        return "{\"bound\":" + b.bound()
                + ",\"tenantId\":" + q(b.tenantId())
                + ",\"workspaceId\":" + q(b.workspaceId())
                + ",\"employeeId\":" + q(b.employeeId())
                + ",\"deviceId\":" + q(b.deviceId()) + "}";
    }

    static Binding bindingJson(String json) {
        String k = "\"binding\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return Binding.unbound();
        }
        int s = json.indexOf('{', i + k.length());
        int e = s < 0 ? -1 : json.indexOf('}', s);
        if (s < 0 || e < 0) {
            return Binding.unbound();
        }
        String b = json.substring(s, e + 1);
        boolean bound = b.contains("\"bound\":true");
        return new Binding(bound, raw(b, "tenantId"), raw(b, "workspaceId"),
                raw(b, "employeeId"), raw(b, "deviceId"));
    }

    static long snapshotAt(String json) {
        String v = raw(json, "snapshotAt");
        try {
            return v == null ? 0L : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String q(String v) {
        return com.keyring.util.JsonOut.quote(v);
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
        if (s >= json.length()) {
            return null;
        }
        if (json.charAt(s) == '"') {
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
