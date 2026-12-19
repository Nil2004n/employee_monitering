package com.keyring.daemon;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.Membership;
import com.keyring.tasks.TaskBoard;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The task commands of the agent against a fake server and a real session store: the rules, not the window. */
class TaskCommandsTest {
    static final String WA = "28000000-0000-0000-0000-00000000000a", WB = "28000000-0000-0000-0000-00000000000b";
    static final String T1 = "a1000000-0000-0000-0000-000000000001", T2 = "a1000000-0000-0000-0000-000000000002";
    static final String T3 = "a1000000-0000-0000-0000-000000000003", T4 = "a1000000-0000-0000-0000-000000000004", T5 = "a1000000-0000-0000-0000-000000000005";
    static final Membership MA = new Membership("emp-1", "ten-1", WA, "WS-A", "Workspace A", "me@example.test");
    static final Membership MB = new Membership("emp-1", "ten-1", WB, "WS-B", "Workspace B", "me@example.test");

    static final class FakeRemote implements TaskBoard.Remote {
        final Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> details = new LinkedHashMap<>();
        boolean down, timeDown;
        @Override public List<Map<String, Object>> list(String ws, String emp) throws IOException {
            if (down) throw new IOException("network unavailable");
            return rows.getOrDefault(ws, List.of());
        }
        @Override public Map<String, Object> detail(String id) throws IOException {
            if (down) throw new IOException("network unavailable");
            Map<String, Object> d = details.get(id);
            if (d == null) throw new IOException("no access to this task");
            return d;
        }
        @Override public Map<String, Object> time(String id) throws IOException {
            if (down || timeDown) throw new IOException("network unavailable");
            return Map.of("total_ms", 3_600_000L, "has_open_span", false);
        }
    }

    static Map<String, Object> row(String id, String title, String state) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("task_id", id); r.put("title", title); r.put("state", state); r.put("deadline", "2026-12-24T10:00:00Z"); r.put("revision_count", 0);
        return r;
    }

    FakeRemote remote;
    AgentService agent;
    TaskCommands cmds;
    final AtomicInteger woke = new AtomicInteger();
    final List<String> clockInCodes = new ArrayList<>();
    List<Membership> mine;

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        remote = new FakeRemote();
        remote.rows.put(WA, List.of(row(T1, "Write the report", "assigned"), row(T2, "Fix the build", "changes_requested"), row(T3, "Old task", "accepted"), row(T5, "Handed in", "submitted")));
        remote.rows.put(WB, List.of(row(T4, "Other workspace task", "assigned")));
        mine = List.of(MA, MB);
        agent = new AgentService(new SessionStore(dir));
        TaskBoard board = new TaskBoard(remote);
        cmds = new TaskCommands(agent, board, () -> mine, code -> "emp-for-" + code, () -> { woke.incrementAndGet(); });
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> data(Map<String, Object> reply) { return (Map<String, Object>) reply.get("data"); }

    static void assertOk(Map<String, Object> r) { assertEquals(true, r.get("ok"), String.valueOf(r.get("message"))); }

    static void assertRefused(Map<String, Object> r, String contains) {
        assertEquals(false, r.get("ok"), "should have been refused");
        assertTrue(String.valueOf(r.get("message")).contains(contains), String.valueOf(r.get("message")));
    }

    @Test
    void theListHoldsTheTasksOfEveryWorkspaceWithTheirWorkspaceAndWhetherTheyCanBeStarted() throws Exception {
        Map<String, Object> r = cmds.list();
        assertOk(r);
        @SuppressWarnings("unchecked") List<Map<String, Object>> tasks = (List<Map<String, Object>>) data(r).get("tasks");
        assertEquals(5, tasks.size());
        Map<String, Object> first = tasks.get(0);
        assertEquals("Write the report", first.get("title"));
        assertEquals("WS-A", first.get("workspaceCode"));
        assertEquals(true, first.get("startable"));
        assertEquals(false, tasks.get(2).get("startable"), "an accepted task cannot be worked on");
        assertEquals(false, tasks.get(3).get("startable"), "a submitted task cannot be worked on");
        assertEquals("WS-B", tasks.get(4).get("workspaceCode"));
    }

    @Test
    void signedOutThereIsNoListAndASayWhy() throws Exception {
        mine = List.of();
        assertRefused(cmds.list(), "sign in first");
    }

    @Test
    void whenTheServerIsDownTheLastListStaysAndIsMarkedStale() throws Exception {
        cmds.list();
        remote.down = true;
        Map<String, Object> r = cmds.list();
        assertOk(r);
        assertEquals(true, data(r).get("stale"));
        assertEquals(5, ((List<?>) data(r).get("tasks")).size());
        assertTrue(String.valueOf(r.get("message")).contains("last list"), String.valueOf(r.get("message")));
    }

    @Test
    void startingATaskWhileNotClockedInClocksInToTheTasksWorkspaceFirst() throws Exception {
        cmds.list();
        Map<String, Object> r = cmds.start(T1);
        assertOk(r);
        assertTrue(String.valueOf(r.get("message")).startsWith("clocked in and started task: Write the report"), String.valueOf(r.get("message")));
        Session s = agent.status();
        assertEquals("WS-A", s.workspaceCode(), "the session is in the workspace the task belongs to");
        assertEquals("emp-for-WS-A", s.employeeId());
        assertEquals(List.of("CLOCK_IN", "TASK_START"), s.events().stream().map(e -> e.type()).toList());
        assertEquals(T1, s.events().get(1).reason());
        assertEquals(1, woke.get(), "the collectors are woken as for a plain clock-in");
        assertEquals(true, data(r).get("clockedIn"));
        assertEquals(T1, ((Map<?, ?>) data(r).get("active")).get("taskId"));
    }

    @Test
    void startingWhileAlreadyClockedInInThatWorkspaceDoesNotClockInAgain() throws Exception {
        cmds.list();
        agent.clockIn("WS-A", "emp-1");
        Map<String, Object> r = cmds.start(T1);
        assertOk(r);
        assertEquals(false, data(r).get("clockedIn"));
        assertEquals(List.of("CLOCK_IN", "TASK_START"), agent.status().events().stream().map(e -> e.type()).toList());
        assertEquals(0, woke.get());
    }

    @Test
    void whileOneTaskIsOnAnotherCannotStartAndTheRefusalNamesTheOneThatIsOn() throws Exception {
        cmds.list();
        assertOk(cmds.start(T1));
        int events = agent.status().events().size();
        assertRefused(cmds.start(T2), "another task is already on (Write the report)");
        assertRefused(cmds.start(T1), "already on");
        assertEquals(events, agent.status().events().size(), "a refused start writes nothing");
        assertOk(cmds.stop());
        assertOk(cmds.start(T2));
        assertEquals(T2, ((Map<?, ?>) data(cmds.list()).get("active")).get("taskId"));
    }

    @Test
    void aTaskOfAnotherWorkspaceCannotStartInsideThisSession() throws Exception {
        cmds.list();
        assertOk(cmds.start(T1)); // clocked in to WS-A
        assertOk(cmds.stop());
        assertRefused(cmds.start(T4), "clocked in to workspace WS-A");
        assertEquals("WS-A", agent.status().workspaceCode());
    }

    @Test
    void startIsRefusedOnABreakForAnAcceptedOrSubmittedTaskAndForAnUnknownOne() throws Exception {
        cmds.list();
        agent.clockIn("WS-A", "emp-1");
        agent.startBreak("tea");
        assertRefused(cmds.start(T1), "on a break");
        agent.resume();
        assertRefused(cmds.start(T3), "accepted");
        assertRefused(cmds.start(T5), "submitted");
        assertRefused(cmds.start("a1000000-0000-0000-0000-0000000000ff"), "not in your list");
        assertRefused(cmds.start("not-a-uuid"), "not a task id");
        assertRefused(cmds.start(null), "not a task id");
        assertEquals(List.of("CLOCK_IN", "BREAK_START", "RESUME"), agent.status().events().stream().map(e -> e.type()).toList(), "no task event was written by any refused start");
    }

    @Test
    void aTaskNotInTheListCanStillStartWhenTheServerSaysItIsMine() throws Exception {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("is_assignee", true); d.put("workspace_id", WA); d.put("title", "Late arrival"); d.put("state", "assigned"); d.put("revision_count", 0);
        remote.details.put("a1000000-0000-0000-0000-0000000000aa", d);
        assertOk(cmds.start("a1000000-0000-0000-0000-0000000000aa"));
        Map<String, Object> notMine = new LinkedHashMap<>(d);
        notMine.put("is_assignee", false);
        remote.details.put("a1000000-0000-0000-0000-0000000000bb", notMine);
        assertOk(cmds.stop());
        assertRefused(cmds.start("a1000000-0000-0000-0000-0000000000bb"), "not in your list");
    }

    @Test
    void stopReportsTheTimeAndStopWithNothingOnIsRefused() throws Exception {
        cmds.list();
        assertRefused(cmds.stop(), "no task is on");
        assertOk(cmds.start(T1));
        Map<String, Object> r = cmds.stop();
        assertOk(r);
        assertEquals(T1, data(r).get("taskId"));
        assertNull(data(r).get("active"));
        assertTrue(String.valueOf(r.get("message")).contains("Write the report"));
    }

    @Test
    void theDetailCarriesTheTaskTheServersTimeAndThisSessionsTimeAndSurvivesTheTimeFunctionBeingAbsent() throws Exception {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("is_assignee", true); d.put("workspace_id", WA); d.put("title", "Write the report"); d.put("state", "assigned"); d.put("instructions", "Do <b>this</b> & that");
        remote.details.put(T1, d);
        cmds.list();
        assertOk(cmds.start(T1));
        Map<String, Object> r = cmds.detail(T1);
        assertOk(r);
        assertEquals("Do <b>this</b> & that", ((Map<?, ?>) data(r).get("task")).get("instructions"), "text is passed through untouched; the window shows it as text");
        assertNotNull(data(r).get("serverTime"));
        Map<?, ?> mineNow = (Map<?, ?>) data(r).get("thisSession");
        assertEquals(true, mineNow.get("running"));
        assertEquals(true, data(r).get("startable"));
        remote.timeDown = true;
        assertNull(data(cmds.detail(T1)).get("serverTime"), "the task still opens when the time function is not available");
        remote.down = true;
        assertRefused(cmds.detail(T1), "could not load the task");
        assertRefused(cmds.detail("nope"), "not a task id");
    }

    @Test
    void aBreakStopsTheTaskAndTheStatusLineShowsNoActiveTask() throws Exception {
        cmds.list();
        assertOk(cmds.start(T1));
        assertNotNull(cmds.activeTask(agent.status()));
        agent.startBreak("lunch");
        assertNull(cmds.activeTask(agent.status()));
        Map<String, Object> active = null;
        agent.resume();
        assertOk(cmds.start(T1));
        active = cmds.activeTask(agent.status());
        assertEquals("Write the report", active.get("title"));
    }

    @Test
    void aTaskThatIsOnHoldInReviewOrCompletedCannotBeStartedAndAnArchivedWorkspaceExplainsItself() throws Exception {
        remote.rows.put(WA, List.of(withStatus(row(T1, "On hold task", "assigned"), "on_hold", false), withStatus(row(T2, "Reviewing", "assigned"), "in_review", false),
                withStatus(row(T3, "Done early", "assigned"), "completed", false), withStatus(row(T4, "Archived one", "assigned"), "todo", true), withStatus(row(T5, "Open one", "changes_requested"), "in_progress", false)));
        cmds.list();
        assertRefused(cmds.start(T1), "on hold");
        assertRefused(cmds.start(T2), "in review");
        assertRefused(cmds.start(T3), "completed");
        assertRefused(cmds.start(T4), "archived");
        assertEquals(1, agent.status().events().size() + (agent.status().isActive() ? 0 : 1), "nothing was written by any refused start (and nobody was clocked in)");
        assertOk(cmds.start(T5));
    }

    @Test
    void aTaskStartedFromItsDetailCarriesItsStatusAndArchivedFlagFromTheServer() throws Exception {
        remote.rows.put(WA, List.of());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("is_assignee", true); d.put("workspace_id", WA); d.put("title", "From detail"); d.put("state", "assigned"); d.put("status", "on_hold"); d.put("revision_count", 0);
        d.put("assignees", List.of(Map.of("id", "e", "email", "x@example.test")));
        remote.details.put("a1000000-0000-0000-0000-0000000000cc", d);
        assertRefused(cmds.start("a1000000-0000-0000-0000-0000000000cc"), "on hold");
        d.put("status", "todo"); d.put("workspace_archived", true);
        assertRefused(cmds.start("a1000000-0000-0000-0000-0000000000cc"), "archived");
        d.put("workspace_archived", false);
        assertOk(cmds.start("a1000000-0000-0000-0000-0000000000cc"));
    }

    static Map<String, Object> withStatus(Map<String, Object> r, String status, boolean archived) {
        r.put("status", status); r.put("workspace_archived", archived);
        r.put("assignees", List.of(Map.of("id", "emp-1", "email", "me@example.test"), Map.of("id", "emp-2", "email", "other@example.test")));
        return r;
    }
}
