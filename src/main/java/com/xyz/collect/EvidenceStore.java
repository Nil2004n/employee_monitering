package com.xyz.collect;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Bounded local evidence: per-session telemetry batches and screenshot
 * files + metadata. Nothing here is shared/public: the store lives under
 * the user-private home dir (0600 files, 0700 dirs), never in /tmp.
 * Files persist across restarts; a session's files vanish only after the
 * server confirms the full upload.
 */
public final class EvidenceStore {
    private final Path telemetryDir; // telemetry/<sessionId>/samples.jsonl
    private final Path shotsDir; // screenshots/<sessionId>/{<shotId>.jpg,shots.jsonl}
    private final Path indexFile; // shots-index.jsonl (id -> session/path/sha, append-only)

    public EvidenceStore(Path homeDir) {
        this.telemetryDir = homeDir.resolve("telemetry");
        this.shotsDir = homeDir.resolve("screenshots");
        this.indexFile = homeDir.resolve("shots-index.jsonl");
    }

    // ---- telemetry ----

    public synchronized void appendSample(TelemetrySample sample) throws IOException {
        Path dir = telemetryDir.resolve(sample.sessionId());
        ensureDir(dir);
        Path file = dir.resolve("samples.jsonl");
        Files.writeString(file, sample.toJsonLine() + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        restrict(file);
    }

    public synchronized List<TelemetrySample> pendingSamples(String sessionId) throws IOException {
        Path file = telemetryDir.resolve(sessionId).resolve("samples.jsonl");
        List<TelemetrySample> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                out.add(TelemetrySample.fromJsonLine(line));
            }
        }
        return out;
    }

    public synchronized int sampleCount(String sessionId) throws IOException {
        return pendingSamples(sessionId).size();
    }

    // ---- screenshots ----

    /** Shot metadata line. uploadState: pending|done|failed. */
    public record Shot(String id, String sessionId, long atEpochMilli, String displayId,
                       int widthPx, int heightPx, String mimeType, long bytes, String sha256,
                       String objectPath, String uploadState, String lastError) {

        public String toJsonLine() {
            return "{\"id\":" + q(id) + ",\"sessionId\":" + q(sessionId)
                    + ",\"at\":" + atEpochMilli + ",\"displayId\":" + q(displayId)
                    + ",\"widthPx\":" + widthPx + ",\"heightPx\":" + heightPx
                    + ",\"mimeType\":" + q(mimeType) + ",\"bytes\":" + bytes
                    + ",\"sha256\":" + q(sha256) + ",\"objectPath\":" + q(objectPath)
                    + ",\"uploadState\":" + q(uploadState) + ",\"lastError\":" + q(lastError) + "}";
        }

        public static Shot fromJsonLine(String json) {
            return new Shot(req(json, "id"), req(json, "sessionId"),
                    Long.parseLong(req(json, "at")), req(json, "displayId"),
                    Integer.parseInt(req(json, "widthPx")), Integer.parseInt(req(json, "heightPx")),
                    req(json, "mimeType"), Long.parseLong(req(json, "bytes")),
                    req(json, "sha256"), req(json, "objectPath"),
                    req(json, "uploadState"), req(json, "lastError"));
        }

        public Shot withState(String state, String error) {
            return new Shot(id, sessionId, atEpochMilli, displayId, widthPx, heightPx,
                    mimeType, bytes, sha256, objectPath, state, error);
        }

        private static String q(String v) {
            return v == null ? "null"
                    : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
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
    }

    /**
     * Persists a successful capture: JPEG bytes + metadata line + index entry.
     * Returns the stored shot. Caller enforces storage limits first.
     */
    public synchronized Shot storeCapture(String sessionId, ScreenshotProvider.Capture capture,
                                          String objectPath) throws IOException {
        Path dir = shotsDir.resolve(sessionId);
        ensureDir(dir);
        Path jpg = dir.resolve(capture.id() + ".jpg");
        Files.write(jpg, capture.imageBytes());
        restrict(jpg);
        Shot shot = new Shot(capture.id(), sessionId, capture.atEpochMilli(),
                capture.displayId(), capture.widthPx(), capture.heightPx(),
                capture.mimeType(), capture.imageBytes().length, capture.sha256Hex(),
                objectPath, "pending", null);
        appendShotLine(dir, shot);
        Files.writeString(indexFile, "{\"id\":" + q(shot.id())
                + ",\"sessionId\":" + q(sessionId) + ",\"objectPath\":" + q(objectPath)
                + ",\"sha256\":" + q(shot.sha256()) + "}\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        restrict(indexFile);
        return shot;
    }

    public synchronized List<Shot> pendingShots(String sessionId) throws IOException {
        return shotsIn(sessionId, true);
    }

    public synchronized List<Shot> allShots(String sessionId) throws IOException {
        return shotsIn(sessionId, false);
    }

    public synchronized byte[] readShotBytes(String sessionId, String shotId) throws IOException {
        Path jpg = shotsDir.resolve(sessionId).resolve(shotId + ".jpg");
        if (!Files.isRegularFile(jpg)) {
            throw new IOException("local image missing for shot " + shotId);
        }
        return Files.readAllBytes(jpg);
    }

    public synchronized void markShot(String sessionId, String shotId, String state, String error)
            throws IOException {
        Path dir = shotsDir.resolve(sessionId);
        List<Shot> all = allShots(sessionId);
        boolean found = false;
        List<String> lines = new ArrayList<>();
        for (Shot s : all) {
            Shot next = s.id().equals(shotId) ? s.withState(state, error) : s;
            found |= s.id().equals(shotId);
            lines.add(next.toJsonLine());
        }
        if (!found) {
            throw new IOException("unknown shot " + shotId);
        }
        Path file = dir.resolve("shots.jsonl");
        Files.write(file, lines, StandardCharsets.UTF_8);
        restrict(file);
    }

    /** Index lookup (id -> session/path/sha) for authorized retrieval. */
    public synchronized IndexEntry findShot(String shotId) throws IOException {
        if (!Files.isRegularFile(indexFile)) {
            return null;
        }
        for (String line : Files.readAllLines(indexFile, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            String id = Shot.req(line, "id");
            if (shotId.equals(id)) {
                return new IndexEntry(id, Shot.req(line, "sessionId"),
                        Shot.req(line, "objectPath"), Shot.req(line, "sha256"));
            }
        }
        return null;
    }

    public record IndexEntry(String id, String sessionId, String objectPath, String sha256) {}

    // ---- lifecycle ----

    /** Deletes a session's local evidence after confirmed full upload. */
    public synchronized void deleteSession(String sessionId) throws IOException {
        deleteTree(telemetryDir.resolve(sessionId));
        deleteTree(shotsDir.resolve(sessionId));
    }

    public synchronized boolean hasSession(String sessionId) {
        return Files.exists(telemetryDir.resolve(sessionId))
                || Files.exists(shotsDir.resolve(sessionId));
    }

    /** Total bytes under telemetry/ + screenshots/. */
    public synchronized long storageBytes() throws IOException {
        return treeBytes(telemetryDir) + treeBytes(shotsDir);
    }

    /** Sessions that still hold local evidence. */
    public synchronized List<String> sessionsWithEvidence() throws IOException {
        List<String> out = new ArrayList<>();
        collectSessionDirs(telemetryDir, out);
        for (String s : collectSessionDirs(shotsDir, new ArrayList<>())) {
            if (!out.contains(s)) {
                out.add(s);
            }
        }
        out.sort(String::compareTo);
        return out;
    }

    private List<Shot> shotsIn(String sessionId, boolean pendingOnly) throws IOException {
        Path file = shotsDir.resolve(sessionId).resolve("shots.jsonl");
        List<Shot> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            Shot s = Shot.fromJsonLine(line);
            if (!pendingOnly || !"done".equals(s.uploadState())) {
                out.add(s);
            }
        }
        return out;
    }

    private void appendShotLine(Path dir, Shot shot) throws IOException {
        Path file = dir.resolve("shots.jsonl");
        Files.writeString(file, shot.toJsonLine() + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        restrict(file);
    }

    private static List<String> collectSessionDirs(Path root, List<String> out) throws IOException {
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                if (Files.isDirectory(p)) {
                    out.add(p.getFileName().toString());
                }
            }
        }
        return out;
    }

    private static long treeBytes(Path root) throws IOException {
        if (!Files.exists(root)) {
            return 0L;
        }
        final long[] total = {0L};
        try (var stream = Files.walk(root)) {
            for (Path p : (Iterable<Path>) stream::iterator) {
                if (Files.isRegularFile(p)) {
                    total[0] += Files.size(p);
                }
            }
        }
        return total[0];
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }

    static void ensureDir(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            Files.createDirectories(dir);
        }
        try {
            Files.setPosixFilePermissions(dir, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem: skip.
        }
    }

    public static void restrict(Path p) {
        try {
            Files.setPosixFilePermissions(p, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort.
        }
    }

    private static String q(String v) {
        return v == null ? "null"
                : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
