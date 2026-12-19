package com.keyring.agent;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.tasks.TaskTime;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The per-task timer inside the session: one task at a time, only inside a running session, and a break or the clock-out ends it. */
class TaskTimerTest {
    private static final String T1 = UUID.randomUUID().toString();
    private static final String T2 = UUID.randomUUID().toString();

    private static List<String> types(Session s) {
        return s.events().stream().map(SessionEvent::type).toList();
    }

    @Test
    void aTaskStartsInsideARunningSessionAndStopsOnRequest(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        Session on = a.startTask(T1);
        assertEquals(SessionState.RUNNING, on.state(), "starting a task does not change the session state");
        assertEquals(T1, TaskTime.active(on.events()).taskId());
        SessionEvent e = on.events().get(on.events().size() - 1);
        assertEquals("TASK_START", e.type());
        assertEquals(T1, e.reason(), "the event names the task, which is how the server reads it back");
        Session off = a.stopTask();
        assertNull(TaskTime.active(off.events()));
        assertEquals(List.of("CLOCK_IN", "TASK_START", "TASK_STOP"), types(off));
        assertEquals(SessionState.RUNNING, off.state(), "stopping a task keeps the session running");
    }

    @Test
    void whileOneTaskIsOnNoOtherTaskCanStart(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        a.startTask(T1);
        AgentException other = assertThrows(AgentException.class, () -> a.startTask(T2));
        assertTrue(other.getMessage().contains("another task is already on"), other.getMessage());
        assertTrue(other.getMessage().contains(T1), "it names the task that is on");
        AgentException same = assertThrows(AgentException.class, () -> a.startTask(T1));
        assertTrue(same.getMessage().contains("already on"), same.getMessage());
        assertEquals(List.of("CLOCK_IN", "TASK_START"), types(a.status()), "a refused start writes nothing");
        a.stopTask();
        assertEquals(T2, TaskTime.active(a.startTask(T2).events()).taskId(), "after a stop, a different task can start");
    }

    @Test
    void aTaskCannotStartWithoutASessionOrOnABreak(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        assertTrue(assertThrows(AgentException.class, () -> a.startTask(T1)).getMessage().contains("not clocked in"));
        a.clockIn("WS", null);
        a.startBreak("tea");
        assertTrue(assertThrows(AgentException.class, () -> a.startTask(T1)).getMessage().contains("on break"));
        a.resume();
        a.clockOut();
        assertTrue(assertThrows(AgentException.class, () -> a.startTask(T1)).getMessage().contains("not clocked in"));
    }

    @Test
    void stoppingWhenNoTaskIsOnIsRefused(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        assertThrows(AgentException.class, a::stopTask);
        a.clockIn("WS", null);
        assertTrue(assertThrows(AgentException.class, a::stopTask).getMessage().contains("no task is on"));
    }

    @Test
    void aBreakEndsTheTaskAtTheSameInstantAndItDoesNotComeBack(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        a.startTask(T1);
        Session br = a.startBreak("lunch");
        assertEquals(List.of("CLOCK_IN", "TASK_START", "TASK_STOP", "BREAK_START"), types(br));
        int n = br.events().size();
        assertEquals(br.events().get(n - 2).atEpochMilli(), br.events().get(n - 1).atEpochMilli(), "the stop and the break share one instant");
        assertEquals(T1, br.events().get(n - 2).reason());
        Session back = a.resume();
        assertNull(TaskTime.active(back.events()), "resuming does not restart the task: the person starts it again");
    }

    @Test
    void theClockOutEndsTheTaskBeforeClosingTheSession(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        a.startTask(T1);
        Session out = a.clockOut();
        assertEquals(List.of("CLOCK_IN", "TASK_START", "TASK_STOP", "CLOCK_OUT"), types(out));
        assertNull(TaskTime.active(out.events()));
        Session again = a.clockOut();
        assertEquals(types(out), types(again), "a repeated clock-out adds nothing");
    }

    @Test
    void aClockOutWithoutATaskAddsNoStop(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        assertEquals(List.of("CLOCK_IN", "CLOCK_OUT"), types(a.clockOut()));
    }

    @Test
    void aMalformedTaskIdIsRefusedBeforeAnythingIsWritten(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        for (String bad : new String[] {null, "", "not-a-uuid", "../../etc/passwd", T1 + "x"}) {
            assertThrows(AgentException.class, () -> a.startTask(bad), String.valueOf(bad));
        }
        assertEquals(List.of("CLOCK_IN"), types(a.status()));
    }

    @Test
    void theTimerSurvivesARestartBecauseItLivesInTheSessionFile(@TempDir Path dir) throws Exception {
        new AgentService(new SessionStore(dir)).clockIn("WS", null);
        new AgentService(new SessionStore(dir)).startTask(T1);
        Session reloaded = new AgentService(new SessionStore(dir)).status();
        assertEquals(T1, TaskTime.active(reloaded.events()).taskId());
    }

    @Test
    void trackedTimeAddsTheClosedSpansAndCountsARunningOneToNow() {
        List<SessionEvent> ev = List.of(
                new SessionEvent("1", "CLOCK_IN", 0, null),
                new SessionEvent("2", "TASK_START", 1_000, T1), new SessionEvent("3", "TASK_STOP", 4_000, T1),          // 3 s
                new SessionEvent("4", "TASK_START", 10_000, T1), new SessionEvent("5", "BREAK_START", 12_000, "tea"),   // 2 s, ended by the break
                new SessionEvent("6", "TASK_START", 20_000, T2), new SessionEvent("7", "TASK_START", 25_000, T1));      // T2 5 s (T1 starts), T1 still on
        assertEquals(5_000 + 3_000 /* running since 25 s, now 28 s */, TaskTime.trackedMillis(ev, T1, 28_000));
        assertEquals(5_000, TaskTime.trackedMillis(ev, T2, 28_000));
        assertEquals(0, TaskTime.trackedMillis(ev, UUID.randomUUID().toString(), 28_000));
        assertEquals(T1, TaskTime.active(ev).taskId());
    }
}
