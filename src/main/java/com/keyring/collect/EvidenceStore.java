package com.keyring.collect;

import com.keyring.secure.DataProtector;
import com.keyring.secure.KeyUnavailableException;
import com.keyring.util.Durable;
import com.keyring.util.JsonIn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bounded local evidence: per-session telemetry batches and screenshot
 * files + metadata. Nothing here is shared/public: the store lives under
 * the user-private home dir (0600 files, 0700 dirs), never in /tmp.
 * Files persist across restarts; a session's files vanish only after the
 * server confirms the full upload.
 */
public final class EvidenceStore implements com.keyring.analysis.AnalysisStore, com.keyring.activity.ActivityStore {
    private final Path home;
    private final Path telemetryDir; // telemetry/<sessionId>/samples.jsonl
    private final Path shotsDir; // screenshots/<sessionId>/{<shotId>.jpg,shots.jsonl}
    private final Path indexFile; // shots-index.jsonl (id -> session/path/sha, append-only)
    private final Path quarantineDir; // damaged records, kept for diagnosis
    private final DataProtector protector; // null = records stored unencrypted

    /** Unencrypted store: tests and embedding callers that manage protection. */
    public EvidenceStore(Path homeDir) {
        this(homeDir, null);
    }

    public EvidenceStore(Path homeDir, DataProtector protector) {
        this.home = homeDir;
        this.telemetryDir = homeDir.resolve("telemetry");
        this.shotsDir = homeDir.resolve("screenshots");
        this.indexFile = homeDir.resolve("shots-index.jsonl");
        this.quarantineDir = homeDir.resolve("quarantine");
        this.protector = protector;
    }

    /** Throws an actionable error when new evidence could not be protected. */
    public void ensureWritable() throws IOException {
        if (protector != null) {
            protector.ensureReady();
        }
    }

    /** Free bytes on the profile's file system. */
    public long usableSpace() throws IOException {
        Path p = telemetryDir.getParent().toAbsolutePath();
        while (p != null && !Files.exists(p)) {
            p = p.getParent();
        }
        return p == null ? Long.MAX_VALUE : Files.getFileStore(p).getUsableSpace();
    }

    // ---- record encoding ----

    private String encode(String json, String context) throws IOException {
        return protector == null ? json : protector.sealLine(json, context);
    }

    /** Null for a damaged line; a missing key is an error, never "damaged". */
    private String decode(String line, String context) throws IOException {
        if (!DataProtector.isSealedLine(line)) {
            return line; // written before encryption was introduced
        }
        requireProtector();
        protector.ensureReady();
        try {
            return protector.openLine(line, context);
        } catch (KeyUnavailableException e) {
            throw e;
        } catch (IOException e) {
            return null;
        }
    }

    private void requireProtector() throws KeyUnavailableException {
        if (protector == null) {
            throw new KeyUnavailableException("encrypted evidence found but no key store "
                    + "is configured");
        }
    }

    private static List<String> lines(Path file) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        // Lenient decoding: a torn write must not make the whole file unreadable.
        for (String line : new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                .split("\n")) {
            if (!line.isBlank()) {
                out.add(line);
            }
        }
        return out;
    }

    // ---- telemetry ----

    public synchronized void appendSample(TelemetrySample sample) throws IOException {
        Path dir = telemetryDir.resolve(sample.sessionId());
        String line = encode(sample.toJsonLine(), "telemetry/" + sample.sessionId());
        ensureDir(dir);
        Durable.appendLine(dir.resolve("samples.jsonl"), line);
    }

    /** Readable samples. Damaged lines stay on disk and are counted separately. */
    public synchronized List<TelemetrySample> pendingSamples(String sessionId) throws IOException {
        List<TelemetrySample> out = new ArrayList<>();
        readSamples(sessionId, out);
        return out;
    }

    private int readSamples(String sessionId, List<TelemetrySample> out) throws IOException {
        int damaged = 0;
        for (String line : lines(telemetryDir.resolve(sessionId).resolve("samples.jsonl"))) {
            String json = decode(line, "telemetry/" + sessionId);
            try {
                if (json == null) {
                    damaged++;
                } else {
                    out.add(TelemetrySample.fromJsonLine(json));
                }
            } catch (IllegalArgumentException e) {
                damaged++;
            }
        }
        return damaged;
    }

    public synchronized int sampleCount(String sessionId) throws IOException {
        return pendingSamples(sessionId).size();
    }

    /** Records of this session that cannot be read (kept, never uploaded). */
    public synchronized int damagedRecords(String sessionId) throws IOException {
        List<Shot> shots = new ArrayList<>();
        return readSamples(sessionId, new ArrayList<>()) + readShots(sessionId, shots)
                + readObservations(sessionId, new ArrayList<>())
                + readAnalysis(sessionId, new ArrayList<>())
                + readActivity(sessionId, new ArrayList<>());
    }

    // ---- optional collectors ----

    public synchronized void appendObservation(Observation o) throws IOException {
        Path dir = telemetryDir.resolve(o.sessionId());
        String line = encode(o.toJsonLine(), "observations/" + o.sessionId());
        ensureDir(dir);
        Durable.appendLine(dir.resolve("observations.jsonl"), line);
    }

    public synchronized List<Observation> pendingObservations(String sessionId)
            throws IOException {
        List<Observation> out = new ArrayList<>();
        readObservations(sessionId, out);
        return out;
    }

    private int readObservations(String sessionId, List<Observation> out) throws IOException {
        int damaged = 0;
        for (String line : lines(telemetryDir.resolve(sessionId).resolve("observations.jsonl"))) {
            String json = decode(line, "observations/" + sessionId);
            try {
                if (json == null) {
                    damaged++;
                } else {
                    out.add(Observation.fromJsonLine(json));
                }
            } catch (IOException e) {
                damaged++;
            }
        }
        return damaged;
    }

    // ---- derived analysis (log monitoring): aggregates and findings only ----

    @Override
    public synchronized void appendAnalysisWindow(String sessionId, String json) throws IOException {
        Path dir = telemetryDir.resolve(sessionId);
        String line = encode(json, "analysis/" + sessionId);
        ensureDir(dir);
        Durable.appendLine(dir.resolve("analysis.jsonl"), line);
    }

    @Override
    public synchronized List<String> analysisWindows(String sessionId) throws IOException {
        List<String> out = new ArrayList<>();
        readAnalysis(sessionId, out);
        return out;
    }

    private int readAnalysis(String sessionId, List<String> out) throws IOException {
        int damaged = 0;
        for (String line : lines(telemetryDir.resolve(sessionId).resolve("analysis.jsonl"))) {
            String json = decode(line, "analysis/" + sessionId);
            if (json == null) {
                damaged++;
            } else {
                out.add(json);
            }
        }
        return damaged;
    }

    @Override
    public synchronized void writeAnalysisOpen(String sessionId, String json) throws IOException {
        Path dir = telemetryDir.resolve(sessionId);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        byte[] stored = protector == null ? bytes : protector.seal(bytes, "analysis-open/" + sessionId);
        ensureDir(dir);
        Durable.write(dir.resolve("analysis-open.json"), stored);
    }

    @Override
    public synchronized String readAnalysisOpen(String sessionId) throws IOException {
        Path file = telemetryDir.resolve(sessionId).resolve("analysis-open.json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        byte[] stored = Files.readAllBytes(file);
        try {
            if (!DataProtector.isSealed(stored)) {
                return new String(stored, StandardCharsets.UTF_8);
            }
            requireProtector();
            return new String(protector.open(stored, "analysis-open/" + sessionId), StandardCharsets.UTF_8);
        } catch (KeyUnavailableException e) {
            throw e;
        } catch (IOException damaged) {
            return null; // left in place for diagnosis
        }
    }

    @Override
    public synchronized void clearAnalysisOpen(String sessionId) throws IOException {
        Files.deleteIfExists(telemetryDir.resolve(sessionId).resolve("analysis-open.json"));
    }

    @Override
    public synchronized List<String> sessionsWithAnalysisOpen() throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(telemetryDir)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(telemetryDir)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p.resolve("analysis-open.json"))) {
                    out.add(p.getFileName().toString());
                }
            }
        }
        return out;
    }

    /** Number of readable finalized analysis windows in a session (summary records excluded by callers). */
    public synchronized int analysisWindowCount(String sessionId) throws IOException {
        return analysisWindows(sessionId).size();
    }

    // ---- work activity (idle and input level): aggregates only ----

    @Override
    public synchronized void appendActivityWindow(String sessionId, String json) throws IOException {
        Path dir = telemetryDir.resolve(sessionId);
        String line = encode(json, "activity/" + sessionId);
        ensureDir(dir);
        Durable.appendLine(dir.resolve("activity.jsonl"), line);
    }

    @Override
    public synchronized List<String> activityWindows(String sessionId) throws IOException {
        List<String> out = new ArrayList<>();
        readActivity(sessionId, out);
        return out;
    }

    private int readActivity(String sessionId, List<String> out) throws IOException {
        int damaged = 0;
        for (String line : lines(telemetryDir.resolve(sessionId).resolve("activity.jsonl"))) {
            String json = decode(line, "activity/" + sessionId);
            if (json == null) {
                damaged++;
            } else {
                out.add(json);
            }
        }
        return damaged;
    }

    /** Readable activity windows waiting in a session. */
    public synchronized int activityWindowCount(String sessionId) throws IOException {
        return activityWindows(sessionId).size();
    }

    // ---- activity-based rating (derived, one record per session) ----

    public synchronized void writeRating(String sessionId, String json) throws IOException {
        Path dir = telemetryDir.resolve(sessionId);
        ensureDir(dir);
        Durable.write(dir.resolve("rating.json"), encode(json, "rating/" + sessionId));
    }

    /** The session's rating record, or null when there is none or it cannot be read. */
    public synchronized String readRating(String sessionId) throws IOException {
        Path f = telemetryDir.resolve(sessionId).resolve("rating.json");
        if (!Files.isRegularFile(f)) {
            return null;
        }
        return decode(Files.readString(f, StandardCharsets.UTF_8).strip(), "rating/" + sessionId);
    }

    /** The most recent rating, kept outside the session so it survives the confirmed-upload cleanup. */
    public synchronized void writeLastRating(String json) throws IOException {
        Durable.write(home.resolve("last-rating.json"), encode(json, "rating-last"));
    }

    public synchronized String readLastRating() throws IOException {
        Path f = home.resolve("last-rating.json");
        return Files.isRegularFile(f) ? decode(Files.readString(f, StandardCharsets.UTF_8).strip(), "rating-last") : null;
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

        /** Throws {@link IllegalArgumentException} on a damaged line. */
        public static Shot fromJsonLine(String json) {
            try {
                JsonIn r = JsonIn.parse(json);
                return new Shot(r.required("id"), r.required("sessionId"), r.requiredLong("at"),
                        r.str("displayId"), (int) r.requiredLong("widthPx"),
                        (int) r.requiredLong("heightPx"), r.required("mimeType"),
                        r.requiredLong("bytes"), r.required("sha256"), r.required("objectPath"),
                        r.required("uploadState"), r.str("lastError"));
            } catch (IOException e) {
                throw new IllegalArgumentException("bad screenshot line: " + e.getMessage(), e);
            }
        }

        public Shot withState(String state, String error) {
            return new Shot(id, sessionId, atEpochMilli, displayId, widthPx, heightPx,
                    mimeType, bytes, sha256, objectPath, state, error);
        }

        private static String q(String v) {
            return com.keyring.util.JsonOut.quote(v);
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
        byte[] stored = protector == null ? capture.imageBytes()
                : protector.seal(capture.imageBytes(), imageContext(sessionId, capture.id()));
        Durable.write(jpg, stored);
        Shot shot = new Shot(capture.id(), sessionId, capture.atEpochMilli(),
                capture.displayId(), capture.widthPx(), capture.heightPx(),
                capture.mimeType(), capture.imageBytes().length, capture.sha256Hex(),
                objectPath, "pending", null);
        Durable.appendLine(dir.resolve("shots.jsonl"),
                encode(shot.toJsonLine(), "shots/" + sessionId));
        Durable.appendLine(indexFile, "{\"id\":" + q(shot.id())
                + ",\"sessionId\":" + q(sessionId) + ",\"objectPath\":" + q(objectPath)
                + ",\"sha256\":" + q(shot.sha256()) + "}");
        return shot;
    }

    private static String imageContext(String sessionId, String shotId) {
        return "image/" + sessionId + "/" + shotId;
    }

    public synchronized List<Shot> pendingShots(String sessionId) throws IOException {
        return shotsIn(sessionId, true);
    }

    public synchronized List<Shot> allShots(String sessionId) throws IOException {
        return shotsIn(sessionId, false);
    }

    /**
     * The local image can never be read again: the file is gone, or the sealed record is structurally damaged or fails authentication. A locked file, an
     * unavailable key store or any other I/O error is NOT this: those stay plain IOExceptions and the upload is retried.
     */
    public static final class UnrecoverableShotException extends IOException {
        private static final long serialVersionUID = 1L;

        UnrecoverableShotException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The shot has reached a final state: uploaded, or recorded as unrecoverable. Neither is retried. */
    public static boolean isFinished(Shot s) {
        return "done".equals(s.uploadState()) || UNRECOVERABLE.equals(s.uploadState());
    }

    public static final String UNRECOVERABLE = "unrecoverable";

    /** The original image bytes (decrypted). */
    public synchronized byte[] readShotBytes(String sessionId, String shotId) throws IOException {
        Path jpg = shotsDir.resolve(sessionId).resolve(shotId + ".jpg");
        if (!Files.isRegularFile(jpg)) {
            throw new UnrecoverableShotException("local image missing", null);
        }
        byte[] stored = Files.readAllBytes(jpg);
        if (!DataProtector.isSealed(stored)) {
            return stored;
        }
        requireProtector();
        try {
            return protector.open(stored, imageContext(sessionId, shotId));
        } catch (com.keyring.secure.DamagedRecordException damaged) {
            throw new UnrecoverableShotException("local image damaged", damaged);
        }
    }

    public synchronized void markShot(String sessionId, String shotId, String state, String error)
            throws IOException {
        Path file = shotsDir.resolve(sessionId).resolve("shots.jsonl");
        boolean found = false;
        StringBuilder out = new StringBuilder();
        for (String line : lines(file)) {
            String json = decode(line, "shots/" + sessionId);
            Shot s = parseShot(json);
            if (s != null && s.id().equals(shotId)) {
                found = true;
                line = encode(s.withState(state, error).toJsonLine(), "shots/" + sessionId);
            }
            out.append(line).append('\n'); // damaged lines are carried over untouched
        }
        if (!found) {
            throw new IOException("unknown shot " + shotId);
        }
        Durable.write(file, out.toString());
    }

    /** Index lookup (id -> session/path/sha) for authorized retrieval. */
    public synchronized IndexEntry findShot(String shotId) throws IOException {
        for (String line : lines(indexFile)) {
            try {
                JsonIn r = JsonIn.parse(line);
                if (shotId.equals(r.str("id"))) {
                    return new IndexEntry(shotId, r.required("sessionId"),
                            r.required("objectPath"), r.required("sha256"));
                }
            } catch (IOException damaged) {
                // A torn index line does not hide the others.
            }
        }
        return null;
    }

    public record IndexEntry(String id, String sessionId, String objectPath, String sha256) {}

    // ---- migration ----

    /**
     * Encrypts records written before encryption. Each file is replaced
     * atomically after the sealed form is verified, so an interrupted run
     * leaves every record readable and is simply repeated. Returns the number
     * of files rewritten.
     */
    public synchronized int encryptExisting() throws IOException {
        if (protector == null) {
            return 0;
        }
        protector.ensureReady();
        int changed = 0;
        for (String sid : sessionsWithEvidence()) {
            changed += encryptLines(telemetryDir.resolve(sid).resolve("samples.jsonl"),
                    "telemetry/" + sid);
            changed += encryptLines(shotsDir.resolve(sid).resolve("shots.jsonl"), "shots/" + sid);
            Path dir = shotsDir.resolve(sid);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (DirectoryStream<Path> images = Files.newDirectoryStream(dir, "*.jpg")) {
                for (Path jpg : images) {
                    byte[] plain = Files.readAllBytes(jpg);
                    if (DataProtector.isSealed(plain)) {
                        continue;
                    }
                    String name = jpg.getFileName().toString();
                    String context = imageContext(sid, name.substring(0, name.length() - 4));
                    byte[] sealed = protector.seal(plain, context);
                    if (!Arrays.equals(plain, protector.open(sealed, context))) {
                        throw new IOException("encryption check failed for " + name);
                    }
                    Durable.write(jpg, sealed);
                    changed++;
                }
            }
        }
        return changed;
    }

    private int encryptLines(Path file, String context) throws IOException {
        List<String> all = lines(file);
        if (all.stream().allMatch(DataProtector::isSealedLine)) {
            return 0;
        }
        StringBuilder out = new StringBuilder();
        for (String line : all) {
            out.append(DataProtector.isSealedLine(line)
                    ? line : protector.sealLine(line, context)).append('\n');
        }
        Durable.write(file, out.toString());
        return 1;
    }

    // ---- lifecycle ----

    /**
     * Deletes a session's local evidence after confirmed full upload. Anything
     * that was not uploaded because it is damaged or unlisted (for example an
     * image saved just before a crash) is moved to {@code quarantine/} first.
     */
    public synchronized void deleteSession(String sessionId) throws IOException {
        List<Shot> listed = new ArrayList<>();
        int badShots = readShots(sessionId, listed);
        int badSamples = readSamples(sessionId, new ArrayList<>());
        Path keep = quarantineDir.resolve(sessionId);
        if (badSamples > 0) {
            preserve(telemetryDir.resolve(sessionId).resolve("samples.jsonl"), keep);
        }
        if (readAnalysis(sessionId, new ArrayList<>()) > 0) {
            preserve(telemetryDir.resolve(sessionId).resolve("analysis.jsonl"), keep);
        }
        if (readActivity(sessionId, new ArrayList<>()) > 0) {
            preserve(telemetryDir.resolve(sessionId).resolve("activity.jsonl"), keep);
        }
        if (readObservations(sessionId, new ArrayList<>()) > 0) {
            preserve(telemetryDir.resolve(sessionId).resolve("observations.jsonl"), keep);
        }
        if (badShots > 0) {
            preserve(shotsDir.resolve(sessionId).resolve("shots.jsonl"), keep);
        }
        Path dir = shotsDir.resolve(sessionId);
        if (Files.isDirectory(dir)) {
            Set<String> known = new HashSet<>();
            listed.forEach(shot -> known.add(shot.id() + ".jpg"));
            try (DirectoryStream<Path> images = Files.newDirectoryStream(dir, "*.jpg")) {
                for (Path jpg : images) {
                    if (!known.contains(jpg.getFileName().toString())) {
                        preserve(jpg, keep);
                    }
                }
            }
        }
        deleteTree(telemetryDir.resolve(sessionId));
        deleteTree(shotsDir.resolve(sessionId));
    }

    private static void preserve(Path file, Path into) throws IOException {
        if (Files.isRegularFile(file)) {
            ensureDir(into);
            Files.move(file, into.resolve(file.getFileName()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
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
        List<Shot> out = new ArrayList<>();
        readShots(sessionId, out);
        if (pendingOnly) {
            out.removeIf(EvidenceStore::isFinished);
        }
        return out;
    }

    private int readShots(String sessionId, List<Shot> out) throws IOException {
        int damaged = 0;
        for (String line : lines(shotsDir.resolve(sessionId).resolve("shots.jsonl"))) {
            Shot s = parseShot(decode(line, "shots/" + sessionId));
            if (s == null) {
                damaged++;
            } else {
                out.add(s);
            }
        }
        return damaged;
    }

    private static Shot parseShot(String json) {
        try {
            return json == null ? null : Shot.fromJsonLine(json);
        } catch (IllegalArgumentException e) {
            return null;
        }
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
        return com.keyring.util.JsonOut.quote(v);
    }
}
