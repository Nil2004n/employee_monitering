package com.keyring.sync;

import com.keyring.activity.ActivitySettings;
import com.keyring.agent.Session;
import com.keyring.agent.SessionEvent;
import com.keyring.agent.SessionStore;
import com.keyring.auth.ConfigException;
import com.keyring.util.Durable;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Optional LIVE UPDATES (slice 1): while a session runs, sends only its four lifecycle events (start, break, resume, finish; never the free-text
 * reason) and the session row, shortly after they happen. Everything else (screenshots, app/domain data, idle, logs, telemetry) stays on the
 * after-clock-out path, which is unchanged and remains the source of truth.
 *
 * <ul>
 *   <li><b>Off by default, separate consent</b> ({@link ActivitySettings#live}); applies only to sessions that STARTED after the consent was
 *       given ("from your next clock-in"). Turning it off stops further sends at once. With it off this class makes NO network request.</li>
 *   <li><b>Offline buffering</b>: the events are already durable in the session store; the journal only records which event ids the server has
 *       acknowledged. Failures back off (5 s doubling to 5 min) and never affect clocking in, breaking or clocking out.</li>
 *   <li><b>No duplicates</b>: event ids are stable client-generated UUIDs and uploads are upserts on the primary key, so retries, restarts and the
 *       final after-clock-out upload (which re-sends the same ids with the reasons) merge into the same rows. The live path skips a session whose
 *       final upload already completed, and shares the upload lock, so it cannot regress it.</li>
 * </ul>
 */
public final class LiveSync implements AutoCloseable {
    public enum State { OFF, WAITING, OK, OFFLINE, AUTH, BLOCKED }

    public record Status(State state, String detail, long sentSinceStart, int waiting, long lastSentAtMs) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", state.name().toLowerCase());
            m.put("detail", detail);
            m.put("sent", sentSinceStart);
            m.put("waiting", waiting);
            m.put("lastSentAt", lastSentAtMs == 0 ? null : lastSentAtMs);
            return m;
        }
    }

    /** More events than a real session can have: refuse to send them live (they still upload after clock-out). */
    static final int MAX_EVENTS = 500;
    static final long BASE_BACKOFF_MS = 5_000, MAX_BACKOFF_MS = 300_000, POLL_MS = 3_000;

    /** Resolves the server binding of a session (workspace, employee), or an unbound one. */
    public interface Binder extends Function<Session, Outbox.Binding> {}

    private final SessionStore store;
    private final Outbox outbox;
    private final Uploader uploader;
    private final ActivitySettings consent;
    private final Binder binder;
    private final LongSupplier nanoTime;
    private final Path dir;
    private final Object signal = new Object();
    private volatile boolean closed;
    private Thread thread;
    private volatile Status status = new Status(State.OFF, "live updates are off", 0, 0, 0);
    private long sentTotal, lastSentAt, notBeforeNanos;
    private int failures, waitingNow;

    public LiveSync(SessionStore store, Outbox outbox, Uploader uploader, ActivitySettings consent, Binder binder, LongSupplier nanoTime) {
        this.store = store;
        this.outbox = outbox;
        this.uploader = uploader;
        this.consent = consent;
        this.binder = binder;
        this.nanoTime = nanoTime;
        this.dir = store.dir().resolve("live");
    }

    public static LiveSync of(AppContext ctx) {
        return new LiveSync(ctx.store(), ctx.outbox(), ctx.uploader(), ctx.live(), ctx::bindingFor, System::nanoTime);
    }

    public Status status() {
        return status;
    }

    public void start() {
        thread = new Thread(this::loop, "keyring-live");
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
                set(State.OFFLINE, "live update error: " + e.getMessage());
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

    /** One decision, and one send if one is due. Never throws; with live updates off it does nothing at all. */
    void tick() {
        try {
            if (!consent.allowed()) {
                set(State.OFF, consent.renewalRequired() ? "renewed acknowledgment required" : "live updates are off");
                return;
            }
            Session s = store.load();
            if (s == null || "none".equals(s.sessionId())) {
                set(State.WAITING, "no session");
                return;
            }
            prune();
            if (s.clockInEpochMilli() < consent.load().enabledAtMs()) {
                set(State.WAITING, "applies from your next clock-in (this session started before you turned it on)");
                return;
            }
            if (outbox.isUploaded(s.sessionId())) {
                deleteJournal(s.sessionId());
                set(State.OK, "this session was already uploaded in full");
                return;
            }
            if (s.events().size() > MAX_EVENTS) {
                set(State.WAITING, "too many events for live updates; they upload after clock-out");
                return;
            }
            Set<String> acked = readAcked(s.sessionId());
            int waiting = waitingNow = unacknowledged(s, acked);
            if (waiting == 0) {
                set(State.OK, "up to date");
                return;
            }
            if (nanoTime.getAsLong() - notBeforeNanos < 0) {
                set(State.OFFLINE, "retrying later; " + waiting + " update(s) waiting");
                return;
            }
            Outbox.Binding b = binder.apply(s);
            if (b == null || !b.bound()) {
                status = new Status(State.WAITING, "this session is not bound to a workspace (sign in, or check membership)", sentTotal, waiting, lastSentAt);
                return;
            }
            Set<String> sent = uploader.uploadLive(s, b, acked);
            acked.addAll(sent);
            writeAcked(s.sessionId(), acked);
            sentTotal += sent.size();
            lastSentAt = System.currentTimeMillis();
            failures = 0;
            notBeforeNanos = nanoTime.getAsLong();
            waitingNow = unacknowledged(s, acked);
            status = new Status(State.OK, sent.isEmpty() ? "up to date" : "sent " + sent.size() + " update(s)", sentTotal, waitingNow, lastSentAt);
        } catch (UploadBusyException busy) {
            set(State.WAITING, "an upload is running; trying again shortly");
        } catch (AuthRequiredException e) {
            backoff();
            set(State.AUTH, e.getMessage());
        } catch (ConfigException e) {
            backoff();
            set(State.BLOCKED, e.getMessage());
        } catch (IOException | RuntimeException e) {
            backoff();
            set(State.OFFLINE, "waiting for the connection: " + e.getMessage());
        }
    }

    private static int unacknowledged(Session s, Set<String> acked) {
        int n = 0;
        for (SessionEvent e : s.events()) {
            if (Uploader.LIVE_TYPES.contains(e.type()) && !acked.contains(e.id())) {
                n++;
            }
        }
        return n;
    }

    private void backoff() {
        failures = Math.min(failures + 1, 16);
        long delayMs = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << Math.min(failures - 1, 10));
        notBeforeNanos = nanoTime.getAsLong() + delayMs * 1_000_000L;
    }

    private void set(State st, String detail) {
        status = new Status(st, detail, sentTotal, st == State.OFF ? 0 : waitingNow, lastSentAt);
    }

    // ---- the journal: only which event ids the server has confirmed (the events themselves are already durable in the session store)

    private Path journal(String sessionId) {
        return dir.resolve(sessionId.replaceAll("[^A-Za-z0-9-]", "_") + ".json");
    }

    Set<String> readAcked(String sessionId) {
        Set<String> out = new LinkedHashSet<>();
        try {
            Path p = journal(sessionId);
            if (Files.isRegularFile(p) && JsonIn.parse(Files.readString(p, StandardCharsets.UTF_8)).get("acked") instanceof List<?> l) {
                l.forEach(o -> out.add(String.valueOf(o)));
            }
        } catch (IOException | RuntimeException e) {
            // A damaged journal is ignored: live updates are a convenience copy, and the normal upload is the source of truth.
        }
        return out;
    }

    private void writeAcked(String sessionId, Set<String> acked) throws IOException {
        Files.createDirectories(dir);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionId", sessionId);
        m.put("acked", new ArrayList<>(new TreeSet<>(acked)));
        Durable.write(journal(sessionId), JsonOut.write(m));
    }

    private void deleteJournal(String sessionId) {
        try {
            Files.deleteIfExists(journal(sessionId));
        } catch (IOException e) {
            // best effort
        }
    }

    /** Removes journals of sessions whose normal upload completed. */
    private void prune() {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.json")) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                if (outbox.isUploaded(name.substring(0, name.length() - ".json".length()))) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException | RuntimeException e) {
            // best effort
        }
    }
}
