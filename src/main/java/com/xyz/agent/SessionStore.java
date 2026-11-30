package com.xyz.agent;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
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

    /** Runs {@code work} while holding the store lock. */
    public <T> T withLock(Supplier<T> work) throws IOException {
        ensureDir();
        if (!Files.exists(lockFile)) {
            Files.createFile(lockFile);
        }
        restrictFile(lockFile);
        try (RandomAccessFile raf = new RandomAccessFile(lockFile.toFile(), "rw");
             FileChannel ch = raf.getChannel();
             FileLock lock = ch.lock()) {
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
            String id = str(json, "sessionId");
            String ws = str(json, "workspaceCode");
            String emp = optStr(json, "employeeId");
            SessionState st = SessionState.valueOf(str(json, "state"));
            long in = num(json, "clockInEpochMilli");
            Long out = optNum(json, "clockOutEpochMilli");
            String br = optStr(json, "breakReason");
            Long bs = optNum(json, "breakStartEpochMilli");
            // Unknown keys are ignored (forward-compatible).
            if (id == null || ws == null) {
                throw new IOException("corrupt session.json: missing id/workspace");
            }
            return new Session(id, ws, emp, in, out, st, br, bs, eventsJson(json));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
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

    /** Reads the events array; missing array means an older build wrote the file. */
    static java.util.List<SessionEvent> eventsJson(String json) throws IOException {
        String k = "\"events\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return java.util.List.of();
        }
        int s = json.indexOf('[', i + k.length());
        int e = s < 0 ? -1 : json.indexOf(']', s);
        if (s < 0 || e < 0) {
            throw new IOException("corrupt session.json events");
        }
        String inner = json.substring(s + 1, e).trim();
        java.util.List<SessionEvent> out = new java.util.ArrayList<>();
        if (inner.isEmpty()) {
            return out;
        }
        // Split top-level {...} objects (no nesting inside events).
        int depth = 0, start = -1;
        for (int j = 0; j < inner.length(); j++) {
            char c = inner.charAt(j);
            if (c == '{') {
                if (depth == 0) {
                    start = j;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    String obj = inner.substring(start, j + 1);
                    String id = raw(obj, "id");
                    String type = raw(obj, "type");
                    String at = raw(obj, "at");
                    if (id == null || type == null || at == null) {
                        throw new IOException("corrupt session.json event");
                    }
                    out.add(new SessionEvent(id, type, Long.parseLong(at), raw(obj, "reason")));
                    start = -1;
                }
            }
        }
        if (depth != 0) {
            throw new IOException("corrupt session.json events");
        }
        return out;
    }

    private static String q(String v) {
        if (v == null) {
            return "null";
        }
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    private static String n(Long v) {
        return v == null ? "null" : Long.toString(v);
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
        char c = json.charAt(s);
        if (c == '"') {
            StringBuilder sb = new StringBuilder();
            for (int j = s + 1; j < json.length(); j++) {
                char ch = json.charAt(j);
                if (ch == '\\' && j + 1 < json.length()) {
                    sb.append(json.charAt(j + 1));
                    j++;
                } else if (ch == '"') {
                    return sb.toString();
                } else {
                    sb.append(ch);
                }
            }
            return null;
        }
        int e = s;
        while (e < json.length() && ",}".indexOf(json.charAt(e)) < 0) {
            e++;
        }
        String tok = json.substring(s, e).trim();
        return "null".equals(tok) ? null : tok;
    }

    private static String str(String json, String key) throws IOException {
        String v = raw(json, key);
        if (v == null) {
            throw new IOException("missing key: " + key);
        }
        return v;
    }

    private static String optStr(String json, String key) {
        return raw(json, key);
    }

    private static long num(String json, String key) throws IOException {
        String v = raw(json, key);
        if (v == null) {
            throw new IOException("missing key: " + key);
        }
        return Long.parseLong(v);
    }

    private static Long optNum(String json, String key) {
        String v = raw(json, key);
        return v == null ? null : Long.valueOf(v);
    }
}
