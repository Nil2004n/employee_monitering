package com.keyring.tasks;

import com.keyring.agent.SessionEvent;
import java.util.List;

/**
 * Time spent on one assigned task, derived only from the session's own events: a {@code TASK_START} whose reason is the task id, ended by a
 * {@code TASK_STOP}. Nothing else is stored, so the same events that tell the server a session happened also tell it which task was being worked on.
 * A break or the clock-out also ends the task (the agent writes the stop itself; this reading does not depend on it).
 */
public final class TaskTime {
    public static final String START = "TASK_START";
    public static final String STOP = "TASK_STOP";

    private TaskTime() {}

    /** The task whose timer is running at the end of {@code events}. */
    public record Active(String taskId, long startedAtEpochMilli) {}

    /** The running task timer, or {@code null} when none is. */
    public static Active active(List<SessionEvent> events) {
        Active a = null;
        for (SessionEvent e : events) {
            switch (e.type()) {
                case START -> a = new Active(e.reason(), e.atEpochMilli());
                case STOP, "BREAK_START", "CLOCK_OUT" -> a = null;
                default -> { }
            }
        }
        return a;
    }

    /**
     * Milliseconds on {@code taskId} in these events. A span still running counts up to {@code nowMillis}: this is the on-screen timer only.
     * The server's reading of the same events never counts an unfinished span.
     */
    public static long trackedMillis(List<SessionEvent> events, String taskId, long nowMillis) {
        long total = 0;
        Long since = null;
        for (SessionEvent e : events) {
            switch (e.type()) {
                case START -> {
                    if (since != null) {
                        total += Math.max(0, e.atEpochMilli() - since); // another task started: this span ends here
                        since = null;
                    }
                    if (taskId.equals(e.reason())) {
                        since = e.atEpochMilli();
                    }
                }
                case STOP, "BREAK_START", "CLOCK_OUT" -> {
                    if (since != null) {
                        total += Math.max(0, e.atEpochMilli() - since);
                        since = null;
                    }
                }
                default -> { }
            }
        }
        if (since != null) {
            total += Math.max(0, nowMillis - since);
        }
        return total;
    }
}
