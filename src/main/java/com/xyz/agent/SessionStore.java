package com.xyz.agent;

import com.xyz.util.JsonIn;
import com.xyz.util.JsonOut;
import com.xyz.util.ProcessLock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Local session persistence.
 *
 * <p>Location: {@code ~/.xyz-agent/session.json} (override with {@code XYZ_HOME}
 * env var or {@code xyz.home} system property; tests use a temp dir).
 * No network listener is opened: mutual exclusion is a short-held
 * {@link FileLock} on {@code agent.lock} taken only around each
 * read-modify-write transaction, so the UI and CLI can operate on the
 * same session without a daemon or socket.
 */
public final class SessionStore {
    private static final long LOCK_TIMEOUT_MILLIS = 15_000;

    private final Path dir;
    private final Path sessionFile;
    private final Path lockFile;

    public SessionStore() {
        this(resolveHome());
    }

    public SessionStore(Path dir) {
        this.dir = dir;
        this.sessionFile = dir.resolve("session.json");
        this.lockFile = dir.resolve("agent.lock");
    }

    public static Path resolveHome() {
        String override = System.getProperty("xyz.home");
        if (override == null || override.isBlank()) {
            override = System.getenv("XYZ_HOME");
        }
        if (override != null && !override.isBlank()) {
            return Paths.get(override);
        }
        return Paths.get(System.getProperty("user.home"), ".xyz-agent");
    }

    public Path dir() { return dir; }

    private void ensureDir() throws IOException {
        if (!Files.exists(dir)) {
            Files.createDirectories(dir);
        }
        try {
            Files.setPosixFilePermissions(dir, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (Windows): skip.
        }
    }

    private void restrictFile(Path p) {
        try {
            Files.setPosixFilePermissions(p, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort.
        }
    }

    /** Runs {@code work} while holding the store lock (across threads and processes). */
    public <T> T withLock(Supplier<T> work) throws IOException {
        ensureDir();
        try (ProcessLock lock = ProcessLock.acquire(lockFile, LOCK_TIMEOUT_MILLIS)) {
            return work.get();
        }
    }

    /** Loads the persisted session, or {@code null} when none exists. */
    public Session load() throws IOException {
        if (!Files.exists(sessionFile)) {
            return null;
        }
        try {
            String json = Files.readString(sessionFile, StandardCharsets.UTF_8);
            return fromJson(json);
        } catch (IOException e) {
            throw new IOException("session.json unreadable (" + e.getMessage()
                    + "); kept as-is, nothing was deleted", e);
        }
    }

    /** Atomically persists the session (temp file + move). Never deletes on failure. */
    public void save(Session s) throws IOException {
        ensureDir();
        Path tmp = dir.resolve("session.json.tmp");
        Files.writeString(tmp, toJson(s), StandardCharsets.UTF_8);
        restrictFile(tmp);
        Files.move(tmp, sessionFile,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        restrictFile(sessionFile);
    }

    // ---- minimal JSON (no external deps) ----

    public static String toJson(Session s) {
        return "{"
                + "\"sessionId\":" + q(s.sessionId()) + ","
                + "\"workspaceCode\":" + q(s.workspaceCode()) + ","
                + "\"employeeId\":" + q(s.employeeId()) + ","
                + "\"state\":" + q(s.state().name()) + ","
                + "\"clockInEpochMilli\":" + s.clockInEpochMilli() + ","
                + "\"clockOutEpochMilli\":" + n(s.clockOutEpochMilli()) + ","
                + "\"breakReason\":" + q(s.breakReason()) + ","
                + "\"breakStartEpochMilli\":" + n(s.breakStartEpochMilli()) + ","
                + "\"events\":" + eventsJson(s)
                + "}";
    }

    public static Session fromJson(String json) throws IOException {
        try {
            JsonIn r = JsonIn.parse(json);
            List<SessionEvent> events = new ArrayList<>();
            // A missing array means an older build wrote the file.
            if (r.get("events") != null) {
                if (!(r.get("events") instanceof List<?> list)) {
                    throw new IOException("events is not an array");
                }
                for (Object item : list) {
                    JsonIn e = JsonIn.of(item);
                    events.add(new SessionEvent(e.required("id"), e.required("type"),
                            e.requiredLong("at"), e.str("reason")));
                }
            }
            // Unknown keys are ignored (forward-compatible).
            return new Session(r.required("sessionId"), r.required("workspaceCode"),
                    r.str("employeeId"), r.requiredLong("clockInEpochMilli"),
                    r.optLong("clockOutEpochMilli"),
                    SessionState.valueOf(r.required("state")), r.str("breakReason"),
                    r.optLong("breakStartEpochMilli"), events);
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("corrupt session.json: " + e.getMessage(), e);
        }
    }

    static String eventsJson(Session s) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (SessionEvent e : s.events()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"id\":").append(q(e.id()))
                    .append(",\"type\":").append(q(e.type()))
                    .append(",\"at\":").append(e.atEpochMilli())
                    .append(",\"reason\":").append(q(e.reason())).append('}');
        }
        return sb.append(']').toString();
    }

    private static String q(String v) {
        return JsonOut.quote(v);
    }

    private static String n(Long v) {
        return v == null ? "null" : Long.toString(v);
    }
}
