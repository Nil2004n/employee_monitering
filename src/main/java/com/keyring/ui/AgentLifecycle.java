package com.keyring.ui;

import com.keyring.daemon.AgentClient;
import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * What the window's Clock in and Clock out buttons do with the background agent, kept free of JavaFX so it can be tested with fakes.
 *
 * <ul>
 *   <li><b>Clock in</b> starts the agent first if it is not running, waits until it answers, then clocks in.</li>
 *   <li><b>Clock out</b> clocks out, then waits (bounded) for that session's evidence to upload, then stops the agent. It never stops the agent
 *       while a signed-in upload is still in progress within the wait; nothing is ever deleted by stopping: whatever has not uploaded stays on disk and
 *       uploads the next time the agent runs.</li>
 * </ul>
 */
public final class AgentLifecycle {
    /** The agent as the window sees it (the real one is {@link AgentClient} plus the launcher). */
    public interface Control {
        boolean isRunning();

        /** Starts the agent detached and returns once it answers; throws if it does not start. */
        void start() throws IOException;

        AgentClient.Reply call(String command, Map<String, ?> args, Duration timeout) throws IOException;
    }

    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** What a button press ended up doing, in words for the window. */
    public record Outcome(boolean ok, String message, boolean agentStopped) {}

    static final Duration QUICK = Duration.ofSeconds(10);
    static final long POLL_MS = 1_000;
    static final long STOP_WAIT_MS = 15_000;

    private final Control control;
    private final Sleeper sleeper;
    private final LongSupplier clockMs;

    public AgentLifecycle(Control control) {
        this(control, Thread::sleep, System::currentTimeMillis);
    }

    AgentLifecycle(Control control, Sleeper sleeper, LongSupplier clockMs) {
        this.control = control;
        this.sleeper = sleeper;
        this.clockMs = clockMs;
    }

    /** Starts the agent if needed, then clocks in. If the agent cannot be started, nothing is clocked in. */
    public Outcome clockIn(String workspace) {
        try {
            if (!control.isRunning()) {
                control.start();
            }
            AgentClient.Reply r = control.call("clock-in", Collections.singletonMap("workspace", workspace), QUICK);
            return new Outcome(r.ok(), (r.ok() ? "" : "Error: ") + r.message(), false);
        } catch (IOException | RuntimeException e) {
            return new Outcome(false, "Error: could not start or reach the agent (" + e.getMessage() + "). Nothing was clocked in.", false);
        }
    }

    /**
     * Clocks out, lets the upload finish for up to {@code maxWait}, then stops the agent.
     *
     * @param progress told what is being waited for (shown in the window); may be called from this thread only
     */
    public Outcome clockOut(Duration maxWait, Consumer<String> progress) {
        AgentClient.Reply out;
        try {
            out = control.call("clock-out", Map.of(), QUICK);
        } catch (IOException e) {
            return new Outcome(false, "Error: " + e.getMessage(), false);
        }
        if (!out.ok()) {
            return new Outcome(false, "Error: " + out.message(), false);   // not clocked out: the agent keeps running
        }
        String finished = out.message();
        String note;
        try {
            note = waitForUpload(maxWait, progress);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(true, finished + " The agent was left running (interrupted while waiting for the upload).", false);
        }
        progress.accept("Stopping the agent ...");
        boolean stopped = stopAgent();
        return new Outcome(true, finished + " " + note + (stopped
                ? " The agent has stopped; clock in starts it again."
                : " The agent did not stop; run keyring agent stop if you want it off."), stopped);
    }

    /** The words about uploads. Waits only while a signed-in upload is plausible and still going; never longer than {@code maxWait}. */
    private String waitForUpload(Duration maxWait, Consumer<String> progress) throws InterruptedException {
        long deadline = clockMs.getAsLong() + maxWait.toMillis();
        while (true) {
            Map<String, Object> s = status();
            if (s == null) {
                return "The agent could not report its upload state.";
            }
            if (!(s.get("pendingSessions") instanceof Number)) {
                return "The agent could not report its upload state, so nothing is claimed about uploads.";
            }
            int pending = ((Number) s.get("pendingSessions")).intValue();
            boolean signedIn = Boolean.TRUE.equals(s.get("signedIn"));
            String upload = String.valueOf(s.get("uploadState"));
            if (pending == 0) {
                return "Everything has been uploaded.";
            }
            if (!signedIn) {
                return pending + " session(s) are kept on this computer (not signed in, so nothing uploads); sign in to upload them.";
            }
            if (upload.startsWith("failed")) {
                return pending + " session(s) did not upload (" + s.get("lastFailure") + "); they stay on this computer and are retried next time the agent runs.";
            }
            if (clockMs.getAsLong() >= deadline) {
                return pending + " session(s) are still uploading after " + maxWait.toSeconds() + " s; they stay on this computer and finish next time the agent runs.";
            }
            progress.accept("Uploading " + pending + " session(s) ...");
            sleeper.sleep(POLL_MS);
        }
    }

    private Map<String, Object> status() {
        try {
            AgentClient.Reply r = control.call("status", Map.of(), QUICK);
            return r.ok() ? r.data() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private boolean stopAgent() {
        try {
            control.call("shutdown", Map.of(), QUICK);
        } catch (IOException e) {
            // it may already be gone; the check below decides
        }
        long deadline = clockMs.getAsLong() + STOP_WAIT_MS;
        try {
            while (control.isRunning()) {
                if (clockMs.getAsLong() >= deadline) {
                    return false;
                }
                sleeper.sleep(200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }
}
