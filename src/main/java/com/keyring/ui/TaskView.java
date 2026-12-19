package com.keyring.ui;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the Tasks panel says, as plain text and plain rules, with no JavaFX in it so it can be tested. Everything shown here is task text written by
 * someone else: it is only ever put into labels and read-only text areas (never rendered as markup), exactly as the portal shows it.
 */
final class TaskView {
    private TaskView() {}

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm z", Locale.ENGLISH);

    static String stateText(Object state) {
        return switch (String.valueOf(state)) {
            case "assigned" -> "To do";
            case "changes_requested" -> "Changes requested";
            case "submitted" -> "Handed in, waiting for review";
            case "accepted" -> "Accepted";
            default -> String.valueOf(state);
        };
    }

    /** The board column's name. Empty for a server that sends no status. */
    static String statusText(Object status) {
        return switch (String.valueOf(status)) {
            case "todo" -> "To do";
            case "in_progress" -> "In progress";
            case "in_review" -> "In review";
            case "on_hold" -> "On hold";
            case "completed" -> "Completed";
            case "null" -> "";
            default -> String.valueOf(status);
        };
    }

    /** The status when the server has statuses, else the delivery state: what the person should read as "where this task stands". */
    static String standing(Map<?, ?> task, Object status) {
        return status != null ? statusText(status) : stateText(task.get("state"));
    }

    /** The deadline as the person reads it ("Thu 24 Dec 2026, 15:30 IST"), with "overdue" when it has passed on a task still open. Empty when there is none. */
    static String deadlineText(Object iso, ZoneId zone, Instant now, Object state) {
        if (iso == null) {
            return "";
        }
        try {
            Instant at = OffsetDateTime.parse(String.valueOf(iso)).toInstant();
            boolean open = "assigned".equals(state) || "changes_requested".equals(state);
            return "due " + WHEN.format(at.atZone(zone)) + (open && at.isBefore(now) ? " (overdue)" : "");
        } catch (DateTimeParseException e) {
            return "due " + iso;
        }
    }

    static String priorityText(Object priority) {
        return switch (String.valueOf(priority)) {
            case "urgent" -> "Urgent";
            case "high" -> "High";
            case "medium" -> "Medium";
            case "low" -> "Low";
            default -> priority == null ? "" : String.valueOf(priority);
        };
    }

    /** "2.5 h" for an estimate; empty when there is none. Trailing zeros of the stored two-decimal number are dropped. */
    static String estimateText(Object hours) {
        if (hours == null || String.valueOf(hours).isBlank()) {
            return "";
        }
        try {
            return new java.math.BigDecimal(String.valueOf(hours)).stripTrailingZeros().toPlainString() + " h";
        } catch (NumberFormatException e) {
            return String.valueOf(hours) + " h";
        }
    }

    /** One list row: the title, then workspace, state, priority, estimate and deadline. */
    static String rowText(Map<String, Object> task, ZoneId zone, Instant now, boolean running) {
        StringBuilder sb = new StringBuilder(String.valueOf(task.get("title")));
        if (running) {
            sb.append("   ● on now");
        }
        sb.append('\n').append(task.get("workspaceName")).append(" · ").append(standing(task, task.get("status")));
        if (Boolean.TRUE.equals(task.get("workspaceArchived"))) {
            sb.append(" · workspace archived");
        }
        if (task.get("priority") != null) {
            sb.append(" · ").append(priorityText(task.get("priority")));
        }
        if (!estimateText(task.get("estimatedHours")).isEmpty()) {
            sb.append(" · ").append(estimateText(task.get("estimatedHours")));
        }
        String due = deadlineText(task.get("deadline"), zone, now, task.get("state"));
        if (!due.isEmpty()) {
            sb.append(" · ").append(due);
        }
        return sb.toString();
    }

    /** h:mm:ss. */
    static String elapsed(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    /** What the Start / Stop button of one task shows, and whether it can be pressed. {@code hint} says why not. */
    record Control(String label, boolean enabled, String hint, boolean stop) {}

    /**
     * @param task    the task's row from the list
     * @param active  the status reply's {@code activeTask} (null when no task is on)
     * @param status  the status reply (session state and workspace)
     */
    static Control control(Map<String, Object> task, Map<?, ?> active, Map<String, Object> status, boolean agentUp, boolean busy) {
        String id = String.valueOf(task.get("taskId"));
        if (active != null && id.equals(String.valueOf(active.get("taskId")))) {
            return new Control("Stop task", agentUp && !busy, agentUp ? "" : "The agent is not running.", true);
        }
        if (!agentUp) {
            return new Control("Start task", false, "The agent is not running.", false);
        }
        if (active != null) {
            Object title = active.get("title");
            return new Control("Start task", false, "Another task is on" + (title == null ? "" : " (" + title + ")") + ". Stop it first; only one task can be on at a time.", false);
        }
        if (Boolean.TRUE.equals(task.get("workspaceArchived"))) {
            return new Control("Start task", false, "This workspace is archived: it is read-only, so no time can be recorded on its tasks.", false);
        }
        if (!Boolean.TRUE.equals(task.get("startable"))) {
            return new Control("Start task", false, "This task is \"" + standing(task, task.get("status")).toLowerCase(Locale.ENGLISH) + "\": time can only be recorded on a task that is waiting for work (To do or In progress).", false);
        }
        if ("ON_BREAK".equals(status.get("state"))) {
            return new Control("Start task", false, "You are on a break. Resume first.", false);
        }
        boolean in = Boolean.TRUE.equals(status.get("active"));
        if (in && status.get("workspace") != null && !String.valueOf(status.get("workspace")).equals(String.valueOf(task.get("workspaceCode")))) {
            return new Control("Start task", false, "You are clocked in to " + status.get("workspace") + ", but this task is in " + task.get("workspaceCode") + ". Clock out first.", false);
        }
        return new Control("Start task", !busy, in ? "Starts the timer for this task alongside your session." : "You are not clocked in: this will clock you in first.", false);
    }

    /** The task in full, as text: instructions, then every revision with its review and feedback. */
    static String detailText(Map<?, ?> task, ZoneId fallbackZone, Instant now) {
        ZoneId zone = zoneOf(task.get("timezone"), fallbackZone);
        StringBuilder sb = new StringBuilder();
        sb.append(task.get("title")).append("\n\n");
        if (task.get("status") != null) {
            sb.append("Status: ").append(statusText(task.get("status"))).append("\nDelivery: ").append(stateText(task.get("state")));
        } else {
            sb.append("State: ").append(stateText(task.get("state")));
        }
        if (task.get("priority") != null) {
            sb.append("\nPriority: ").append(priorityText(task.get("priority")));
        }
        sb.append(estimateText(task.get("estimated_hours")).isEmpty() ? "\nNo estimate." : "\nEstimate: " + estimateText(task.get("estimated_hours")));
        String due = deadlineText(task.get("deadline"), zone, now, task.get("state"));
        sb.append(due.isEmpty() ? "\nNo deadline." : "\n" + capitalise(due));
        if (task.get("assignees") instanceof List<?> who && who.size() > 1) {
            sb.append("\nAssigned to: ").append(String.join(", ", com.keyring.tasks.TaskBoard.emails(who)));
        }
        if (task.get("author_email") != null) {
            sb.append("\nAssigned by: ").append(task.get("author_email"));
        }
        if (Boolean.TRUE.equals(task.get("workspace_archived"))) {
            sb.append("\nThis workspace is archived: it is read-only.");
        }
        sb.append("\n\nInstructions\n").append(task.get("instructions"));
        List<?> revisions = task.get("revisions") instanceof List<?> l ? l : List.of();
        if (!revisions.isEmpty()) {
            sb.append("\n\nWhat has been handed in");
        }
        for (Object r : revisions) {
            if (!(r instanceof Map<?, ?> rev)) {
                continue;
            }
            sb.append("\n\nRevision ").append(rev.get("revision")).append(", handed in ").append(whenText(rev.get("submitted_at"), zone)).append(":\n").append(rev.get("note"));
            if (rev.get("links") instanceof List<?> links) {
                for (Object link : links) {
                    sb.append("\n  link: ").append(link);
                }
            }
            if (rev.get("review") instanceof Map<?, ?> rv) {
                sb.append("\nReview: ").append("accepted".equals(rv.get("decision")) ? "accepted" : "changes requested")
                        .append(rv.get("reviewer_email") == null ? "" : " by " + rv.get("reviewer_email"));
                if (rv.get("feedback") != null) {
                    sb.append("\nFeedback: ").append(rv.get("feedback"));
                }
            } else {
                sb.append("\nNot reviewed yet.");
            }
        }
        return sb.toString();
    }

    /** The time lines of the detail view: this session's running total, and what the server has already read. */
    static String timeText(Map<?, ?> thisSession, Map<?, ?> serverTime) {
        long mine = thisSession != null && thisSession.get("trackedMs") instanceof Number n ? n.longValue() : 0;
        StringBuilder sb = new StringBuilder("This session: ").append(elapsed(mine));
        if (thisSession != null && Boolean.TRUE.equals(thisSession.get("running"))) {
            sb.append("  (running)");
        }
        if (serverTime == null) {
            sb.append("\nAll sessions: not available (offline, or the server cannot report it yet).");
        } else {
            long total = serverTime.get("total_ms") instanceof Number n ? n.longValue() : 0;
            sb.append("\nAll finished sessions on this task: ").append(elapsed(total));
            if (Boolean.TRUE.equals(serverTime.get("has_open_span"))) {
                sb.append("  (an unfinished span is not counted)");
            }
        }
        return sb.toString();
    }

    /** "Today" and "this week" (Monday to Sunday) tracked on this computer, with the zone they are counted in and the first day the figures cover. */
    static String trackedText(Map<?, ?> tracked) {
        if (tracked == null) {
            return "—";
        }
        long today = tracked.get("todayMs") instanceof Number n ? n.longValue() : 0;
        long week = tracked.get("weekMs") instanceof Number n ? n.longValue() : 0;
        String since = "";
        if (tracked.get("since") != null) {
            try {
                since = ", counted since " + java.time.LocalDate.parse(String.valueOf(tracked.get("since"))).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH));
            } catch (DateTimeParseException e) {
                since = "";
            }
        }
        return "Today " + elapsed(today) + " · This week " + elapsed(week)
                + "\nOn this computer, in its time zone (" + tracked.get("zone") + ")" + since + ". The server's timesheet is the record.";
    }

    private static String whenText(Object iso, ZoneId zone) {
        try {
            return WHEN.format(OffsetDateTime.parse(String.valueOf(iso)).toInstant().atZone(zone));
        } catch (DateTimeParseException e) {
            return String.valueOf(iso);
        }
    }

    private static ZoneId zoneOf(Object name, ZoneId fallback) {
        try {
            return name == null ? fallback : ZoneId.of(String.valueOf(name));
        } catch (java.time.DateTimeException e) {
            return fallback;
        }
    }

    private static String capitalise(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
