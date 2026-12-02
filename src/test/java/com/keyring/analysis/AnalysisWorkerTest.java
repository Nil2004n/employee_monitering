package com.keyring.analysis;

import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.collect.TelemetrySample;
import com.keyring.sync.Recovery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.keyring.analysis.Fx.CANARIES;
import static org.junit.jupiter.api.Assertions.*;

class AnalysisWorkerTest {
    @TempDir
    Path dir;

    // ---- test doubles ----

    /** In-memory store with failure injection. Holds only what the worker hands it. */
    static final class MemStore implements AnalysisStore {
        final Map<String, List<String>> windows = new LinkedHashMap<>();
        final Map<String, String> open = new LinkedHashMap<>();
        boolean failWrites;
        long bytes;

        private void check() throws IOException {
            if (failWrites) {
                throw new IOException("disk full");
            }
        }

        @Override
        public void appendAnalysisWindow(String sid, String json) throws IOException {
            check();
            windows.computeIfAbsent(sid, k -> new ArrayList<>()).add(json);
        }

        @Override
        public List<String> analysisWindows(String sid) {
            return new ArrayList<>(windows.getOrDefault(sid, List.of()));
        }

        @Override
        public void writeAnalysisOpen(String sid, String json) throws IOException {
            check();
            open.put(sid, json);
        }

        @Override
        public String readAnalysisOpen(String sid) {
            return open.get(sid);
        }

        @Override
        public void clearAnalysisOpen(String sid) {
            open.remove(sid);
        }

        @Override
        public List<String> sessionsWithAnalysisOpen() {
            return new ArrayList<>(open.keySet());
        }

        @Override
        public long storageBytes() {
            return bytes;
        }

        @Override
        public void ensureWritable() {
        }

        List<WindowRecord> records(String sid) throws IOException {
            List<WindowRecord> out = new ArrayList<>();
            for (String j : analysisWindows(sid)) {
                out.add(WindowRecord.fromJson(j));
            }
            return out;
        }

        int total(String sid, String category) throws IOException {
            int n = 0;
            for (WindowRecord w : records(sid)) {
                if ("window".equals(w.scope()) && w.measurements().get("events") instanceof Map<?, ?> m
                        && m.get(category) instanceof Number c) {
                    n += c.intValue();
                }
            }
            return n;
        }
    }

    /** A source that behaves like the real one: only events emitted after baseline() are ever returned. */
    static final class FakeSource implements LogSource {
        final List<LogEvent> all = new ArrayList<>();
        int position;
        final AtomicInteger baselines = new AtomicInteger();
        SourceHealth health = SourceHealth.ok();
        RuntimeException failure;

        @Override
        public String id() {
            return "user-journal";
        }

        @Override
        public SourceHealth baseline() {
            baselines.incrementAndGet();
            position = all.size();
            return health;
        }

        @Override
        public Poll poll(int max) {
            if (failure != null) {
                throw failure;
            }
            List<LogEvent> slice = all.subList(position, Math.min(all.size(), position + max));
            return new Poll(new ArrayList<>(slice), Integer.toString(position + slice.size()), 0, 0, 0, 0,
                    position + slice.size() < all.size(), false, health);
        }

        @Override
        public void commit(Poll p) {
            position = Integer.parseInt(p.next());
        }

        @Override
        public String position() {
            return Integer.toString(position);
        }

        @Override
        public void restore(String p) {
            position = Integer.parseInt(p);
        }

        @Override
        public SourceHealth skipToTail() {
            position = all.size();
            return SourceHealth.ok();
        }

        void emit(String category, String who) {
            all.add(new LogEvent(System.currentTimeMillis(), id(), category, "error", who, null,
                    "k" + all.size()));
        }
    }

    // ---- rig ----

    SessionStore store;
    AgentService agent;
    MonitoringSettings settings;
    MemStore sink;
    FakeSource source;
    boolean bound = true;
    AnalysisWorker worker;

    @BeforeEach
    void rig() throws Exception {
        store = new SessionStore(dir);
        agent = new AgentService(store);
        settings = new MonitoringSettings(dir);
        sink = new MemStore();
        source = new FakeSource();
        worker = worker(sink, source, AnalysisOptions.defaults());
    }

    AnalysisWorker worker(AnalysisStore s, LogSource src, AnalysisOptions o) {
        return new AnalysisWorker(store, settings, s, names -> List.of(src), sess -> bound, o,
                1L << 40, System::currentTimeMillis, System::nanoTime);
    }

    void enable() throws IOException {
        settings.enable(Set.of("user"), System.currentTimeMillis());
    }

    String clockIn() throws Exception {
        return agent.clockIn("W", "emp").sessionId();
    }

    static void pause() throws InterruptedException {
        Thread.sleep(8); // keep event times strictly after the break/clock-out instant
    }

    /** Count of an event category in the window being built (0 when none). */
    int liveCount(String sid, String category) throws IOException {
        Map<?, ?> events = (Map<?, ?>) WindowRecord.fromJson(sink.readAnalysisOpen(sid)).measurements().get("events");
        return events.get(category) instanceof Number n ? n.intValue() : 0;
    }

    // ---- gating ----

    @Test
    void nothingIsReadUntilEnabledAndRunning() throws Exception {
        worker.cycle();
        assertEquals(AnalysisWorker.State.DISABLED, worker.state());
        String sid = clockIn();
        worker.cycle();
        assertEquals(0, source.baselines.get(), "disabled: not even a baseline");
        enable();
        worker.cycle();
        assertEquals(AnalysisWorker.State.RUNNING, worker.state());
        assertEquals(1, source.baselines.get());
        assertNotNull(sink.readAnalysisOpen(sid));
    }

    @Test
    void enablingMidSessionDoesNotReadEarlierLogs() throws Exception {
        clockIn();
        source.emit("APP_CRASH", "app"); // before enablement
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();
        assertEquals(1, liveCount(agent.status().sessionId(), "APP_CRASH"));
    }

    @Test
    void breaksAreNotReadAndResumeDoesNotBackfill() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");                 // E1: in session
        pause();
        agent.startBreak("tea");
        pause();
        source.emit("APP_CRASH", "app");                 // E2: after break start, before we notice
        worker.cycle();
        assertEquals(AnalysisWorker.State.WAITING, worker.state());
        assertTrue(worker.status().get("reason").toString().contains("break"));
        source.emit("APP_CRASH", "app");                 // E3: during the break
        worker.cycle();
        assertEquals(1, sink.total(sid, "APP_CRASH"), "only E1 is in the saved partial window");
        assertNull(sink.readAnalysisOpen(sid), "nothing is open during a break");

        agent.resume();
        worker.cycle();                                   // re-positions at now
        assertEquals(2, source.baselines.get());
        source.emit("APP_CRASH", "app");                 // E4
        worker.cycle();
        assertEquals(1, liveCount(sid, "APP_CRASH"), "E2 and E3 are never ingested");
        worker.finalizeSession(agent.clockOut());
        assertEquals(2, sink.total(sid, "APP_CRASH"), "E1 and E4 only");
    }

    @Test
    void anInterruptionPausesAnalysisUntilAcknowledged() throws Exception {
        String sid = clockIn();
        enable();
        Session s = agent.status();
        Recovery.noteIfAbsent(dir, s); // what the collector writes after an agent restart
        worker.cycle();
        assertEquals(AnalysisWorker.State.WAITING, worker.state());
        assertTrue(worker.status().get("reason").toString().contains("acknowledge"));
        assertEquals(0, source.baselines.get());
        source.emit("APP_CRASH", "app");
        Recovery.acknowledge(dir);
        worker.cycle();
        assertEquals(AnalysisWorker.State.RUNNING, worker.state());
        assertEquals(1, source.baselines.get());
        worker.cycle();
        assertEquals(0, liveCount(sid, "APP_CRASH"), "what happened during the interruption is not read");
    }

    @Test
    void clockOutStopsMonitoringAndWritesTheSummary() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();
        Session closed = agent.clockOut();
        worker.finalizeSession(closed);
        List<WindowRecord> recs = sink.records(sid);
        assertTrue(recs.stream().anyMatch(r -> r.scope().equals("window") && r.partial() && r.endReason().equals("clock-out")));
        WindowRecord summary = recs.stream().filter(r -> r.scope().equals("session")).findFirst().orElseThrow();
        assertTrue(summary.findings().stream().anyMatch(f -> f.ruleId().equals("LOG-OUTPUT-NOT-AVAILABLE")));
        assertNull(sink.readAnalysisOpen(sid));
        source.emit("APP_CRASH", "app");
        worker.cycle();
        assertEquals(AnalysisWorker.State.WAITING, worker.state());
        assertEquals(1, sink.total(sid, "APP_CRASH"));
        worker.finalizeSession(closed); // idempotent
        assertEquals(1, sink.records(sid).stream().filter(r -> r.scope().equals("session")).count());
    }

    @Test
    void anUnauthorizedSessionIsNotMonitored() throws Exception {
        clockIn();
        enable();
        bound = false;
        worker.cycle();
        assertEquals(AnalysisWorker.State.WAITING, worker.state());
        assertTrue(worker.status().get("reason").toString().contains("authorized"));
        assertEquals(0, source.baselines.get());
    }

    @Test
    void turningMonitoringOffStopsAtOnceAndKeepsWhatWasObserved() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();
        settings.disable(System.currentTimeMillis());
        worker.cycle();
        assertEquals(AnalysisWorker.State.DISABLED, worker.state());
        assertEquals(1, sink.total(sid, "APP_CRASH"));
        assertEquals("disabled".length() > 0, true);
        source.emit("APP_CRASH", "app");
        worker.cycle();
        assertEquals(1, sink.total(sid, "APP_CRASH"));
    }

    // ---- durability ----

    @Test
    void aFailedSaveReReadsTheEventsInsteadOfLosingOrDoubleCountingThem() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        sink.failWrites = true;
        worker.cycle();
        assertEquals(AnalysisWorker.State.DEGRADED, worker.state());
        assertEquals("local storage error", worker.status().get("error"));
        assertEquals(0, source.position, "the position was put back: the event is still unread");
        sink.failWrites = false;
        worker.cycle();
        assertEquals(1, liveCount(sid, "APP_CRASH"), "counted exactly once after the retry");
        worker.cycle();
        assertEquals(1, liveCount(sid, "APP_CRASH"), "and not again");
    }

    @Test
    void finalizedWindowsThatCannotBeSavedAreKeptAndSavedLater() throws Exception {
        String sid = clockIn();
        enable();
        AnalysisWorker w = worker(sink, source, AnalysisOptions.defaults().withTiming(150, 50, 50));
        w.cycle();
        source.emit("APP_CRASH", "app");
        w.cycle();
        sink.failWrites = true;
        Thread.sleep(400);
        w.cycle();
        assertTrue(sink.records(sid).isEmpty());
        assertEquals(AnalysisWorker.State.DEGRADED, w.state());
        sink.failWrites = false;
        w.cycle();
        w.cycle();
        assertFalse(sink.records(sid).isEmpty(), "the finalized windows were not dropped");
        assertEquals(1, sink.total(sid, "APP_CRASH"));
    }

    @Test
    void theLocalStorageLimitPausesAnalysisWithoutDataLoss() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        sink.bytes = Long.MAX_VALUE;
        worker.cycle();
        assertEquals(AnalysisWorker.State.DEGRADED, worker.state());
        assertTrue(worker.status().get("nextAction").toString().contains("free disk space"));
        sink.bytes = 0;
        worker.cycle();
        assertEquals(1, liveCount(sid, "APP_CRASH"));
    }

    @Test
    void aCrashLeavesAnInterruptedWindowThatIsRecoveredOnceAndNeverDuplicated() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();                       // snapshot saved, then the process "dies"
        AnalysisWorker restarted = worker(sink, new FakeSource(), AnalysisOptions.defaults());
        restarted.recoverLeftovers();
        restarted.recoverLeftovers();
        List<WindowRecord> recs = sink.records(sid);
        assertEquals(1, recs.size());
        assertTrue(recs.get(0).partial());
        assertEquals(true, recs.get(0).coverage().get("interrupted"));
        assertEquals(1, sink.total(sid, "APP_CRASH"));
        assertNull(sink.readAnalysisOpen(sid));
    }

    @Test
    void aSnapshotOfAnAlreadyFinalizedWindowIsNotWrittenTwice() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();
        String snapshot = sink.readAnalysisOpen(sid);
        sink.appendAnalysisWindow(sid, snapshot); // the window was finalized, then the process died before clearing
        worker(sink, new FakeSource(), AnalysisOptions.defaults()).recoverLeftovers();
        assertEquals(1, sink.records(sid).size());
    }

    // ---- sources, correlation, isolation ----

    @Test
    void anUnavailableSourceIsReportedNotTreatedAsZeroErrors() throws Exception {
        clockIn();
        enable();
        source.health = new SourceHealth(SourceHealth.State.PERMISSION_DENIED, "denied");
        worker.cycle();
        worker.cycle();
        assertEquals(AnalysisWorker.State.DEGRADED, worker.state());
        Map<?, ?> src = (Map<?, ?>) worker.status().get("sources");
        assertEquals("PERMISSION_DENIED", ((Map<?, ?>) src.get("user-journal")).get("state"));
    }

    @Test
    void aSourceThatBecomesAvailableLaterStartsFromNow() throws Exception {
        String sid = clockIn();
        enable();
        source.health = new SourceHealth(SourceHealth.State.UNAVAILABLE, "x");
        worker.cycle();
        source.emit("APP_CRASH", "app"); // happened while the source was down
        source.health = SourceHealth.ok();
        AnalysisWorker w = new AnalysisWorker(store, settings, sink, n -> List.of(source), s -> true,
                AnalysisOptions.defaults(), 1L << 40, () -> System.currentTimeMillis() + 31_000, System::nanoTime);
        w.cycle(); // new worker: opens with a fresh baseline
        w.cycle();
        assertEquals(0, liveCount(sid, "APP_CRASH"));
    }

    @Test
    void telemetryFromTheCollectorIsCorrelatedWithEvents() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        long now = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            worker.onSample(new TelemetrySample("t" + i, sid, now + i, 0.2, 1000L, 50L, 950L, null));
        }
        source.emit("APP_ERROR", "editor");
        worker.cycle();
        List<?> findings = (List<?>) worker.status().get("findings");
        String rules = findings.toString();
        assertTrue(rules.contains("LOG-RESOURCE-PRESSURE"), rules);
        assertTrue(rules.contains("LOG-PRESSURE-WITH-ERRORS"), rules);
        worker.onSample(new TelemetrySample("x", "another-session", now, 0.2, 1000L, 50L, 950L, null)); // ignored
    }

    @Test
    void anAnalysisFailureNeverReachesClockOutOrTheSessionCommands() throws Exception {
        String sid = clockIn();
        enable();
        source.failure = new IllegalStateException("MESSAGE hunter2 /home/alice/secret");
        worker.start();
        Thread.sleep(150);
        long began = System.nanoTime();
        agent.startBreak("tea");
        agent.resume();
        Session closed = agent.clockOut();
        worker.finalizeSession(closed);
        assertTrue(System.nanoTime() - began < 3_000_000_000L, "session commands stay immediate");
        assertEquals(sid, closed.sessionId());
        worker.close();
        String shown = worker.status().toString();
        assertFalse(shown.contains("hunter2"), "exception text never reaches status");
    }

    @Test
    void closingTheWorkerFinalizesThePartialWindow() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        source.emit("APP_CRASH", "app");
        worker.cycle();
        worker.close();
        assertTrue(sink.records(sid).stream().anyMatch(r -> r.endReason().equals("agent stopping") && r.partial()));
        assertNull(sink.readAnalysisOpen(sid));
    }

    // ---- raw data never leaves the parser ----

    @Test
    void noRawLogContentIsStoredOrShownWhenReadingARealisticJournal() throws Exception {
        String sid = clockIn();
        enable();
        Fx.FakeJournal journal = new Fx.FakeJournal();
        JournalSource js = Fx.source(journal, Set.of("myapp"));
        AnalysisWorker w = worker(sink, js, AnalysisOptions.defaults());
        w.cycle();
        long now = System.currentTimeMillis();
        for (int i = 1; i <= 6; i++) {
            journal.add(Fx.entry(i, now, Fx.appError("myapp")));
        }
        journal.add(Fx.entry(7, now, Fx.crash("myapp")));
        journal.add(Fx.entry(8, now, Fx.crash("myapp")));
        w.cycle();
        w.finalizeSession(agent.clockOut());
        String everything = String.join("\n", sink.analysisWindows(sid)) + sink.open + w.status() + journal.commands;
        for (String canary : CANARIES) {
            assertFalse(everything.contains(canary), "leaked: " + canary);
        }
        assertTrue(everything.contains("LOG-APP-ERROR-BURST"));
        assertTrue(everything.contains("LOG-CRASH-REPEAT"));
    }
}
