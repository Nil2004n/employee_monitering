package com.keyring.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.keyring.tasks.TaskTime;

/**
 * Sole owner of session state. Both the JavaFX UI and the CLI drive
 * sessions exclusively through this class; neither keeps its own copy.
 *
 * <p>Every mutation runs inside {@link SessionStore#withLock} as a
 * load-modify-save transaction on the user-private session file, so:
 * <ul>
 *   <li>concurrent UI/CLI invocations cannot create duplicate sessions;</li>
 *   <li>closing the UI or CLI never ends a session (state persists);</li>
 *   <li>no network control API exists.</li>
 * </ul>
 *
 * <p>Clock-out stops new collection locally without waiting for uploads
 * (upload queue arrives in Milestone C/D; for Milestone A there is no
 * uploader, so clock-out is immediately complete locally).
 */
public final class AgentService {
    /** Authorizes a workspace code (membership check). Default allows everything. */
    public interface WorkspacePolicy {
        void check(String workspaceCode) throws AgentException;
    }

    /** Notified after a session is stamped closed. Failures never fail clock-out. */
    public interface ClosureListener {
        void closed(Session done) throws IOException;
    }

    private final SessionStore store;
    private final WorkspacePolicy policy;
    private final ClosureListener onClose;
    private volatile Session current;

    public AgentService(SessionStore store) throws IOException {
        this(store, ws -> {}, done -> {});
    }

    public AgentService(SessionStore store, WorkspacePolicy policy, ClosureListener onClose)
            throws IOException {
        this.store = store;
        this.policy = policy;
        this.onClose = onClose;
        Session initial;
        try {
            initial = loadOrIdle();
        } catch (IOException unreadable) {
            initial = Session.idle(); // every operation re-reads and reports it
        }
        this.current = initial;
    }

    /** Appends an informational event to the open session (state is unchanged). */
    public synchronized Session noteEvent(String sessionId, String type, String reason)
            throws AgentException, IOException {
        try {
            return store.withLock(() -> {
                try {
                    Session s = loadOrIdle();
                    if (!s.isActive() || !s.sessionId().equals(sessionId)) {
                        throw new IllegalStateException("session is no longer open");
                    }
                    Session noted = new Session(s.sessionId(), s.workspaceCode(),
                            s.employeeId(), s.clockInEpochMilli(), null, s.state(),
                            s.breakReason(), s.breakStartEpochMilli(), withEvent(s,
                            new SessionEvent(UUID.randomUUID().toString(), type,
                                    notBefore(s, System.currentTimeMillis()), reason)));
                    store.save(noted);
                    current = noted;
                    return noted;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } catch (IllegalStateException e) {
            throw new AgentException(e.getMessage());
        }
    }

    /** Event times never go backwards, even if the device clock does. */
    private static long notBefore(Session s, long now) {
        List<SessionEvent> events = s.events();
        long floor = events.isEmpty() ? s.clockInEpochMilli()
                : events.get(events.size() - 1).atEpochMilli();
        return Math.max(now, floor);
    }

    private static String clockNote(long now, long used) {
        return used == now ? null : "device clock moved backwards by "
                + (used - now) / 1000 + "s; time held at the previous event";
    }

    public SessionStore store() { return store; }

    private TrackedLedger ledger;

    private synchronized TrackedLedger ledger() {
        if (ledger == null) {
            ledger = new TrackedLedger(store.dir().resolve("tracked-days.json"));
        }
        return ledger;
    }

    /** Today's and this week's tracked time on this computer (see {@link TrackedLedger}). */
    public synchronized TrackedLedger.Summary tracked(long nowMillis, java.time.ZoneId zone) throws IOException {
        return ledger().summary(status(), nowMillis, zone);
    }

    private Session loadOrIdle() throws IOException {
        // An active session surviving a restart is NORMAL in this design
        // (closing the UI/CLI never ends a session). We reload it as-is and
        // never invent a stop time; crash-vs-background distinction (reboot
        // reconciliation) belongs to Phase 2.
        Session s = store.load();
        return s == null ? Session.idle() : s;
    }

    /** Reloads from disk (sees changes made by the other frontend). */
    public synchronized Session status() throws IOException {
        current = loadOrIdle();
        return current;
    }

    public synchronized Session clockIn(String workspaceCode, String employeeId)
            throws AgentException, IOException {
        String ws = workspaceCode == null ? "" : workspaceCode.trim();
        if (ws.isEmpty()) {
            throw new AgentException("workspace is required (e.g. --workspace TEST-WS)");
        }
        policy.check(ws);
        try {
            return store.withLock(() -> {
                try {
                    Session s = loadOrIdle();
                    if (s.isActive()) {
                        throw new IllegalStateException("already clocked in: session "
                                + s.sessionId() + " (" + s.state() + ") since "
                                + Instant.ofEpochMilli(s.clockInEpochMilli()));
                    }
                    // Never overwrite a closed session that is not yet queued for upload.
                    if (!"none".equals(s.sessionId())) {
                        try {
                            onClose.closed(s);
                        } catch (Exception e) {
                            throw new IllegalStateException("cannot preserve the previous "
                                    + "session for upload (" + e.getMessage() + "); free disk "
                                    + "space or fix permissions, then retry");
                        }
                    }
                    long now = System.currentTimeMillis();
                    String sid = UUID.randomUUID().toString();
                    Session created = new Session(sid, ws,
                            employeeId, now, null,
                            SessionState.RUNNING, null, null,
                            // Only this session's own CLOCK_IN. The previous session's events belong to
                            // that session (and to its queued snapshot) and are never carried over.
                            List.of(new SessionEvent(UUID.randomUUID().toString(),
                                    "CLOCK_IN", now, null)));
                    try {
                        store.save(created);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    current = created;
                    return created;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw (IOException) e.getCause();
        } catch (IllegalStateException e) {
            throw new AgentException(e.getMessage());
        }
    }

    public synchronized Session startBreak(String reason) throws AgentException, IOException {
        String r = reason == null ? "" : reason.trim();
        if (r.isEmpty()) {
            throw new AgentException("break reason is required (-m \"reason\")");
        }
        try {
            return store.withLock(() -> {
                try {
                    Session s = loadOrIdle();
                    if (s.state() != SessionState.RUNNING) {
                        throw new IllegalStateException(
                                "cannot start break while " + describe(s));
                    }
                    long at = notBefore(s, System.currentTimeMillis()); // one instant for the state and its event
                    Session nb = new Session(s.sessionId(), s.workspaceCode(),
                            s.employeeId(), s.clockInEpochMilli(), null,
                            SessionState.ON_BREAK, r, at,
                            withEvent(withTaskStopped(s, at), new SessionEvent(UUID.randomUUID().toString(),
                                    "BREAK_START", at, r)));
                    try {
                        store.save(nb);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    current = nb;
                    return nb;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw (IOException) e.getCause();
        } catch (IllegalStateException e) {
            throw new AgentException(e.getMessage());
        }
    }

    public synchronized Session resume() throws AgentException, IOException {
        try {
            return store.withLock(() -> {
                try {
                    Session s = loadOrIdle();
                    if (s.state() != SessionState.ON_BREAK) {
                        throw new IllegalStateException(
                                "cannot resume while " + describe(s));
                    }
                    Session nr = new Session(s.sessionId(), s.workspaceCode(),
                            s.employeeId(), s.clockInEpochMilli(), null,
                            SessionState.RUNNING, null, null,
                            withEvent(s, new SessionEvent(UUID.randomUUID().toString(),
                                    "RESUME", notBefore(s, System.currentTimeMillis()), null)));
                    try {
                        store.save(nr);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    current = nr;
                    return nr;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw (IOException) e.getCause();
        } catch (IllegalStateException e) {
            throw new AgentException(e.getMessage());
        }
    }

    /**
     * Idempotent clock-out: the first call stamps the end time exactly once;
     * repeats return the same record without duplicating it. Local closure
     * never waits for (and never fails because of) uploads.
     */
    public synchronized Session clockOut() throws AgentException, IOException {
        Session done;
        try {
            done = store.withLock(() -> {
                try {
                    Session s = loadOrIdle();
                    if (s.state() == SessionState.CLOCKED_OUT) {
                        current = s; // no duplicate end record
                        return s;
                    }
                    long wall = System.currentTimeMillis();
                    long now = notBefore(s, wall);
                    Session closed = new Session(s.sessionId(), s.workspaceCode(),
                            s.employeeId(), s.clockInEpochMilli(),
                            now, SessionState.CLOCKED_OUT,
                            null, null,
                            withEvent(withTaskStopped(s, now), new SessionEvent(UUID.randomUUID().toString(),
                                    "CLOCK_OUT", now, clockNote(wall, now))));
                    try {
                        store.save(closed);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    current = closed;
                    return closed;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw (IOException) e.getCause();
        }
        try {
            ledger().record(done, java.time.ZoneId.systemDefault(), System.currentTimeMillis()); // a convenience figure: never allowed to fail a clock-out
        } catch (Exception ignored) {
            // the next clock-out rewrites the file; the session itself is already safely closed
        }
        notifyClosed(done);
        return done;
    }

    /**
     * Starts the timer of one assigned task inside the open session. Only one task can be on at a time: while one is running, no other can start
     * (stop it first). A task cannot be started on a break or with no session; the event is stamped with the session's own task id so the server reads it back.
     */
    public synchronized Session startTask(String taskId) throws AgentException, IOException {
        String id = canonicalTaskId(taskId);
        return change(s -> {
            if (s.state() == SessionState.CLOCKED_OUT) {
                throw new IllegalStateException("cannot start a task: not clocked in");
            }
            if (s.state() == SessionState.ON_BREAK) {
                throw new IllegalStateException("cannot start a task while on break: resume first");
            }
            TaskTime.Active on = TaskTime.active(s.events());
            if (on != null) {
                throw new IllegalStateException(on.taskId().equals(id)
                        ? "this task is already on"
                        : "another task is already on (" + on.taskId() + "): stop it before starting a different one");
            }
            long at = notBefore(s, System.currentTimeMillis());
            return withEvents(s, new SessionEvent(UUID.randomUUID().toString(), TaskTime.START, at, id));
        });
    }

    /** Stops the running task timer; the session itself keeps running. */
    public synchronized Session stopTask() throws AgentException, IOException {
        return change(s -> {
            TaskTime.Active on = s.state() == SessionState.CLOCKED_OUT ? null : TaskTime.active(s.events());
            if (on == null) {
                throw new IllegalStateException("no task is on");
            }
            long at = notBefore(s, System.currentTimeMillis());
            return withEvents(s, new SessionEvent(UUID.randomUUID().toString(), TaskTime.STOP, at, on.taskId()));
        });
    }

    /** One change to the open session under the store lock; an IllegalStateException from {@code f} becomes the message of an AgentException. */
    private Session change(java.util.function.UnaryOperator<Session> f) throws AgentException, IOException {
        try {
            return store.withLock(() -> {
                try {
                    Session next = f.apply(loadOrIdle());
                    store.save(next);
                    current = next;
                    return next;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } catch (IllegalStateException e) {
            throw new AgentException(e.getMessage());
        }
    }

    private static Session withEvents(Session s, SessionEvent extra) {
        return new Session(s.sessionId(), s.workspaceCode(), s.employeeId(), s.clockInEpochMilli(), null,
                s.state(), s.breakReason(), s.breakStartEpochMilli(), withEvent(s, extra));
    }

    /** {@code s}, plus a TASK_STOP at {@code at} when a task timer is running (a break or the clock-out ends it). */
    private static Session withTaskStopped(Session s, long at) {
        TaskTime.Active on = TaskTime.active(s.events());
        return on == null ? s : withEvents(s, new SessionEvent(UUID.randomUUID().toString(), TaskTime.STOP, at, on.taskId()));
    }

    private static String canonicalTaskId(String taskId) throws AgentException {
        try {
            return UUID.fromString(taskId == null ? "" : taskId.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw new AgentException("not a task id: " + taskId);
        }
    }

    private void notifyClosed(Session done) {
        try {
            onClose.closed(done);
        } catch (Exception ignored) {
            // Local closure already persisted; outbox retry regenerates the snapshot.
        }
    }

    private static List<SessionEvent> withEvent(Session s, SessionEvent e) {
        List<SessionEvent> out = new ArrayList<>(s.events());
        out.add(e);
        return out;
    }

    private static String describe(Session s) {
        if (s.state() == SessionState.CLOCKED_OUT) {
            return "clocked out (no active session)";
        }
        return s.state().name().toLowerCase() + " (session " + s.sessionId() + ")";
    }
}
