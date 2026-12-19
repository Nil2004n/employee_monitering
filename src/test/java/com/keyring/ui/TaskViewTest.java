package com.keyring.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaskViewTest {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    static Map<String, Object> task(String id, String state, boolean startable) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("taskId", id); t.put("title", "Write the report"); t.put("state", state); t.put("startable", startable);
        t.put("workspaceCode", "WS-A"); t.put("workspaceName", "Workspace A"); t.put("deadline", "2026-12-24T10:00:00+00:00"); t.put("priority", "high"); t.put("estimatedHours", "2.50");
        return t;
    }

    @Test
    void statesAndDeadlinesAreWrittenForAPerson() {
        assertEquals("To do", TaskView.stateText("assigned"));
        assertEquals("Changes requested", TaskView.stateText("changes_requested"));
        assertEquals("due Thu 24 Dec 2026, 15:30 IST", TaskView.deadlineText("2026-12-24T10:00:00+00:00", IST, NOW, "assigned"));
        assertEquals("due Thu 24 Dec 2026, 15:30 IST (overdue)", TaskView.deadlineText("2026-12-24T10:00:00+00:00", IST, Instant.parse("2026-12-25T00:00:00Z"), "assigned"));
        assertFalse(TaskView.deadlineText("2026-12-24T10:00:00+00:00", IST, Instant.parse("2026-12-25T00:00:00Z"), "accepted").contains("overdue"), "a finished task is not overdue");
        assertEquals("", TaskView.deadlineText(null, IST, NOW, "assigned"));
        assertEquals("due not-a-date", TaskView.deadlineText("not-a-date", IST, NOW, "assigned"), "an unreadable deadline is shown as it came, never guessed");
    }

    @Test
    void aRowShowsTitleWorkspaceStateDeadlineAndWhetherItIsOn() {
        String row = TaskView.rowText(task("t1", "assigned", true), IST, NOW, true);
        assertEquals("Write the report   ● on now\nWorkspace A · To do · High · 2.5 h · due Thu 24 Dec 2026, 15:30 IST", row);
    }

    @Test
    void elapsedTimeIsHoursMinutesSeconds() {
        assertEquals("0:00:00", TaskView.elapsed(-5));
        assertEquals("1:02:03", TaskView.elapsed(3_723_000));
    }

    @Test
    void theButtonSaysStartStopOrWhyNot() {
        Map<String, Object> t = task("t1", "assigned", true);
        Map<String, Object> idle = Map.of("active", false, "state", "CLOCKED_OUT");
        TaskView.Control c = TaskView.control(t, null, idle, true, false);
        assertTrue(c.enabled() && !c.stop());
        assertTrue(c.hint().contains("clock you in first"), c.hint());
        assertEquals("Start task", c.label());

        Map<String, Object> clockedIn = Map.of("active", true, "state", "RUNNING", "workspace", "WS-A");
        assertTrue(TaskView.control(t, null, clockedIn, true, false).hint().contains("alongside your session"));

        Map<String, Object> on = Map.of("taskId", "t1", "title", "Write the report");
        TaskView.Control stop = TaskView.control(t, on, clockedIn, true, false);
        assertEquals("Stop task", stop.label());
        assertTrue(stop.enabled() && stop.stop());

        TaskView.Control other = TaskView.control(task("t2", "assigned", true), on, clockedIn, true, false);
        assertFalse(other.enabled(), "while one task is on, no other can start");
        assertTrue(other.hint().contains("Another task is on (Write the report)"), other.hint());

        assertFalse(TaskView.control(task("t3", "accepted", false), null, idle, true, false).enabled());
        assertTrue(TaskView.control(task("t3", "submitted", false), null, idle, true, false).hint().contains("waiting for work"));
        assertFalse(TaskView.control(t, null, Map.of("active", true, "state", "ON_BREAK", "workspace", "WS-A"), true, false).enabled());
        assertTrue(TaskView.control(t, null, Map.of("active", true, "state", "RUNNING", "workspace", "WS-B"), true, false).hint().contains("Clock out first"));
        assertFalse(TaskView.control(t, null, idle, false, false).enabled(), "no agent, no start");
        assertFalse(TaskView.control(t, null, idle, true, true).enabled(), "busy: a second click does nothing");
    }

    @Test
    void theDetailHasEverythingAndShowsMarkupAsPlainText() {
        Map<String, Object> review = Map.of("decision", "changes_requested", "feedback", "Please add the <b>totals</b>", "reviewer_email", "boss@example.test");
        Map<String, Object> rev = Map.of("revision", 1, "note", "First try", "links", List.of("https://example.test/doc"), "submitted_at", "2026-12-20T05:00:00+00:00", "review", review);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("title", "Write the report"); d.put("state", "changes_requested"); d.put("deadline", "2026-12-24T10:00:00+00:00"); d.put("timezone", "Asia/Kolkata"); d.put("priority", "urgent"); d.put("estimated_hours", "3.00");
        d.put("author_email", "boss@example.test"); d.put("instructions", "Do <b>this</b> & that"); d.put("revisions", List.of(rev));
        String text = TaskView.detailText(d, ZoneId.of("UTC"), NOW);
        assertTrue(text.contains("Instructions\nDo <b>this</b> & that"), text);
        assertTrue(text.contains("State: Changes requested\nPriority: Urgent\nEstimate: 3 h"), text);
        assertTrue(text.contains("State: Changes requested"));
        assertTrue(text.contains("Due Thu 24 Dec 2026, 15:30 IST"), "the deadline is in the workspace's timezone: " + text);
        assertTrue(text.contains("Assigned by: boss@example.test"));
        assertTrue(text.contains("Revision 1, handed in Sun 20 Dec 2026, 10:30 IST:\nFirst try"), text);
        assertTrue(text.contains("link: https://example.test/doc"));
        assertTrue(text.contains("Review: changes requested by boss@example.test\nFeedback: Please add the <b>totals</b>"), text);
    }

    @Test
    void aTaskWithNothingHandedInSaysSoAndAnUnreviewedRevisionSaysItIsUnreviewed() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("title", "T"); d.put("state", "assigned"); d.put("instructions", "i"); d.put("revisions", List.of());
        String text = TaskView.detailText(d, IST, NOW);
        assertTrue(text.contains("No deadline."));
        assertFalse(text.contains("What has been handed in"));
        d.put("revisions", List.of(Map.of("revision", 1, "note", "n", "links", List.of(), "submitted_at", "2026-12-20T05:00:00+00:00")));
        assertTrue(TaskView.detailText(d, IST, NOW).contains("Not reviewed yet."));
    }

    @Test
    void theTimeLinesAreHonestAboutWhatIsKnown() {
        assertEquals("This session: 0:01:00  (running)\nAll finished sessions on this task: 1:00:00",
                TaskView.timeText(Map.of("trackedMs", 60_000L, "running", true), Map.of("total_ms", 3_600_000L)));
        assertTrue(TaskView.timeText(Map.of("trackedMs", 0L), null).contains("not available"));
        assertTrue(TaskView.timeText(Map.of("trackedMs", 0L), Map.of("total_ms", 0L, "has_open_span", true)).contains("unfinished span is not counted"));
    }

    @Test
    void theTrackedLineSaysWhatItCountsAndWhereAndSince() {
        String t = TaskView.trackedText(Map.of("todayMs", 3_723_000L, "weekMs", 67_450_000L, "zone", "Asia/Kolkata", "since", "2026-12-17"));
        assertEquals("Today 1:02:03 · This week 18:44:10\nOn this computer, in its time zone (Asia/Kolkata), counted since Thu 17 Dec. The server's timesheet is the record.", t);
        assertEquals("—", TaskView.trackedText(null));
        assertTrue(TaskView.trackedText(Map.of("todayMs", 0L, "weekMs", 0L, "zone", "UTC")).startsWith("Today 0:00:00 · This week 0:00:00"));
    }

    @Test
    void theWindowSpeaksInStatusesAndSaysWhenAWorkspaceIsArchived() {
        Map<String, Object> t = task("t1", "assigned", true);
        t.put("status", "in_progress");
        assertTrue(TaskView.rowText(t, IST, NOW, false).contains("Workspace A · In progress · High"), TaskView.rowText(t, IST, NOW, false));
        t.put("workspaceArchived", true);
        assertTrue(TaskView.rowText(t, IST, NOW, false).contains("workspace archived"));
        t.put("startable", false);
        TaskView.Control c = TaskView.control(t, null, Map.of("active", false, "state", "CLOCKED_OUT"), true, false);
        assertFalse(c.enabled());
        assertTrue(c.hint().contains("archived"), c.hint());
        t.put("workspaceArchived", false); t.put("status", "on_hold");
        assertTrue(TaskView.control(t, null, Map.of("active", false), true, false).hint().contains("on hold"), "the hint names the status, not the delivery state");
        assertEquals("In review", TaskView.statusText("in_review"));
        assertEquals("", TaskView.statusText(null));
    }

    @Test
    void theDetailShowsStatusDeliveryAndEveryAssignee() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("title", "Shared"); d.put("state", "changes_requested"); d.put("status", "in_progress"); d.put("instructions", "i"); d.put("revisions", List.of());
        d.put("assignees", List.of(Map.of("id", "1", "email", "a@example.test"), Map.of("id", "2", "email", "b@example.test"))); d.put("workspace_archived", true);
        String text = TaskView.detailText(d, IST, NOW);
        assertTrue(text.contains("Status: In progress\nDelivery: Changes requested"), text);
        assertTrue(text.contains("Assigned to: a@example.test, b@example.test"), text);
        assertTrue(text.contains("This workspace is archived: it is read-only."), text);
        d.remove("status"); d.put("assignees", List.of(Map.of("id", "1", "email", "a@example.test"))); d.remove("workspace_archived");
        String legacy = TaskView.detailText(d, IST, NOW);
        assertTrue(legacy.contains("State: Changes requested") && !legacy.contains("Assigned to:"), legacy);
    }
}
