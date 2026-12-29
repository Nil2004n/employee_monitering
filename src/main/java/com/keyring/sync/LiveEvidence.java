package com.keyring.sync;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Membership;
import com.keyring.auth.SupabaseClient;
import com.keyring.util.Durable;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Optional LIVE EVIDENCE: while a session runs, the evidence the person already enabled is sent in one-minute batches (the data contract is in docs/supabase/contracts/MONITORING_CONTRACT.md).
 *
 * <ul>
 *   <li><b>Batch</b> = session id + workspace id + a stable batch id (derived from session and minute) + the UTC minute window [start, start+60 s) + the counts of records whose
 *       OBSERVED time is inside it. Every record keeps its own observation time; the server stamps the receipt time. A retry or a late arrival lands in the SAME minute because
 *       the minute is computed from the observation, never from the send time.</li>
 *   <li><b>Cadence</b>: completed minutes are attempted about every 60 s while the session runs; the remainder at clock-out. Never promised to the second; offline means later.</li>
 *   <li><b>Off by default</b>, separate versioned consent ({@link ActivitySettings#liveEvidence}); screenshots need a further consent ({@link ActivitySettings#liveScreenshots}) and
 *       the existing screenshot consent. Applies only to sessions that STARTED after the consent (screenshots: captured after it). Nothing is collected by this class: it only sends
 *       what collectors with their own consents already stored. No raw journal, break reasons, URLs or titles.</li>
 *   <li><b>Durability</b>: the evidence stays in the local store until the final upload confirms. The journal here only remembers which minutes the server acknowledged.
 *       Failures back off (5 s doubling to 5 min). A server schema without the batch table is detected once (HTTP 404 on the probe) and reported; the after-clock-out path is unaffected.</li>
 *   <li><b>Reconciliation</b>: the final upload re-sends the same record ids (merging) and writes the batch rows of minutes not acknowledged live; a delayed live request cannot reopen or
 *       re-time a finished session (server trigger) and this class skips sessions already uploaded in full.</li>
 * </ul>
 */
public final class LiveEvidence implements AutoCloseable {
    public enum State { OFF, WAITING, OK, OFFLINE, AUTH, BLOCKED, UNSUPPORTED }

    public record Status(State state, String detail, long minutesSent, int minutesWaiting, long lastSentAtMs) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", state.name().toLowerCase());
            m.put("detail", detail);
            m.put("minutesSent", minutesSent);
            m.put("minutesWaiting", minutesWaiting);
            m.put("lastSentAt", lastSentAtMs == 0 ? null : lastSentAtMs);
            return m;
        }
    }

    static final long MINUTE = 60_000L, GRACE_MS = 3_000L, CADENCE_MS = 60_000L, BASE_BACKOFF_MS = 5_000L, MAX_BACKOFF_MS = 300_000L, POLL_MS = 2_000L;
    /** Minutes sent per attempt; a longer backlog is worked off over the following attempts (and anything left goes up with the final upload). */
    static final int MAX_MINUTES_PER_ATTEMPT = 10;
    /** A session longer than this stops live batching (the rest is the after-clock-out path). */
    static final long MAX_SESSION_MS = 24L * 3_600_000L;

    private final SessionStore store;
    private final Outbox outbox;
    private final Uploader uploader;
    private final ActivitySettings consent, shotsConsent, screenshotConsent;
    private final LiveSync.Binder binder;
    private final LongSupplier clockMs;
    private final IntSupplier shotIntervalSec;
    private final Path dir;
    private final Object signal = new Object();
    private volatile boolean closed;
    private Thread thread;
    private volatile Status status = new Status(State.OFF, "live evidence is off", 0, 0, 0);
    private long sent, lastSentAt, notBefore;
    private int failures, waiting;

    public LiveEvidence(SessionStore store, Outbox outbox, Uploader uploader, ActivitySettings consent, ActivitySettings shotsConsent,
                        ActivitySettings screenshotConsent, LiveSync.Binder binder, LongSupplier clockMs, IntSupplier shotIntervalSec) {
        this.store = store;
        this.outbox = outbox;
        this.uploader = uploader;
        this.consent = consent;
        this.shotsConsent = shotsConsent;
        this.screenshotConsent = screenshotConsent;
        this.binder = binder;
        this.clockMs = clockMs;
        this.shotIntervalSec = shotIntervalSec;
        this.dir = store.dir().resolve("live");
    }

    public static LiveEvidence of(AppContext ctx) {
        LiveEvidence l = new LiveEvidence(ctx.store(), ctx.outbox(), ctx.uploader(), ctx.liveEvidence(), ctx.liveScreenshots(), ctx.screenshots(), ctx::bindingFor,
                System::currentTimeMillis, () -> ctx.config().shotSec());
        ctx.uploader().setLiveEvidence(l);
        return l;
    }

    public Status status() {
        return status;
    }

    public void start() {
        thread = new Thread(this::loop, "keyring-live-evidence");
        thread.setDaemon(true);
        thread.start();
    }

    public void wake() {
        synchronized (signal) {
            signal.notifyAll();
        }
    }

    @Override
    public void close() {
        closed = true;
        wake();
        Thread t = thread;
        if (t != null) {
            t.interrupt();
            try {
                t.join(3_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void loop() {
        while (!closed) {
            try {
                tick();
            } catch (RuntimeException e) {
                set(State.OFFLINE, "live evidence error: " + e.getMessage());
            }
            synchronized (signal) {
                try {
                    if (!closed) {
                        signal.wait(POLL_MS);
                    }
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** The minute a timestamp belongs to (UTC, floor). Never depends on the send time. */
    static long minuteOf(long epochMs) {
        return Math.floorDiv(epochMs, MINUTE) * MINUTE;
    }

    /** Minutes of a session that may be sent now: completed ones while it runs, every one up to the clock-out once it has finished. */
    static java.util.List<Long> sendableMinutes(Session s, long now) {
        java.util.List<Long> out = new java.util.ArrayList<>();
        long first = minuteOf(s.clockInEpochMilli());
        Long outAt = s.clockOutEpochMilli();
        long limit = outAt != null ? outAt : now - GRACE_MS;
        for (long t = first; t < first + MAX_SESSION_MS; t += MINUTE) {
            if (outAt != null ? t > outAt : t + MINUTE > limit) {
                break;
            }
            out.add(t);
        }
        return out;
    }

    /** One decision, and at most one batch run. Never throws; with live evidence off it does nothing at all (no request). */
    void tick() {
        long now = clockMs.getAsLong();
        try {
            if (!consent.allowed()) {
                set(State.OFF, consent.renewalRequired() ? "renewed acknowledgment required" : "live evidence is off");
                return;
            }
            Session s = store.load();
            if (s == null || "none".equals(s.sessionId())) {
                set(State.WAITING, "no session");
                return;
            }
            if (s.clockInEpochMilli() < consent.load().enabledAtMs()) {
                set(State.WAITING, "applies from your next clock-in (this session started before you turned it on)");
                return;
            }
            if (outbox.isUploaded(s.sessionId())) {
                deleteJournal(s.sessionId());
                set(State.OK, "this session was already uploaded in full");
                return;
            }
            if (now < notBefore) {
                set(waitingState(), "retrying later");
                return;
            }
            Set<Long> acked = readAcked(s.sessionId());
            List<Long> todo = new java.util.ArrayList<>();
            for (long m : sendableMinutes(s, now)) {
                if (!acked.contains(m)) {
                    todo.add(m);
                }
            }
            waiting = todo.size();
            if (todo.isEmpty()) {
                set(State.OK, "up to date");
                return;
            }
            Outbox.Binding b = binder.apply(s);
            if (b == null || !b.bound()) {
                set(State.WAITING, "this session is not bound to a workspace (sign in, or check membership)");
                return;
            }
            boolean shots = shotsConsent.allowed() && screenshotConsent.allowed() && s.clockInEpochMilli() >= shotsConsent.load().enabledAtMs();
            Map<String, Object> meta = new LinkedHashMap<>();
            if (shots) {
                meta.put("screenshot_interval_sec", shotIntervalSec.getAsInt());
            }
            int done = 0;
            for (long minute : todo) {
                if (done >= MAX_MINUTES_PER_ATTEMPT) {
                    break;
                }
                Map<String, Integer> counts = uploader.uploadEvidenceMinute(s, b, minute, shots, meta);
                if (counts == null) {
                    deleteJournal(s.sessionId());
                    set(State.OK, "this session was already uploaded in full");
                    return;
                }
                acked.add(minute);
                writeAcked(s.sessionId(), acked, minute, counts);
                if (!counts.isEmpty()) {
                    sent++;
                }
                done++;
                waiting--;
            }
            failures = 0;
            lastSentAt = now;
            notBefore = now + (waiting > 0 ? 0 : CADENCE_MS);
            status = new Status(State.OK, waiting > 0 ? waiting + " minute(s) still to send" : "up to date", sent, waiting, lastSentAt);
        } catch (UploadBusyException busy) {
            set(State.WAITING, "an upload is running; trying again shortly");
        } catch (Uploader.UnsupportedSchemaException e) {
            failures = 0;
            notBefore = now + 600_000L;
            set(State.UNSUPPORTED, e.getMessage());
        } catch (AuthRequiredException e) {
            backoff(now);
            set(State.AUTH, e.getMessage());
        } catch (ConfigException e) {
            backoff(now);
            set(State.BLOCKED, e.getMessage());
        } catch (IOException | RuntimeException e) {
            backoff(now);
            set(State.OFFLINE, "waiting for the connection: " + e.getMessage());
        }
    }

    private State waitingState() {
        State st = status.state();
        return st == State.OFF || st == State.OK ? State.OFFLINE : st;
    }

    private void backoff(long now) {
        failures = Math.min(failures + 1, 16);
        notBefore = now + Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << Math.min(failures - 1, 10));
    }

    private void set(State st, String detail) {
        status = new Status(st, detail, sent, st == State.OFF ? 0 : waiting, lastSentAt);
    }

    /**
     * Called by the final upload with the lock held, after the records were sent and before local evidence is removed: writes the batch rows of minutes that were not
     * acknowledged live (only for sessions recorded with live evidence enabled). Never fails the final upload.
     */
    void finalize(Uploader up, SupabaseClient client, AuthState login, Membership m, Session s) {
        try {
            if (!consent.allowed() || s.clockInEpochMilli() < consent.load().enabledAtMs()) {
                return;
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            if (shotsConsent.allowed() && screenshotConsent.allowed()) {
                meta.put("screenshot_interval_sec", shotIntervalSec.getAsInt());
            }
            up.finalizeBatches(client, login, m, s, readAcked(s.sessionId()), meta);
            deleteJournal(s.sessionId());
        } catch (RuntimeException e) {
            // an index only
        }
    }

    // ---- the journal: which minutes the server acknowledged (the evidence itself stays in the local store until the final upload)

    private Path journal(String sessionId) {
        return dir.resolve(sessionId.replaceAll("[^A-Za-z0-9-]", "_") + ".evidence.json");
    }

    Set<Long> readAcked(String sessionId) {
        Set<Long> out = new LinkedHashSet<>();
        try {
            Path p = journal(sessionId);
            if (Files.isRegularFile(p) && JsonIn.parse(Files.readString(p, StandardCharsets.UTF_8)).get("minutes") instanceof Map<?, ?> mm) {
                for (Object k : mm.keySet()) {
                    out.add(Long.parseLong(String.valueOf(k)));
                }
            }
        } catch (IOException | RuntimeException e) {
            // damaged journal: ignored; minutes are re-sent and merge by id
        }
        return out;
    }

    private void writeAcked(String sessionId, Set<Long> acked, long newMinute, Map<String, Integer> counts) throws IOException {
        Files.createDirectories(dir);
        Map<String, Object> minutes = new LinkedHashMap<>();
        Path p = journal(sessionId);
        try {
            if (Files.isRegularFile(p) && JsonIn.parse(Files.readString(p, StandardCharsets.UTF_8)).get("minutes") instanceof Map<?, ?> old) {
                for (Map.Entry<?, ?> e : old.entrySet()) {
                    minutes.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
        } catch (RuntimeException | IOException e) {
            // start over from the acked set
        }
        for (long a : acked) {
            minutes.putIfAbsent(Long.toString(a), Map.of());
        }
        minutes.put(Long.toString(newMinute), new LinkedHashMap<String, Object>(counts));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("sessionId", sessionId);
        doc.put("minutes", minutes);
        Durable.write(p, JsonOut.write(doc));
    }

    private void deleteJournal(String sessionId) {
        try {
            Files.deleteIfExists(journal(sessionId));
        } catch (IOException e) {
            // best effort
        }
    }
}
