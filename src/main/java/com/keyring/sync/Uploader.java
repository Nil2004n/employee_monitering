package com.keyring.sync;

import com.keyring.agent.Session;
import com.keyring.agent.SessionEvent;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.Observation;
import com.keyring.collect.TelemetrySample;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads completed sessions. Every write is an idempotent upsert on
 * stable client-generated IDs, so retries never duplicate rows.
 * Completed local sessions are immutable, so a pending snapshot can never
 * overwrite a newer server revision with different content.
 */
public final class Uploader {
    /** Why a session did not upload: drives retry behaviour. */
    public enum Failure { NONE, NETWORK, AUTH, DENIED, SERVER, LOCAL }

    public record Result(String sessionId, boolean uploaded, boolean skipped, String message,
                         Failure failure) {
        public Result(String sessionId, boolean uploaded, boolean skipped, String message) {
            this(sessionId, uploaded, skipped, message,
                    uploaded || skipped ? Failure.NONE : Failure.LOCAL);
        }
    }

    /** Told whenever the server confirms the signed-in user's memberships. */
    public interface MembershipListener {
        void confirmed(String userId, List<Membership> memberships) throws IOException;
    }

    private MembershipListener membershipListener = (user, list) -> { };

    private final SessionStore store;
    private final Outbox outbox;
    private final AuthStore auth;
    private final SupabaseClientFactory clients;
    private EvidenceStore evidence;

    /** Creates HTTP clients. Injectable seam for mocked tests. */
    public interface SupabaseClientFactory {
        SupabaseClient create(SupabaseConfig config) throws IOException;
    }

    public Uploader(SessionStore store, Outbox outbox, AuthStore auth) {
        this(store, outbox, auth, SupabaseClient::new);
    }

    Uploader(SessionStore store, Outbox outbox, AuthStore auth, SupabaseClientFactory clients) {
        this.store = store;
        this.outbox = outbox;
        this.auth = auth;
        this.clients = clients;
        this.evidence = new EvidenceStore(store.dir());
    }

    public EvidenceStore evidence() { return evidence; }

    void useEvidence(EvidenceStore store) { this.evidence = store; }

    void onMemberships(MembershipListener listener) { this.membershipListener = listener; }

    /** Fetches memberships (refreshing the token if needed) and records them. */
    public void refreshAuthorization() throws ConfigException, IOException {
        SupabaseConfig config = SupabaseConfig.load();
        try (UploadLock ignored = UploadLock.acquire(store)) {
            authorize(clients.create(config), config);
        }
    }

    private record Authorized(AuthState login, List<Membership> memberships) {}

    private Authorized authorize(SupabaseClient client, SupabaseConfig config)
            throws ConfigException, IOException {
        AuthState login = signedIn();
        if (login.isExpired()) {
            login = refresh(client, login);
        }
        List<Membership> memberships;
        try {
            try {
                memberships = client.listMemberships(login.accessToken(), login.userId());
            } catch (AuthException e) {
                if (e.httpStatus() != 401 || login.refreshToken() == null) {
                    throw e;
                }
                login = refresh(client, login); // token rejected early (clock skew, rotation)
                memberships = client.listMemberships(login.accessToken(), login.userId());
            }
        } catch (AuthException e) {
            if (e.httpStatus() == 401) {
                auth.markSignInNeeded();
                throw new AuthRequiredException("signed in, but the server rejected the session: "
                        + e.getMessage() + " Run keyring login again.");
            }
            throw new ConfigException("the server refused the membership lookup: "
                    + e.getMessage());
        }
        membershipListener.confirmed(login.userId(), memberships);
        return new Authorized(login, memberships);
    }

    private AuthState signedIn() throws AuthRequiredException {
        AuthState login = auth.current();
        if (login == null) {
            throw new AuthRequiredException("not signed in. Run keyring login first; "
                    + "pending sessions are kept locally until then.");
        }
        if (auth.signInNeeded()) {
            throw new AuthRequiredException("sign-in expired. Run keyring login again; "
                    + "pending sessions are kept locally.");
        }
        return login;
    }

    /**
     * Uploads pending sessions (null = all, oldest first). Every session's
     * boundaries (session row and events) are sent before any session's
     * evidence, so a large backlog never delays the record of worked time.
     */
    public List<Result> upload(String onlySessionId) throws ConfigException, IOException {
        SupabaseConfig config = SupabaseConfig.load();
        signedIn();
        try (UploadLock ignored = UploadLock.acquire(store)) {
            SupabaseClient client = clients.create(config);
            Authorized who = authorize(client, config);
            if (who.memberships().isEmpty()) {
                throw new ConfigException("signed in as " + describe(who.login())
                        + " but no workspace membership exists. Ask for an invitation, then retry.");
            }
            List<Result> results = new ArrayList<>();
            Outbox.PendingResult pending = outbox.pendingLenient();
            for (String err : pending.errors()) {
                results.add(new Result("?", false, false,
                        "outbox snapshot corrupt (" + err + "); kept for inspection."));
            }
            boolean offline = false;
            List<Ready> ready = new ArrayList<>();
            for (Outbox.Pending p : pending.pendings()) {
                String sid = p.session().sessionId();
                if (onlySessionId != null && !sid.equals(onlySessionId)) {
                    continue;
                }
                Membership m = membershipFor(who.memberships(), p);
                if (m == null) {
                    results.add(skip(p));
                    continue;
                }
                if (offline || Thread.currentThread().isInterrupted()) {
                    results.add(new Result(sid, false, false, "upload of " + sid
                            + " not attempted (network unavailable or stopping); kept for retry.",
                            Failure.NETWORK));
                    continue;
                }
                try {
                    String deviceId = uploadBoundaries(client, who.login(), m, p.session());
                    outbox.markBoundariesConfirmed(sid);
                    ready.add(new Ready(p, m, deviceId));
                } catch (AuthException | IOException e) {
                    Result failed = failed(sid, e);
                    offline = failed.failure() == Failure.NETWORK;
                    results.add(failed);
                }
            }
            for (Ready r : ready) {
                String sid = r.pending().session().sessionId();
                if (offline || Thread.currentThread().isInterrupted()) {
                    results.add(new Result(sid, false, false, "session " + sid
                            + " confirmed, evidence still pending.", Failure.NETWORK));
                    continue;
                }
                try {
                    int samples = uploadTelemetry(client, who.login(), sid);
                    int shots = uploadShots(client, who.login(), r.membership(), r.deviceId(), sid);
                    uploadObservations(client, who.login(), sid);
                    int analysis = uploadAnalysis(client, who.login(), r.membership(), r.deviceId(), sid);
                    int activity = uploadActivity(client, who.login(), r.membership(), r.deviceId(), sid);
                    uploadRating(client, who.login(), r.membership(), r.deviceId(), sid);
                    if (liveEvidence != null) {
                        liveEvidence.finalize(this, client, who.login(), r.membership(), r.pending().session());
                    }
                    int damaged = evidence.damagedRecords(sid);
                    long lostShots = evidence.allShots(sid).stream()
                            .filter(x -> EvidenceStore.UNRECOVERABLE.equals(x.uploadState())).count();
                    evidence.deleteSession(sid);
                    outbox.markUploaded(sid);
                    results.add(new Result(sid, true, false, "uploaded session " + sid
                            + (lostShots == 0 ? "" : "; " + lostShots + " screenshot(s) could NOT be uploaded (the local image was missing or damaged)")
                            + " (" + samples + " samples, " + shots + " screenshots"
                            + (analysis == 0 ? "" : ", " + analysis + " analysis windows")
                            + (activity == 0 ? "" : ", " + activity + " activity windows") + ")"
                            + (damaged == 0 ? "" : "; " + damaged
                            + " damaged local records kept under quarantine/")));
                } catch (AuthException | IOException e) {
                    Result failed = failed(sid, e);
                    offline = failed.failure() == Failure.NETWORK;
                    results.add(failed);
                }
            }
            if (onlySessionId != null && results.isEmpty()) {
                results.add(new Result(onlySessionId, false, true,
                        "no pending upload for session " + onlySessionId));
            }
            recordOutcome(results);
            return results;
        }
    }


    // ------------------------------------------------------------------------------------------------ minute batches (live evidence)

    /** Result of the schema probe is remembered for ten minutes. */
    private volatile long batchesProbedAt;
    private volatile boolean batchesOk;

    private boolean batchesSupported(SupabaseClient client, AuthState login) throws AuthException, IOException {
        long now = System.currentTimeMillis();
        if (batchesProbedAt != 0 && now - batchesProbedAt < 600_000L) {
            return batchesOk;
        }
        batchesOk = client.batchesSupported(login.accessToken());
        batchesProbedAt = now;
        return batchesOk;
    }

    /** Records held locally whose OBSERVED time is in [lo, hi), by kind (what a batch for that minute would carry). Reads only; sends nothing. */
    public java.util.Map<String, Integer> minuteCounts(String sessionId, long lo, long hi) throws IOException {
        java.util.Map<String, Integer> c = new java.util.LinkedHashMap<>();
        int n = 0;
        for (TelemetrySample x : evidence.pendingSamples(sessionId)) {
            n += x.atEpochMilli() >= lo && x.atEpochMilli() < hi ? 1 : 0;
        }
        put(c, "telemetry", n);
        n = 0;
        for (Observation x : evidence.pendingObservations(sessionId)) {
            n += x.atEpochMilli() >= lo && x.atEpochMilli() < hi ? 1 : 0;
        }
        put(c, "probes", n);
        n = 0;
        for (String json : evidence.activityWindows(sessionId)) {
            try {
                long st = com.keyring.activity.ActivityWindow.fromJson(json).startMs();
                n += st >= lo && st < hi ? 1 : 0;
            } catch (IOException damaged) {
                // never uploaded
            }
        }
        put(c, "activity", n);
        n = 0;
        int f = 0;
        for (String json : evidence.analysisWindows(sessionId)) {
            try {
                com.keyring.analysis.WindowRecord w = com.keyring.analysis.WindowRecord.fromJson(json);
                if (w.start() >= lo && w.start() < hi) {
                    n++;
                    f += w.findings().size();
                }
            } catch (IOException damaged) {
                // never uploaded
            }
        }
        put(c, "logs", n);
        put(c, "findings", f);
        n = 0;
        for (EvidenceStore.Shot x : evidence.allShots(sessionId)) {
            // A shot recorded as unrecoverable never arrived: a minute batch must not claim it.
            n += x.atEpochMilli() >= lo && x.atEpochMilli() < hi && !EvidenceStore.UNRECOVERABLE.equals(x.uploadState()) ? 1 : 0;
        }
        put(c, "screenshots", n);
        return c;
    }

    private static void put(java.util.Map<String, Integer> m, String k, int v) {
        if (v > 0) {
            m.put(k, v);
        }
    }

    /** The stable id of a minute batch: the same session and minute always give the same id, so retries and the final upload write the same row. */
    static String batchId(String sessionId, long minuteStartMs) {
        return java.util.UUID.nameUUIDFromBytes(("keyring-batch/1:" + sessionId + ":" + minuteStartMs).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void upsertBatchRow(SupabaseClient client, AuthState login, Membership m, String sessionId, long minuteStart,
                                java.util.Map<String, Integer> counts, java.util.Map<String, Object> meta) throws AuthException, IOException {
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("id", batchId(sessionId, minuteStart));
        row.put("session_id", sessionId);
        row.put("tenant_id", m.tenantId());
        row.put("workspace_id", m.workspaceId());
        row.put("employee_id", m.employeeId());
        row.put("minute_start", iso(minuteStart));
        row.put("minute_end", iso(minuteStart + 60_000L));
        row.put("counts", counts);
        row.put("meta", meta);
        client.upsertAnalysis(login.accessToken(), "evidence_batches", List.of(row));
    }

    /**
     * Sends the evidence OBSERVED in one UTC minute [minuteStart, +60 s) of a session (telemetry, probes, activity, log windows with findings, and screenshots only if
     * {@code withShots}) and then ONE batch row that records the minute and its counts. Records first, batch row last: a batch row means its records arrived. Same lock,
     * authorization and idempotent upserts as the final upload. Nothing is deleted locally; the final upload still sends the session (merging by id) and removes local evidence.
     * Returns the counts, or null if the session was already uploaded in full (nothing to do). A minute with no records sends nothing and returns an empty map.
     *
     * @throws UnsupportedSchemaException when the server schema has no batch table (the after-clock-out path carries everything instead)
     */
    public java.util.Map<String, Integer> uploadEvidenceMinute(Session s, Outbox.Binding binding, long minuteStart, boolean withShots,
                                                               java.util.Map<String, Object> meta)
            throws ConfigException, IOException {
        SupabaseConfig config = SupabaseConfig.load();
        signedIn();
        try (UploadLock ignored = UploadLock.acquire(store)) {
            String sid = s.sessionId();
            if (outbox.isUploaded(sid)) {
                return null;
            }
            long lo = minuteStart, hi = minuteStart + 60_000L;
            java.util.Map<String, Integer> counts = minuteCounts(sid, lo, hi);
            if (!withShots) {
                counts.remove("screenshots");
            }
            if (counts.isEmpty()) {
                return counts;
            }
            SupabaseClient client = clients.create(config);
            Authorized who = authorize(client, config);
            Membership m = null;
            for (Membership x : who.memberships()) {
                if (binding.bound() && x.employeeId().equals(binding.employeeId()) && x.workspaceId().equals(binding.workspaceId())) {
                    m = x;
                }
            }
            if (m == null) {
                throw new ConfigException("no workspace membership matches this session; live evidence waits");
            }
            try {
                if (!batchesSupported(client, who.login())) {
                    throw new UnsupportedSchemaException("the server schema does not support minute batches yet; evidence uploads after clock-out as before");
                }
                String deviceId = ensureDeviceId(client, who.login(), m);
                client.upsertSession(who.login().accessToken(), sid, m.tenantId(), m.workspaceId(), m.employeeId(),
                        deviceId, iso(s.clockInEpochMilli()), iso(s.clockOutEpochMilli()));
                java.util.Map<String, Integer> sent = new java.util.LinkedHashMap<>();
                put(sent, "telemetry", uploadTelemetry(client, who.login(), sid, lo, hi));
                put(sent, "probes", uploadObservations(client, who.login(), sid, lo, hi));
                put(sent, "activity", uploadActivity(client, who.login(), m, deviceId, sid, lo, hi));
                int logs = uploadAnalysis(client, who.login(), m, deviceId, sid, lo, hi);
                put(sent, "logs", logs);
                if (counts.containsKey("findings")) {
                    sent.put("findings", counts.get("findings"));
                }
                if (withShots) {
                    put(sent, "screenshots", uploadShots(client, who.login(), m, deviceId, sid, lo, hi));
                }
                upsertBatchRow(client, who.login(), m, sid, minuteStart, sent, meta);
                return sent;
            } catch (AuthException e) {
                if (e.httpStatus() == 401) {
                    auth.markSignInNeeded();
                    throw new AuthRequiredException("the server rejected the session: " + e.getMessage());
                }
                throw new IOException("the server refused the live evidence: " + e.getMessage(), e);
            }
        }
    }

    /** Thrown when the hosted schema predates minute batches. */
    public static final class UnsupportedSchemaException extends ConfigException {
        public UnsupportedSchemaException(String message) {
            super(message);
        }
    }

    /**
     * Called by the final upload (the lock is held, the records were just sent): writes the batch rows of minutes that were not acknowledged live, so the minute list is complete
     * for sessions recorded with live evidence enabled. Never fails the final upload: an old schema or a refused row only means the minute list stays shorter.
     */
    void finalizeBatches(SupabaseClient client, AuthState login, Membership m, Session s, java.util.Set<Long> acknowledged,
                         java.util.Map<String, Object> meta) {
        try {
            if (!batchesSupported(client, login)) {
                return;
            }
            long first = s.clockInEpochMilli() / 60_000L * 60_000L;
            long last = s.clockOutEpochMilli() == null ? first : s.clockOutEpochMilli();
            for (long t = first; t <= last && t < first + 24L * 3_600_000L; t += 60_000L) {
                if (acknowledged.contains(t)) {
                    continue;
                }
                java.util.Map<String, Integer> c = minuteCounts(s.sessionId(), t, t + 60_000L);
                if (!c.isEmpty()) {
                    upsertBatchRow(client, login, m, s.sessionId(), t, c, meta);
                }
            }
        } catch (AuthException | IOException e) {
            // the minute list is an index; the evidence itself is already uploaded
        }
    }

    private LiveEvidence liveEvidence;

    public void setLiveEvidence(LiveEvidence l) {
        this.liveEvidence = l;
    }

    private record Ready(Outbox.Pending pending, Membership membership, String deviceId) {}

    /** The only event types sent while a session runs (live updates, slice 1). */
    static final java.util.Set<String> LIVE_TYPES = java.util.Set.of("CLOCK_IN", "BREAK_START", "RESUME", "CLOCK_OUT");

    /**
     * Sends the session row and the not-yet-acknowledged LIVE events (start, break, resume, finish) of one session, WITHOUT free-text reasons.
     * Same lock, authorization, device row and idempotent upserts as the normal upload, so it can neither interleave with it nor regress what it wrote:
     * a session whose normal upload already completed is left alone, and the normal upload later re-sends these same event ids (merging, adding the reasons).
     * Returns the ids the server confirmed.
     */
    public java.util.Set<String> uploadLive(Session s, Outbox.Binding binding, java.util.Set<String> acknowledged)
            throws ConfigException, IOException {
        SupabaseConfig config = SupabaseConfig.load();
        signedIn();
        try (UploadLock ignored = UploadLock.acquire(store)) {
            if (outbox.isUploaded(s.sessionId())) {
                return java.util.Set.of();
            }
            List<SupabaseClient.EventRow> rows = new ArrayList<>();
            java.util.Set<String> ids = new java.util.LinkedHashSet<>();
            for (SessionEvent e : s.events()) {
                if (LIVE_TYPES.contains(e.type()) && !acknowledged.contains(e.id())) {
                    rows.add(new SupabaseClient.EventRow(e.id(), s.sessionId(), e.type(), null, iso(e.atEpochMilli())));
                    ids.add(e.id());
                }
            }
            if (rows.isEmpty()) {
                return java.util.Set.of();
            }
            SupabaseClient client = clients.create(config);
            Authorized who = authorize(client, config);
            Membership m = null;
            for (Membership x : who.memberships()) {
                if (binding.bound() && x.employeeId().equals(binding.employeeId()) && x.workspaceId().equals(binding.workspaceId())) {
                    m = x;
                }
            }
            if (m == null) {
                throw new ConfigException("no workspace membership matches this session; live updates wait");
            }
            try {
                String deviceId = ensureDeviceId(client, who.login(), m);
                client.upsertSession(who.login().accessToken(), s.sessionId(), m.tenantId(), m.workspaceId(), m.employeeId(),
                        deviceId, iso(s.clockInEpochMilli()), iso(s.clockOutEpochMilli()));
                client.upsertEvents(who.login().accessToken(), rows);
            } catch (AuthException e) {
                if (e.httpStatus() == 401) {
                    auth.markSignInNeeded();
                    throw new AuthRequiredException("the server rejected the session: " + e.getMessage());
                }
                throw new IOException("the server refused the live update: " + e.getMessage(), e);
            }
            return ids;
        }
    }

    private Result failed(String sid, Exception e) {
        if (e instanceof AuthException auth401) {
            boolean expired = auth401.httpStatus() == 401;
            if (expired) {
                auth.markSignInNeeded();
            }
            return new Result(sid, false, false, "server denied upload of " + sid + ": "
                    + e.getMessage(), expired ? Failure.AUTH : Failure.DENIED);
        }
        Failure kind = e instanceof com.keyring.auth.NetworkException ? Failure.NETWORK
                : e.getMessage() != null && e.getMessage().startsWith("server error")
                ? Failure.SERVER : Failure.LOCAL;
        return new Result(sid, false, false,
                "upload of " + sid + " failed (" + e.getMessage() + "); kept for retry.", kind);
    }

    private static Result skip(Outbox.Pending p) {
        String sid = p.session().sessionId();
        if (p.session().employeeId() == null) {
            return new Result(sid, false, true,
                    "session " + sid + " was recorded before sign-in; kept local, never uploaded.");
        }
        return new Result(sid, false, true, "session " + sid + " belongs to a workspace or "
                + "account you are not currently signed in to; kept locally.");
    }

    /** Persists the last failure for status display; clears on total success. */
    private void recordOutcome(List<Result> results) {
        for (Result r : results) {
            if (!r.uploaded() && !r.skipped()) {
                outbox.recordFailure(r.sessionId(), r.message());
                return;
            }
        }
        boolean anyPending = results.stream().anyMatch(r -> !r.uploaded() && r.skipped());
        if (!anyPending) {
            outbox.clearFailure();
        }
    }

    private String uploadBoundaries(SupabaseClient client, AuthState login, Membership m,
                                    Session s) throws AuthException, IOException {
        String sid = s.sessionId();
        String deviceId = ensureDeviceId(client, login, m);
        client.upsertSession(login.accessToken(), sid, m.tenantId(), m.workspaceId(),
                m.employeeId(), deviceId, iso(s.clockInEpochMilli()),
                iso(s.clockOutEpochMilli()));
        List<SupabaseClient.EventRow> rows = new ArrayList<>();
        for (SessionEvent e : s.events()) {
            rows.add(new SupabaseClient.EventRow(e.id(), sid, e.type(), e.reason(),
                    iso(e.atEpochMilli())));
        }
        client.upsertEvents(login.accessToken(), rows);
        return deviceId;
    }

    /**
     * Uploads pending telemetry in chunks. Returns the sample count.
     * Any failure aborts with the pending files kept for retry.
     */
    private int uploadTelemetry(SupabaseClient client, AuthState login, String sessionId)
            throws AuthException, IOException {
        return uploadTelemetry(client, login, sessionId, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /** Samples OBSERVED in [lo, hi) (epoch ms); the whole session for the final upload. */
    private int uploadTelemetry(SupabaseClient client, AuthState login, String sessionId, long lo, long hi)
            throws AuthException, IOException {
        List<TelemetrySample> samples = new ArrayList<>();
        for (TelemetrySample x : evidence.pendingSamples(sessionId)) {
            if (x.atEpochMilli() >= lo && x.atEpochMilli() < hi) {
                samples.add(x);
            }
        }
        final int chunk = 500;
        for (int i = 0; i < samples.size(); i += chunk) {
            List<SupabaseClient.TelemetryRow> rows = new ArrayList<>();
            for (TelemetrySample s : samples.subList(i, Math.min(i + chunk, samples.size()))) {
                rows.add(new SupabaseClient.TelemetryRow(s.id(), s.sessionId(),
                        iso(s.atEpochMilli()), s.cpuPct(), s.memUsedBytes(), s.memTotalBytes()));
            }
            client.upsertTelemetry(login.accessToken(), rows);
        }
        return samples.size();
    }

    private final java.util.concurrent.atomic.AtomicLong analysisConfirmed = new java.util.concurrent.atomic.AtomicLong();

    /** Analysis windows the server confirmed since this process started. */
    public long analysisWindowsConfirmed() {
        return analysisConfirmed.get();
    }

    /**
     * Uploads derived on-device analysis: window aggregates, then findings, bound
     * to the same tenant/workspace/employee/device as the session. Raw log
     * content does not exist in these records. Retry-safe: ids are stable.
     */
    private int uploadAnalysis(SupabaseClient client, AuthState login, Membership m, String deviceId,
                               String sessionId) throws AuthException, IOException {
        com.keyring.analysis.AnalysisSummary.ensure(evidence, sessionId);
        return uploadAnalysis(client, login, m, deviceId, sessionId, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /** Analysis windows (with their findings) that START in [lo, hi). */
    private int uploadAnalysis(SupabaseClient client, AuthState login, Membership m, String deviceId,
                               String sessionId, long lo, long hi) throws AuthException, IOException {
        List<com.keyring.analysis.WindowRecord> windows = new ArrayList<>();
        for (String json : evidence.analysisWindows(sessionId)) {
            try {
                com.keyring.analysis.WindowRecord wr = com.keyring.analysis.WindowRecord.fromJson(json);
                if (wr.start() >= lo && wr.start() < hi) {
                    windows.add(wr);
                }
            } catch (IOException damaged) {
                // Kept in quarantine by the evidence store; never uploaded.
            }
        }
        if (windows.isEmpty()) {
            return 0;
        }
        String now = Instant.now().toString();
        List<java.util.Map<String, Object>> windowRows = new ArrayList<>();
        List<java.util.Map<String, Object>> findingRows = new ArrayList<>();
        for (com.keyring.analysis.WindowRecord w : windows) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", w.id());
            row.put("session_id", sessionId);
            row.put("tenant_id", m.tenantId());
            row.put("workspace_id", m.workspaceId());
            row.put("employee_id", m.employeeId());
            row.put("device_id", deviceId);
            row.put("scope", w.scope());
            row.put("window_start", iso(w.start()));
            row.put("window_end", iso(w.end()));
            row.put("analysis_version", com.keyring.analysis.WindowRecord.VERSION);
            row.put("partial", w.partial());
            row.put("end_reason", w.endReason());
            row.put("measurements", w.measurements());
            row.put("coverage", w.coverage());
            row.put("updated_at", now);
            windowRows.add(row);
            for (com.keyring.analysis.Finding f : w.findings()) {
                java.util.Map<String, Object> fr = new java.util.LinkedHashMap<>();
                fr.put("id", f.id());
                fr.put("window_id", w.id());
                fr.put("session_id", sessionId);
                fr.put("tenant_id", m.tenantId());
                fr.put("workspace_id", m.workspaceId());
                fr.put("employee_id", m.employeeId());
                fr.put("rule_id", f.ruleId());
                fr.put("kind", f.kind());
                fr.put("dimension", f.dimension());
                fr.put("severity", f.severity());
                fr.put("analysis_version", f.analysisVersion());
                fr.put("identifier", f.identifier());
                fr.put("window_start", iso(f.windowStart()));
                fr.put("window_end", iso(f.windowEnd()));
                fr.put("evidence_quality", f.evidenceQuality());
                fr.put("evidence", f.evidence());
                fr.put("coverage", f.coverage());
                fr.put("explanation", f.explanation());
                fr.put("limitations", f.limitations());
                findingRows.add(fr);
            }
        }
        for (int i = 0; i < windowRows.size(); i += 50) {
            client.upsertAnalysis(login.accessToken(), "analysis_windows",
                    windowRows.subList(i, Math.min(i + 50, windowRows.size())));
        }
        for (int i = 0; i < findingRows.size(); i += 100) {
            client.upsertAnalysis(login.accessToken(), "analysis_findings",
                    findingRows.subList(i, Math.min(i + 100, findingRows.size())));
        }
        analysisConfirmed.addAndGet(windows.size());
        return windows.size();
    }

    private final java.util.concurrent.atomic.AtomicLong activityConfirmed = new java.util.concurrent.atomic.AtomicLong();

    /** Activity windows the server confirmed since this process started. */
    public long activityWindowsConfirmed() {
        return activityConfirmed.get();
    }

    /**
     * Uploads work-activity windows (aggregates only: durations in milliseconds, per-application foreground
     * durations, the source states). Bound to the session's tenant, workspace, employee and device. Retry-safe: stable ids.
     */
    private int uploadActivity(SupabaseClient client, AuthState login, Membership m, String deviceId,
                               String sessionId) throws AuthException, IOException {
        return uploadActivity(client, login, m, deviceId, sessionId, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /** Activity windows that START in [lo, hi). */
    private int uploadActivity(SupabaseClient client, AuthState login, Membership m, String deviceId,
                               String sessionId, long lo, long hi) throws AuthException, IOException {
        List<java.util.Map<String, Object>> rows = new ArrayList<>();
        String now = Instant.now().toString();
        for (String json : evidence.activityWindows(sessionId)) {
            com.keyring.activity.ActivityWindow w;
            try {
                w = com.keyring.activity.ActivityWindow.fromJson(json);
            } catch (IOException damaged) {
                continue; // kept in quarantine by the evidence store; never uploaded
            }
            if (w.startMs() < lo || w.startMs() >= hi) {
                continue;
            }
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", w.id());
            row.put("session_id", sessionId);
            row.put("tenant_id", m.tenantId());
            row.put("workspace_id", m.workspaceId());
            row.put("employee_id", m.employeeId());
            row.put("device_id", deviceId);
            row.put("window_start", iso(w.startMs()));
            row.put("window_end", iso(w.endMs()));
            row.put("partial", w.partial());
            row.put("end_reason", w.endReason());
            row.put("below_threshold_ms", w.belowThresholdMs());
            row.put("idle_ms", w.idleMs());
            row.put("unknown_ms", w.unknownMs());
            row.put("unobserved_ms", w.unobservedMs());
            row.put("idle_enabled", w.idleEnabled());
            row.put("apps_enabled", w.appsEnabled());
            row.put("app_unknown_ms", w.appUnknownMs());
            row.put("fully_observed_ms", w.fullyObservedMs());
            row.put("app_ms", w.appsJson());
            row.put("domains_enabled", w.domainsEnabled());
            row.put("browser_domain_unavailable_ms", w.domainUnavailableMsOrZero());
            row.put("domain_ms", w.domainsJson());
            row.put("browser_apps", w.browserApps());
            row.put("source", w.source());
            row.put("source_state", w.sourceState());
            row.put("app_source", w.appSource());
            row.put("app_source_state", w.appSourceState());
            row.put("idle_threshold_ms", w.idleThresholdMs());
            row.put("sample_ms", w.sampleMs());
            row.put("activity_version", w.version());
            row.put("updated_at", now);
            rows.add(row);
        }
        for (int i = 0; i < rows.size(); i += 50) {
            client.upsertAnalysis(login.accessToken(), "activity_windows",
                    rows.subList(i, Math.min(i + 50, rows.size())));
        }
        activityConfirmed.addAndGet(rows.size());
        return rows.size();
    }

    /**
     * Uploads the session's activity-based rating (a derived record with its inputs, coverages and the formula and
     * policy versions). The policy itself is never uploaded. Retry-safe: the id is stable.
     */
    private int uploadRating(SupabaseClient client, AuthState login, Membership m, String deviceId, String sessionId)
            throws AuthException, IOException {
        String json = evidence.readRating(sessionId);
        if (json == null) {
            return 0;
        }
        com.keyring.activity.RatingEngine.Rating r = com.keyring.activity.RatingEngine.Rating.fromJson(json);
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("id", r.id());
        row.put("session_id", sessionId);
        row.put("tenant_id", m.tenantId());
        row.put("workspace_id", m.workspaceId());
        row.put("employee_id", m.employeeId());
        row.put("device_id", deviceId);
        row.put("label", com.keyring.activity.RatingEngine.LABEL);
        row.put("formula_version", r.formulaVersion());
        row.put("policy_version", r.policyVersion());
        row.put("policy_source", r.policySource());
        row.put("role", r.role());
        row.put("status", r.status());
        row.put("rating", r.rating());
        row.put("reason", r.reason());
        row.put("productive_ms", r.productiveMs());
        row.put("neutral_ms", r.neutralMs());
        row.put("unproductive_ms", r.unproductiveMs());
        row.put("uncategorized_ms", r.uncategorizedMs());
        row.put("idle_ms", r.idleMs());
        row.put("uncovered_ms", r.uncoveredMs());
        row.put("eligible_running_ms", r.eligibleRunningMs());
        row.put("observed_ms", r.observedMs());
        row.put("observation_coverage", r.observationCoverage());
        row.put("policy_coverage", r.policyCoverage());
        row.put("min_observation_coverage", r.minObservation());
        row.put("min_policy_coverage", r.minPolicy());
        row.put("computed_at", iso(r.computedAtMs()));
        row.put("updated_at", Instant.now().toString());
        client.upsertAnalysis(login.accessToken(), "activity_ratings", List.of(row));
        return 1;
    }

    /** Sent last: if migration 0004 is missing, everything else is already stored. */
    private int uploadObservations(SupabaseClient client, AuthState login, String sessionId)
            throws AuthException, IOException {
        return uploadObservations(client, login, sessionId, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    private int uploadObservations(SupabaseClient client, AuthState login, String sessionId, long lo, long hi)
            throws AuthException, IOException {
        List<Observation> all = new ArrayList<>();
        for (Observation x : evidence.pendingObservations(sessionId)) {
            if (x.atEpochMilli() >= lo && x.atEpochMilli() < hi) {
                all.add(x);
            }
        }
        final int chunk = 100;
        for (int i = 0; i < all.size(); i += chunk) {
            List<SupabaseClient.ObservationRow> rows = new ArrayList<>();
            for (Observation o : all.subList(i, Math.min(i + chunk, all.size()))) {
                rows.add(new SupabaseClient.ObservationRow(o.id(), o.sessionId(),
                        iso(o.atEpochMilli()), o.kind(), o.status(), o.source(), o.data(),
                        o.detail()));
            }
            client.upsertObservations(login.accessToken(), rows);
        }
        return all.size();
    }

    /**
     * Uploads pending screenshots: object bytes first (upsert by path), then
     * metadata. Returns the shot count. A metadata failure after a confirmed
     * object upload keeps both pending; the retry re-PUTs (same path, same
     * bytes) and then finalizes metadata — never a duplicate, never shown as
     * available before confirmation.
     */
    private int uploadShots(SupabaseClient client, AuthState login, Membership m,
                            String deviceId, String sessionId)
            throws AuthException, IOException {
        return uploadShots(client, login, m, deviceId, sessionId, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /** Screenshots CAPTURED in [lo, hi). */
    private int uploadShots(SupabaseClient client, AuthState login, Membership m,
                            String deviceId, String sessionId, long lo, long hi)
            throws AuthException, IOException {
        List<EvidenceStore.Shot> shots = new ArrayList<>();
        for (EvidenceStore.Shot x : evidence.pendingShots(sessionId)) {
            if (x.atEpochMilli() >= lo && x.atEpochMilli() < hi) {
                shots.add(x);
            }
        }
        int done = 0;
        IOException unreadable = null;
        for (EvidenceStore.Shot shot : shots) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("upload stopped");
            }
            byte[] bytes;
            try {
                bytes = evidence.readShotBytes(sessionId, shot.id());
            } catch (EvidenceStore.UnrecoverableShotException gone) {
                // Missing or damaged for good: a final, truthful outcome (never "done"). The rest of the session's evidence proceeds and the session can complete.
                evidence.markShot(sessionId, shot.id(), EvidenceStore.UNRECOVERABLE, gone.getMessage());
                continue;
            } catch (IOException e) {
                // Locked file, unavailable key store or another transient problem: kept and retried.
                evidence.markShot(sessionId, shot.id(), "failed",
                        "local image unreadable: " + e.getMessage());
                unreadable = e; // upload the rest; the session stays pending
                continue;
            }
            try {
                client.uploadObject(login.accessToken(), shot.objectPath(), bytes, shot.mimeType());
            } catch (IOException | AuthException e) {
                evidence.markShot(sessionId, shot.id(), "failed",
                        "object upload: " + e.getMessage());
                throw e;
            }
            try {
                client.upsertScreenshots(login.accessToken(), List.of(
                        new SupabaseClient.ShotRow(shot.id(), sessionId, m.tenantId(),
                                m.workspaceId(), m.employeeId(), deviceId, iso(shot.atEpochMilli()),
                                shot.displayId(), shot.mimeType(), shot.widthPx(), shot.heightPx(),
                                shot.bytes(), shot.sha256(), shot.objectPath())));
            } catch (IOException | AuthException e) {
                evidence.markShot(sessionId, shot.id(), "failed",
                        "metadata upload: " + e.getMessage());
                throw e;
            }
            evidence.markShot(sessionId, shot.id(), "done", null);
            done++;
        }
        if (unreadable != null) {
            throw unreadable;
        }
        return done;
    }

    /**
     * The membership a pending session uploads under. Sessions stamped with an
     * employee id at clock-in stay attributable even if the login lapsed before
     * clock-out; sessions recorded before sign-in never are.
     */
    private static Membership membershipFor(List<Membership> memberships, Outbox.Pending p) {
        Outbox.Binding b = p.binding();
        Session s = p.session();
        for (Membership m : memberships) {
            if (b.bound() && b.employeeId() != null) {
                if (m.employeeId().equals(b.employeeId())
                        && m.workspaceId().equals(b.workspaceId())) {
                    return m;
                }
            } else if (s.employeeId() != null && m.employeeId().equals(s.employeeId())
                    && m.workspaceCode().equals(s.workspaceCode())) {
                return m;
            }
        }
        return null;
    }

    private String ensureDeviceId(SupabaseClient client, AuthState login, Membership m)
            throws AuthException, IOException {
        Path deviceFile = store.dir().resolve("device.json");
        String cached = readDeviceId(deviceFile, m.employeeId());
        String hostname = hostname();
        if (cached != null) {
            try {
                return client.ensureDevice(login.accessToken(), m.tenantId(), m.employeeId(),
                        cached, hostname, os());
            } catch (IOException | AuthException e) {
                // Fall through to a fresh lookup below.
            }
        }
        String fresh = java.util.UUID.randomUUID().toString();
        String id = client.ensureDevice(login.accessToken(), m.tenantId(), m.employeeId(),
                fresh, hostname, os());
        try {
            com.keyring.util.Durable.write(deviceFile, "{\"employeeId\":" + jq(m.employeeId())
                    + ",\"deviceId\":" + jq(id) + "}");
        } catch (IOException ignored) {
            // Cache is best-effort; the server lookup stays authoritative.
        }
        return id;
    }

    private static String readDeviceId(Path deviceFile, String employeeId) {
        try {
            if (!Files.isRegularFile(deviceFile)) {
                return null;
            }
            String json = Files.readString(deviceFile, StandardCharsets.UTF_8);
            if (json.contains(jq(employeeId))) {
                int i = json.indexOf("\"deviceId\"");
                if (i >= 0) {
                    int s = json.indexOf('"', json.indexOf(':', i) + 1) + 1;
                    int e = json.indexOf('"', s);
                    if (s > 0 && e > s) {
                        return json.substring(s, e);
                    }
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private AuthState refresh(SupabaseClient client, AuthState login)
            throws ConfigException, IOException {
        if (login.refreshToken() == null) {
            auth.markSignInNeeded();
            throw new AuthRequiredException("sign-in expired and no refresh token is stored. "
                    + "Run keyring login again.");
        }
        try {
            AuthState fresh = client.refresh(login.refreshToken());
            if (!auth.saveRefreshed(login, fresh)) {
                throw new AuthRequiredException("signed out or in again during the upload; "
                        + "retry. Run keyring login if signed out.");
            }
            return fresh;
        } catch (AuthException e) {
            auth.markSignInNeeded();
            throw new AuthRequiredException("sign-in expired and refresh was rejected: "
                    + e.getMessage() + " Run keyring login again.");
        }
    }

    static String describe(AuthState login) {
        return login.describe();
    }

    static String iso(long epochMilli) {
        return Instant.ofEpochMilli(epochMilli).toString();
    }

    static String iso(Long epochMilli) {
        return epochMilli == null ? null : iso((long) epochMilli);
    }

    static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    static String os() {
        return System.getProperty("os.name", "unknown")
                + " " + System.getProperty("os.version", "");
    }

    private static String jq(String v) {
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
