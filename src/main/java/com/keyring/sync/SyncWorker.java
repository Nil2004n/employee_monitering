package com.keyring.sync;

import com.keyring.auth.AuthState;
import com.keyring.auth.ConfigException;
import com.keyring.auth.NetworkException;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * The single upload owner inside the agent. Watches the outbox, uploads when
 * there is something it can send, backs off with jitter on failure, and stops
 * trying when only a person can fix the problem. It never asks for a password and
 * never touches session state, so it cannot delay clock-out.
 */
public final class SyncWorker implements AutoCloseable {
    public enum State {
        /** No Supabase configuration. */
        DISABLED,
        /** Nothing that can be sent. */
        IDLE,
        SYNCING,
        /** Server unreachable; retrying. */
        OFFLINE,
        /** Waiting for the employee to sign in; not retrying. */
        AUTH_REQUIRED,
        /** The server refused (membership or policy); retrying slowly. */
        BLOCKED,
        /** Server or local error; retrying. */
        RETRYING
    }

    /**
     * @param poll             how often the outbox is checked
     * @param base             first retry delay
     * @param max              longest retry delay
     * @param membershipMaxAge refresh cached authorization when older than this
     * @param emptyRecheck     an EMPTY workspace list is re-checked this often, so a
     *                         workspace granted just after the last check appears soon
     */
    public record Policy(Duration poll, Duration base, Duration max,
                         Duration membershipMaxAge, Duration emptyRecheck) {
        public Policy(Duration poll, Duration base, Duration max, Duration membershipMaxAge) {
            this(poll, base, max, membershipMaxAge, Duration.ofMinutes(5));
        }

        public static Policy standard() {
            return new Policy(Duration.ofSeconds(10), Duration.ofSeconds(5),
                    Duration.ofMinutes(5), Duration.ofHours(6), Duration.ofMinutes(5));
        }
    }

    private final AppContext ctx;
    private final Policy policy;
    private final DoubleSupplier random;
    private final LongSupplier nanoTime; // monotonic: wall-clock changes cannot stall retries
    private final ReentrantLock uploading = new ReentrantLock();
    private final Object signal = new Object();

    private volatile State state = State.IDLE;
    private volatile String detail = "starting";
    private volatile Long retryAtEpochMilli;
    private long notBeforeNanos;
    private boolean delayed;
    private int failures;
    private long seenRevision = -1;
    private boolean woken;
    private volatile boolean closed;
    private Thread thread;

    public SyncWorker(AppContext ctx, Policy policy) {
        this(ctx, policy, Math::random, System::nanoTime);
    }

    SyncWorker(AppContext ctx, Policy policy, DoubleSupplier random, LongSupplier nanoTime) {
        this.ctx = ctx;
        this.policy = policy;
        this.random = random;
        this.nanoTime = nanoTime;
    }

    public synchronized void start() {
        if (thread != null) {
            return;
        }
        thread = new Thread(this::loop, "keyring-sync");
        thread.setDaemon(true);
        thread.start();
    }

    /** Check the outbox now (does not shorten a failure backoff). */
    public void wake() {
        synchronized (signal) {
            woken = true;
            signal.notifyAll();
        }
    }

    private void loop() {
        while (!closed) {
            try {
                runDue();
            } catch (RuntimeException e) {
                fail(State.RETRYING, "sync error: " + e);
            }
            synchronized (signal) {
                if (!woken && !closed) {
                    try {
                        signal.wait(Math.max(50, policy.poll().toMillis()));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                woken = false;
            }
        }
    }

    /** One scheduling decision, and an upload if one is due. */
    void runDue() {
        if (!uploading.tryLock()) {
            return; // a requested upload is in progress
        }
        try {
            if (ctx.protector() != null && ctx.protector().problem() != null) {
                try {
                    ctx.protector().ensureReady(); // retries only when its delay has passed
                } catch (IOException stillUnavailable) {
                    // Reported by status; nothing else depends on it here.
                }
            }
            ctx.auth().current(); // retries a stored sign-in that could not be loaded
            if (ctx.config() == null) {
                set(State.DISABLED, "no keyring.properties: records stay on this machine");
                return;
            }
            try {
                ctx.ensureCurrentSnapshot();
            } catch (IOException e) {
                set(State.RETRYING, "cannot queue the closed session: " + e.getMessage());
                return;
            }
            if (ctx.auth().revision() != seenRevision) {
                seenRevision = ctx.auth().revision();
                resetBackoff(); // signed in or out: try again immediately
            }
            boolean waiting = hasUploadable();
            AuthState login = ctx.auth().current();
            if (login == null || ctx.auth().signInNeeded()) {
                if (login == null && ctx.auth().problem() != null) {
                    set(State.AUTH_REQUIRED, ctx.auth().problem());
                } else if (waiting || login != null) {
                    set(State.AUTH_REQUIRED, "sign in to upload pending records (keyring login)");
                } else {
                    set(State.IDLE, "not signed in");
                }
                return;
            }
            if (delayed && nanoTime.getAsLong() - notBeforeNanos < 0) {
                return;
            }
            if (!waiting) {
                if (membershipsStale(login)) {
                    attempt(false);
                } else {
                    resetBackoff();
                    set(State.IDLE, "nothing waiting to upload");
                }
                return;
            }
            attempt(true);
        } finally {
            uploading.unlock();
        }
    }

    private void attempt(boolean upload) {
        set(State.SYNCING, upload ? "uploading" : "checking workspace access");
        try {
            if (!upload) {
                ctx.uploader().refreshAuthorization();
                resetBackoff();
                set(State.IDLE, "nothing waiting to upload");
                return;
            }
            settle(ctx.uploader().upload(null));
        } catch (AuthRequiredException e) {
            set(State.AUTH_REQUIRED, e.getMessage());
            ctx.outbox().recordFailure(null, e.getMessage());
        } catch (ConfigException e) {
            fail(State.BLOCKED, e.getMessage());
        } catch (NetworkException e) {
            fail(State.OFFLINE, e.getMessage());
        } catch (UploadBusyException e) {
            fail(State.RETRYING, e.getMessage());
        } catch (IOException e) {
            fail(State.RETRYING, e.getMessage());
        }
    }

    private void settle(List<Uploader.Result> results) {
        Uploader.Result worst = null;
        for (Uploader.Result r : results) {
            if (r.uploaded() || r.skipped()) {
                continue;
            }
            if (worst == null || rank(r.failure()) > rank(worst.failure())) {
                worst = r;
            }
        }
        if (worst != null) {
            switch (worst.failure()) {
                case AUTH -> set(State.AUTH_REQUIRED, worst.message());
                case NETWORK -> fail(State.OFFLINE, worst.message());
                case DENIED -> fail(State.BLOCKED, worst.message());
                default -> fail(State.RETRYING, worst.message());
            }
            return;
        }
        if (hasUploadable()) {
            // Only skips remain: nothing will change soon, so look again rarely.
            delay(policy.max());
            set(State.BLOCKED, "some sessions belong to another workspace or account");
            return;
        }
        resetBackoff();
        set(State.IDLE, "everything uploadable is confirmed");
    }

    private static int rank(Uploader.Failure f) {
        return switch (f) {
            case AUTH -> 4;
            case NETWORK -> 3;
            case DENIED -> 2;
            default -> 1;
        };
    }

    /** An upload the employee asked for: runs now, regardless of backoff. */
    public List<Uploader.Result> syncNow(String sessionId) throws ConfigException, IOException {
        uploading.lock();
        try {
            ctx.ensureCurrentSnapshot();
            resetBackoff();
            set(State.SYNCING, "uploading (requested)");
            try {
                List<Uploader.Result> results = ctx.uploader().upload(sessionId);
                settle(results);
                return results;
            } catch (AuthRequiredException e) {
                set(State.AUTH_REQUIRED, e.getMessage());
                ctx.outbox().recordFailure(sessionId, e.getMessage());
                throw e;
            } catch (ConfigException | IOException e) {
                fail(e instanceof NetworkException ? State.OFFLINE
                        : e instanceof ConfigException ? State.BLOCKED : State.RETRYING,
                        e.getMessage());
                throw e;
            }
        } finally {
            uploading.unlock();
        }
    }

    private boolean hasUploadable() {
        return ctx.outbox().pendingLenient().pendings().stream()
                .anyMatch(p -> p.binding().bound() || p.session().employeeId() != null);
    }

    private boolean membershipsStale(AuthState login) {
        Long fetched = ctx.memberships().fetchedAt(login.userId());
        if (fetched == null) {
            return true;
        }
        long age = Math.abs(System.currentTimeMillis() - fetched);
        Duration limit = ctx.memberships().load(login.userId()).isEmpty()
                ? policy.emptyRecheck() : policy.membershipMaxAge();
        return age > limit.toMillis();
    }

    private void fail(State s, String message) {
        failures++;
        // Exponential, capped, with "equal jitter": between half and all of it.
        long ceiling = Math.min(policy.max().toMillis(),
                policy.base().toMillis() << Math.min(failures - 1, 20));
        long wait = s == State.BLOCKED ? policy.max().toMillis()
                : ceiling / 2 + (long) (random.getAsDouble() * (ceiling / 2.0));
        delay(Duration.ofMillis(wait));
        set(s, message);
        ctx.outbox().recordFailure(null, message);
    }

    private void delay(Duration d) {
        delayed = true;
        notBeforeNanos = nanoTime.getAsLong() + d.toNanos();
        retryAtEpochMilli = System.currentTimeMillis() + d.toMillis();
    }

    private void resetBackoff() {
        failures = 0;
        delayed = false;
        retryAtEpochMilli = null;
    }

    private void set(State s, String message) {
        if (s == State.IDLE || s == State.AUTH_REQUIRED || s == State.DISABLED) {
            retryAtEpochMilli = null;
        }
        state = s;
        detail = message;
    }

    public State state() {
        return state;
    }

    /** Consecutive failed attempts. */
    synchronized int failures() {
        return failures;
    }

    /** Milliseconds until the next permitted automatic attempt. */
    long delayRemainingMillis() {
        return delayed ? Math.max(0, (notBeforeNanos - nanoTime.getAsLong()) / 1_000_000) : 0;
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state.name());
        m.put("detail", detail);
        m.put("retryAt", retryAtEpochMilli == null
                ? null : Instant.ofEpochMilli(retryAtEpochMilli).toString());
        return m;
    }

    /** Stops promptly: an in-flight request is interrupted and stays pending. */
    @Override
    public void close() {
        closed = true;
        Thread t;
        synchronized (this) {
            t = thread;
        }
        if (t == null) {
            return;
        }
        t.interrupt();
        try {
            t.join(10_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
