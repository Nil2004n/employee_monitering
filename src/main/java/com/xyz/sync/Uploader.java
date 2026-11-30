package com.xyz.sync;

import com.xyz.agent.Session;
import com.xyz.agent.SessionEvent;
import com.xyz.agent.SessionStore;
import com.xyz.auth.AuthException;
import com.xyz.auth.AuthState;
import com.xyz.auth.AuthStore;
import com.xyz.auth.ConfigException;
import com.xyz.auth.Membership;
import com.xyz.auth.SupabaseClient;
import com.xyz.auth.SupabaseConfig;
import com.xyz.collect.EvidenceStore;
import com.xyz.collect.TelemetrySample;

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
    public record Result(String sessionId, boolean uploaded, boolean skipped, String message) {}

    private final SessionStore store;
    private final Outbox outbox;
    private final AuthStore auth;
    private final SupabaseClientFactory clients;
    private final EvidenceStore evidence;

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

    /** Uploads one pending session (null = oldest pending). */
    public List<Result> upload(String onlySessionId) throws ConfigException, IOException {
        SupabaseConfig config = SupabaseConfig.load();
        AuthState login = auth.current();
        if (login == null) {
            throw new ConfigException("not signed in. Run xyz login first; "
                    + "pending sessions are kept locally until then.");
        }
        try (UploadLock ignored = UploadLock.acquire(store)) {
            SupabaseClient client = clients.create(config);
            login = ensureFresh(client, config, login);
            List<Membership> memberships;
            try {
                memberships = client.listMemberships(login.accessToken(), login.userId());
            } catch (AuthException e) {
                throw new ConfigException("signed in, but the server rejected the session: "
                        + e.getMessage() + " Run xyz login again.");
            }
            if (memberships.isEmpty()) {
                throw new ConfigException("signed in as " + describe(login)
                        + " but no workspace membership exists. Ask for an invitation, then retry.");
            }
            List<Result> results = new ArrayList<>();
            Outbox.PendingResult pending = outbox.pendingLenient();
            for (String err : pending.errors()) {
                results.add(new Result("?", false, false,
                        "outbox snapshot corrupt (" + err + "); kept for inspection."));
            }
            for (Outbox.Pending p : pending.pendings()) {
                if (onlySessionId != null && !p.session().sessionId().equals(onlySessionId)) {
                    continue;
                }
                results.add(uploadOne(client, login, memberships, p));
            }
            if (onlySessionId != null && results.isEmpty()) {
                results.add(new Result(onlySessionId, false, true,
                        "no pending upload for session " + onlySessionId));
            }
            recordOutcome(results);
            return results;
        }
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

    private Result uploadOne(SupabaseClient client, AuthState login,
                             List<Membership> memberships, Outbox.Pending p) {
        Session s = p.session();
        String sid = s.sessionId();
        if (!p.binding().bound() || p.binding().employeeId() == null) {
            return new Result(sid, false, true,
                    "session " + sid + " was recorded before sign-in; kept local, never uploaded.");
        }
        Membership m = membershipFor(memberships, p.binding());
        if (m == null) {
            return new Result(sid, false, true,
                    "session " + sid + " belongs to a workspace you are no longer a member of; "
                            + "kept locally.");
        }
        try {
            String deviceId = ensureDeviceId(client, login, m);
            client.upsertSession(login.accessToken(), sid, m.tenantId(), m.workspaceId(),
                    m.employeeId(), deviceId, iso(s.clockInEpochMilli()), iso(s.clockOutEpochMilli()));
            List<SupabaseClient.EventRow> rows = new ArrayList<>();
            for (SessionEvent e : s.events()) {
                rows.add(new SupabaseClient.EventRow(e.id(), sid, e.type(), e.reason(),
                        iso(e.atEpochMilli())));
            }
            client.upsertEvents(login.accessToken(), rows);
            int samples = uploadTelemetry(client, login, sid);
            int shots = uploadShots(client, login, m, deviceId, sid);
            evidence.deleteSession(sid);
            outbox.markUploaded(sid);
            return new Result(sid, true, false, "uploaded session " + sid
                    + " (" + samples + " samples, " + shots + " screenshots)");
        } catch (AuthException e) {
            return new Result(sid, false, false,
                    "server denied upload of " + sid + ": " + e.getMessage());
        } catch (IOException e) {
            return new Result(sid, false, false,
                    "upload of " + sid + " failed (" + e.getMessage() + "); kept for retry.");
        }
    }

    /**
     * Uploads pending telemetry in chunks. Returns the sample count.
     * Any failure aborts with the pending files kept for retry.
     */
    private int uploadTelemetry(SupabaseClient client, AuthState login, String sessionId)
            throws AuthException, IOException {
        List<TelemetrySample> samples = evidence.pendingSamples(sessionId);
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
        List<EvidenceStore.Shot> shots = evidence.pendingShots(sessionId);
        int done = 0;
        for (EvidenceStore.Shot shot : shots) {
            byte[] bytes;
            try {
                bytes = evidence.readShotBytes(sessionId, shot.id());
            } catch (IOException e) {
                evidence.markShot(sessionId, shot.id(), "failed",
                        "local image missing: " + e.getMessage());
                throw e;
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
        return done;
    }

    private static Membership membershipFor(List<Membership> memberships, Outbox.Binding b) {
        for (Membership m : memberships) {
            if (m.employeeId().equals(b.employeeId())
                    && m.workspaceId().equals(b.workspaceId())) {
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
            Files.writeString(deviceFile, "{\"employeeId\":" + jq(m.employeeId())
                    + ",\"deviceId\":" + jq(id) + "}", StandardCharsets.UTF_8);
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

    private AuthState ensureFresh(SupabaseClient client, SupabaseConfig config, AuthState login)
            throws ConfigException, IOException {
        if (!login.isExpired()) {
            return login;
        }
        if (login.refreshToken() == null) {
            throw new ConfigException("sign-in expired and no refresh token is stored. "
                    + "Run xyz login again.");
        }
        try {
            AuthState fresh = client.refresh(login.refreshToken());
            auth.save(fresh);
            return fresh;
        } catch (AuthException e) {
            try {
                auth.clear();
            } catch (IOException ignored) {
                // Report re-login regardless.
            }
            throw new ConfigException("sign-in expired and refresh was rejected: "
                    + e.getMessage() + " Run xyz login again.");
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
