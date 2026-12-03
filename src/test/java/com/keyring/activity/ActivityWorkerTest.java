package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Local logic with a fake clock and fake idle source: consent, gating, no back-fill, honest states. */
class ActivityWorkerTest {
    @TempDir
    Path dir;

    static final class MemStore implements ActivityStore {
        final Map<String, List<String>> windows = new LinkedHashMap<>();
        boolean failWrites;
        long bytes;

        @Override
        public void appendActivityWindow(String sid, String json) throws IOException {
            if (failWrites) {
                throw new IOException("disk full");
            }
            windows.computeIfAbsent(sid, k -> new ArrayList<>()).add(json);
        }

        @Override
        public List<String> activityWindows(String sid) {
            return new ArrayList<>(windows.getOrDefault(sid, List.of()));
        }

        @Override
        public long storageBytes() {
            return bytes;
        }

        @Override
        public void ensureWritable() {
        }

        List<ActivityWindow> records(String sid) throws IOException {
            List<ActivityWindow> out = new ArrayList<>();
            for (String j : activityWindows(sid)) {
                out.add(ActivityWindow.fromJson(j));
            }
            return out;
        }
    }

    static final class FakeIdle implements IdleSource {
        volatile Reading next = Reading.ok(100);
        int reads;

        @Override
        public String name() {
            return "fake-idle";
        }

        @Override
        public Reading read() {
            reads++;
            return next;
        }
    }

    final AtomicLong wall = new AtomicLong();
    SessionStore store;
    AgentService agent;
    ActivitySettings settings;
    MemStore sink;
    FakeIdle idle;
    boolean bound = true;
    ActivityWorker worker;

    @BeforeEach
    void rig() throws Exception {
        wall.set(System.currentTimeMillis() / 60_000 * 60_000 + 60_000 - 1); // just before a minute boundary
        store = new SessionStore(dir);
        agent = new AgentService(store);
        settings = new ActivitySettings(dir);
        sink = new MemStore();
        idle = new FakeIdle();
        worker = new ActivityWorker(store, settings, sink, () -> idle, s -> bound, 300_000, 2_000, 1L << 40,
                wall::get, () -> wall.get() * 1_000_000L);
    }

    void enable() throws IOException {
        settings.enable(Set.of(ActivitySettings.FEATURE_IDLE), wall.get());
    }

    String clockIn() throws Exception {
        return agent.clockIn("W", "emp").sessionId();
    }

    void ticks(int n) {
        for (int i = 0; i < n; i++) {
            wall.addAndGet(2_000);
            worker.cycle();
        }
    }

    @Test
    void nothingIsReadUntilEnabledAndRunning() throws Exception {
        worker.cycle();
        assertEquals(ActivityWorker.State.DISABLED, worker.state());
        String sid = clockIn();
        worker.cycle();
        assertEquals(0, idle.reads, "off: the source is not even read");
        enable();
        worker.cycle();
        assertEquals(ActivityWorker.State.RUNNING, worker.state());
        assertEquals(1, idle.reads);
        assertTrue(sink.windows.isEmpty());
        ticks(3);
        worker.finalizeSession(agent.clockOut());
        assertFalse(sink.records(sid).isEmpty());
    }

    @Test
    void consentForAnotherDisclosureVersionDoesNotCount() throws Exception {
        java.nio.file.Files.writeString(dir.resolve("activity.json"),
                "{\"enabled\":true,\"enabledAt\":1,\"features\":[\"idle\"],\"disclosure\":\"work-activity/0\"}");
        clockIn();
        worker.cycle();
        assertEquals(0, idle.reads);
        assertFalse((Boolean) worker.status().get("enabled"));
        java.nio.file.Files.writeString(dir.resolve("activity.json"), "not json");
        worker.cycle();
        assertEquals(0, idle.reads, "unreadable consent is off");
    }

    @Test
    void breaksAreNotMeasuredAndResumeDoesNotBackfill() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(10);
        agent.startBreak("tea");
        int before = idle.reads;
        ticks(30); // a 60 s break
        assertEquals(before, idle.reads, "no reading during the break");
        assertEquals(ActivityWorker.State.WAITING, worker.state());
        assertTrue(worker.status().get("reason").toString().contains("break"));
        agent.resume();
        worker.cycle();
        ticks(5);
        worker.finalizeSession(agent.clockOut());
        long measured = 0;
        for (ActivityWindow w : sink.records(sid)) {
            measured += w.activeMs() + w.idleMs() + w.unknownMs();
        }
        assertTrue(measured <= 40_000, "about 15 sampled seconds before and after, none from the break: " + measured);
    }

    @Test
    void anInterruptionPausesUntilAcknowledged() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        com.keyring.sync.Recovery.noteIfAbsent(dir, agent.status());
        int before = idle.reads;
        ticks(5);
        assertEquals(before, idle.reads);
        assertTrue(worker.status().get("reason").toString().contains("acknowledge"));
        assertNotNull(sid);
    }

    @Test
    void anUnsupportedSourceIsUnknownTimeNeverIdleAndReported() throws Exception {
        idle.next = IdleSource.Reading.of(IdleSource.State.UNSUPPORTED, "xprintidle is not installed");
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(40);
        worker.finalizeSession(agent.clockOut());
        assertEquals("unsupported", worker.status().get("sourceState"));
        assertEquals("DEGRADED", worker.status().get("state"));
        for (ActivityWindow w : sink.records(sid)) {
            assertEquals(0, w.idleMs());
            assertEquals(0, w.activeMs());
            assertEquals("unsupported", w.sourceState());
            assertNull(w.level());
        }
        assertFalse(sink.records(sid).isEmpty());
    }

    @Test
    void notBoundMeansNotMeasured() throws Exception {
        bound = false;
        clockIn();
        enable();
        worker.cycle();
        assertEquals(0, idle.reads);
        assertTrue(worker.status().get("reason").toString().contains("not authorized"));
    }

    @Test
    void storedWindowsHoldNoContentOnlyNumbersAndStates() throws Exception {
        idle.next = IdleSource.Reading.of(IdleSource.State.FAILED, "CANARY-secret-text-p4ssw0rd");
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(35);
        worker.finalizeSession(agent.clockOut());
        String all = String.join("\n", sink.activityWindows(sid));
        assertFalse(all.contains("CANARY"), "a source's detail text is never stored");
        assertFalse(all.contains("p4ssw0rd"));
        assertFalse(sink.windows.isEmpty());
    }

    @Test
    void aFullStoreDropsNewWindowsAndSaysSo() throws Exception {
        sink.bytes = Long.MAX_VALUE;
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(40);
        worker.finalizeSession(agent.clockOut());
        assertTrue(sink.records(sid).isEmpty());
        assertTrue(((Number) worker.status().get("droppedWindows")).longValue() > 0);
        assertTrue(worker.status().get("error").toString().contains("limit"));
    }

    @Test
    void windowsThatCannotBeSavedAreKeptAndSavedLater() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        sink.failWrites = true;
        ticks(40);
        assertTrue(sink.windows.isEmpty());
        sink.failWrites = false;
        worker.finalizeSession(agent.clockOut());
        assertFalse(sink.records(sid).isEmpty(), "queued windows were stored once storage worked again");
    }

    @Test
    void clockOutWritesTheLastPartialWindowOnceAndLaterCyclesAddNothing() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(5);
        worker.finalizeSession(agent.clockOut());
        int n = sink.records(sid).size();
        assertTrue(n >= 1);
        assertTrue(sink.records(sid).get(n - 1).partial());
        ticks(5);
        assertEquals(n, sink.records(sid).size());
    }
}
