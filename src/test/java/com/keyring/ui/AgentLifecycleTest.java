package com.keyring.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.daemon.AgentClient;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** The window's Clock in / Clock out behaviour with a fake agent and a fake clock: no JavaFX, no sleeping, no real agent. */
class AgentLifecycleTest {
    static final class FakeAgent implements AgentLifecycle.Control {
        boolean running;
        boolean startFails;
        boolean ignoresShutdown;            // keeps answering after "shutdown"
        final List<String> calls = new ArrayList<>();
        Function<String, AgentClient.Reply> replies = c -> new AgentClient.Reply(true, 0, c + " ok", Map.of());
        final List<Map<String, Object>> statuses = new ArrayList<>();   // consumed one per status call; the last repeats
        int statusCalls;

        @Override public boolean isRunning() { return running; }

        @Override public void start() throws IOException {
            calls.add("start");
            if (startFails) throw new IOException("the agent did not start; see agent.log");
            running = true;
        }

        @Override public AgentClient.Reply call(String command, Map<String, ?> args, Duration t) {
            calls.add(command);
            if (command.equals("status")) {
                Map<String, Object> s = statuses.get(Math.min(statusCalls++, statuses.size() - 1));
                return new AgentClient.Reply(true, 0, "status", s);
            }
            if (command.equals("shutdown") && !ignoresShutdown) running = false;
            return replies.apply(command);
        }
    }

    static Map<String, Object> status(int pending, boolean signedIn, String upload) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pendingSessions", pending);
        m.put("signedIn", signedIn);
        m.put("uploadState", upload);
        m.put("lastFailure", "at now: no network");
        return m;
    }

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final AgentLifecycle.Sleeper fakeSleep = ms -> now.addAndGet(ms);

    private AgentLifecycle life(FakeAgent a) {
        return new AgentLifecycle(a, fakeSleep, now::get);
    }

    @Test
    void clockInStartsTheAgentFirstWhenItIsNotRunning() {
        FakeAgent a = new FakeAgent();
        AgentLifecycle.Outcome o = life(a).clockIn("WS-1");
        assertTrue(o.ok(), o.message());
        assertEquals(List.of("start", "clock-in"), a.calls, "start, then clock in");
    }

    @Test
    void clockInDoesNotRestartARunningAgent() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        assertTrue(life(a).clockIn("WS-1").ok());
        assertEquals(List.of("clock-in"), a.calls);
    }

    @Test
    void ifTheAgentCannotBeStartedNothingIsClockedIn() {
        FakeAgent a = new FakeAgent();
        a.startFails = true;
        AgentLifecycle.Outcome o = life(a).clockIn("WS-1");
        assertFalse(o.ok());
        assertTrue(o.message().contains("Nothing was clocked in"), o.message());
        assertEquals(List.of("start"), a.calls, "no clock-in was sent");
    }

    @Test
    void clockOutWaitsForTheUploadThenStopsTheAgent() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.statuses.add(status(1, true, "idle (nothing confirmed yet)"));
        a.statuses.add(status(1, true, "in-progress"));
        a.statuses.add(status(0, true, "ok (last run clean)"));
        List<String> progress = new ArrayList<>();
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), progress::add);
        assertTrue(o.ok());
        assertTrue(o.agentStopped());
        assertEquals(List.of("clock-out", "status", "status", "status", "shutdown"), a.calls.subList(0, 5));
        assertTrue(o.message().contains("Everything has been uploaded"), o.message());
        assertTrue(progress.stream().anyMatch(p -> p.startsWith("Uploading 1 session")), progress.toString());
        assertFalse(a.running);
    }

    @Test
    void notSignedInDoesNotWaitAndSaysTheSessionStaysLocal() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.statuses.add(status(1, false, "idle (nothing confirmed yet)"));
        long before = now.get();
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), p -> { });
        assertTrue(o.agentStopped());
        assertEquals(before, now.get(), "no waiting when nothing can upload");
        assertTrue(o.message().contains("kept on this computer"), o.message());
    }

    @Test
    void aFailedUploadStopsTheAgentAtOnceAndNamesTheFailure() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.statuses.add(status(1, true, "failed"));
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), p -> { });
        assertTrue(o.agentStopped());
        assertTrue(o.message().contains("did not upload"), o.message());
        assertTrue(o.message().contains("no network"), o.message());
    }

    @Test
    void aStuckUploadIsWaitedForOnlyUpToTheLimitThenTheAgentStopsWithNothingDeleted() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.statuses.add(status(1, true, "in-progress"));        // never finishes
        long start = now.get();
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(20), p -> { });
        assertTrue(o.agentStopped());
        long waited = now.get() - start;
        assertTrue(waited >= 20_000 && waited < 25_000, "waited about 20 s, not forever: " + waited);
        assertTrue(o.message().contains("still uploading"), o.message());
        assertTrue(o.message().contains("stay on this computer"), o.message());
        assertEquals("clock-out", a.calls.get(0));
        assertFalse(a.calls.contains("upload"), "stopping never deletes or force-uploads anything");
    }

    @Test
    void ifClockOutIsRefusedTheAgentKeepsRunning() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.replies = c -> new AgentClient.Reply(false, 2, "not clocked in", Map.of());
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), p -> { });
        assertFalse(o.ok());
        assertFalse(o.agentStopped());
        assertEquals(List.of("clock-out"), a.calls, "no shutdown after a refused clock-out");
        assertTrue(a.running);
    }

    @Test
    void anAgentThatDoesNotStopIsReportedNotClaimedStopped() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.ignoresShutdown = true;
        a.statuses.add(status(0, true, "ok"));
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), p -> { });
        assertTrue(o.ok());
        assertFalse(o.agentStopped());
        assertTrue(o.message().contains("did not stop"), o.message());
    }

    @Test
    void ifTheAgentCannotReportItsUploadStateItIsStillStoppedAndTheMessageIsHonest() {
        FakeAgent a = new FakeAgent();
        a.running = true;
        a.statuses.add(new LinkedHashMap<>());   // no pending count: treated as nothing pending
        AgentLifecycle.Outcome o = life(a).clockOut(Duration.ofSeconds(60), p -> { });
        assertTrue(o.agentStopped());
        assertTrue(o.message().contains("could not report its upload state"), o.message());
        assertFalse(o.message().contains("Everything has been uploaded"), "never claims uploads it cannot see: " + o.message());
    }
}
