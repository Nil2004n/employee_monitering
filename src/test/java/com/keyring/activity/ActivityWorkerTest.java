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

    static final class FakeApp implements AppSource {
        volatile Reading next = Reading.ok("firefox");
        int reads;

        @Override
        public String name() {
            return "fake-xprop";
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
    ActivitySettings appSettings;
    FakeApp app;
    MemStore sink;
    FakeIdle idle;
    boolean bound = true;
    ActivityWorker worker;

    @BeforeEach
    void rig() throws Exception {
        // The fake worker clock must stay AHEAD of the real clock the session uses for clock-in/out, whatever the second of the minute: a few real
        // milliseconds crossing a minute boundary mid-test (this once failed CI at 06:59:59.7-07:00:00.2) must never overtake it. Ten minutes ahead,
        // aligned to just before a minute boundary.
        wall.set((System.currentTimeMillis() / 60_000 + 10) * 60_000 - 1);
        store = new SessionStore(dir);
        agent = new AgentService(store);
        settings = ActivitySettings.idle(dir);
        appSettings = ActivitySettings.apps(dir, "named", Set.of());
        sink = new MemStore();
        idle = new FakeIdle();
        app = new FakeApp();
        worker = new ActivityWorker(store, settings, appSettings, sink, () -> idle, () -> app, "named", Set.of(),
                s -> bound, 300_000, 2_000, 1L << 40, wall::get, () -> wall.get() * 1_000_000L);
    }

    void enable() throws IOException {
        settings.enable(wall.get());
    }

    void enableApps() throws IOException {
        appSettings.enable(wall.get());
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
            measured += w.belowThresholdMs() + w.idleMs() + w.unknownMs();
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
            assertEquals(0, w.belowThresholdMs());
            assertEquals("unsupported", w.sourceState());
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

    @Test
    void appAndIdleConsentAreIndependent() throws Exception {
        String sid = clockIn();
        enableApps(); // apps only
        worker.cycle();
        assertEquals(0, idle.reads, "idle monitoring is off: its source is not read");
        assertEquals(1, app.reads);
        ticks(35);
        worker.finalizeSession(agent.clockOut());
        for (ActivityWindow w : sink.records(sid)) {
            assertEquals(false, w.idleEnabled());
            assertEquals("off", w.sourceState());
            assertEquals(0, w.belowThresholdMs() + w.idleMs() + w.unknownMs());
            assertTrue(w.apps().containsKey("firefox"));
        }
        assertFalse(sink.records(sid).isEmpty());
    }

    @Test
    void enablingTheSecondFeatureMidSessionStartsANewIntervalWithoutBackfill() throws Exception {
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(10);
        enableApps();
        worker.cycle();
        ticks(10);
        worker.finalizeSession(agent.clockOut());
        List<ActivityWindow> ws = sink.records(sid);
        long firstIntervalApps = 0, secondIntervalApps = 0;
        for (ActivityWindow w : ws) {
            long a = w.apps().values().stream().mapToLong(v -> v[0] + v[1] + v[2]).sum();
            if (w.appsEnabled()) {
                secondIntervalApps += a;
            } else {
                firstIntervalApps += a;
            }
        }
        assertEquals(0, firstIntervalApps, "no application time before app consent");
        assertTrue(secondIntervalApps > 0);
        assertTrue(ws.stream().anyMatch(w -> "monitoring settings changed".equals(w.endReason())));
    }

    @Test
    void appsAreNotReadOnABreakOrBeforeConsent() throws Exception {
        clockIn();
        worker.cycle();
        assertEquals(0, app.reads, "no consent: not read");
        enableApps();
        worker.cycle();
        ticks(3);
        agent.startBreak("tea");
        int before = app.reads;
        ticks(10);
        assertEquals(before, app.reads);
    }

    @Test
    void anUnsupportedAppSourceIsReportedAndNeverGuessed() throws Exception {
        app.next = AppSource.Reading.of(IdleSource.State.UNSUPPORTED, "no wm");
        String sid = clockIn();
        enable();
        enableApps();
        worker.cycle();
        ticks(35);
        worker.finalizeSession(agent.clockOut());
        assertEquals("unsupported", worker.status().get("appSourceState"));
        assertTrue(worker.status().get("reason").toString().contains("application source"));
        for (ActivityWindow w : sink.records(sid)) {
            assertTrue(w.apps().isEmpty());
            assertEquals("unsupported", w.appSourceState());
            assertTrue(w.belowThresholdMs() > 0 || w.partial());
        }
    }

    @Test
    void anAllowListMapsUnlistedApplicationsToOtherBeforeAnythingIsStored() throws Exception {
        worker = new ActivityWorker(store, settings, appSettings, sink, () -> idle, () -> app, "allowlist", Set.of("code"),
                s -> bound, 300_000, 2_000, 1L << 40, wall::get, () -> wall.get() * 1_000_000L);
        app.next = AppSource.Reading.ok("banking-app");
        String sid = clockIn();
        enableApps();
        worker.cycle();
        ticks(35);
        worker.finalizeSession(agent.clockOut());
        String all = String.join("\n", sink.activityWindows(sid));
        assertFalse(all.contains("banking"), "an unlisted application name never reaches storage");
        assertTrue(all.contains("OTHER"));
        assertEquals("OTHER", worker.status().get("currentApp"));
    }

    // ---- F2: browser domains ----

    AtomicLong mono = new AtomicLong();
    DomainTracker tracker;
    ActivitySettings domainSettings;

    void domainRig(String mode, Set<String> approved) {
        tracker = new DomainTracker(() -> wall.get());
        domainSettings = ActivitySettings.domains(dir, mode, approved);
        worker = new ActivityWorker(store, settings, appSettings, domainSettings, tracker, Set.of("chromium"), mode, approved,
                sink, () -> idle, () -> app, "named", Set.of(), s -> bound, 300_000, 2_000, 1L << 40,
                wall::get, () -> wall.get() * 1_000_000L);
    }

    long domainTotal(List<ActivityWindow> ws) {
        return ws.stream().flatMap(w -> w.domains().values().stream()).mapToLong(v -> v[0] + v[1] + v[2]).sum();
    }

    @Test
    void aDomainRefinesBrowserAppTimeAndNeverAddsTime() throws Exception {
        domainRig("named", Set.of());
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        enableApps();
        domainSettings.enable(1);
        worker.cycle();
        tracker.accept(true, "example.com", "ok");
        ticks(3);
        for (int i = 0; i < 12; i++) {
            tracker.accept(true, "example.com", "ok"); // heartbeats keep it fresh
            ticks(1);
        }
        worker.finalizeSession(agent.clockOut());
        List<ActivityWindow> ws = sink.records(sid);
        assertTrue(domainTotal(ws) > 0);
        long chromium = ws.stream().mapToLong(w -> w.apps().getOrDefault("chromium", new long[3])[0]
                + w.apps().getOrDefault("chromium", new long[3])[1] + w.apps().getOrDefault("chromium", new long[3])[2]).sum();
        assertTrue(domainTotal(ws) <= chromium, "domain time is a refinement of browser app time");
        assertEquals("example.com", worker.status().get("currentDomain"));
    }

    @Test
    void domainsAreUnavailableWhenTheExtensionIsMissingOrStaleAndAppTrackingContinues() throws Exception {
        domainRig("named", Set.of());
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        enableApps();
        domainSettings.enable(1);
        worker.cycle();
        ticks(35);                                  // 70 s without any report (a whole window closes)
        tracker.accept(true, "example.com", "ok");
        ticks(2);
        ticks(12);                                   // 24 s of silence: stale
        worker.finalizeSession(agent.clockOut());
        List<ActivityWindow> ws = sink.records(sid);
        assertEquals("unavailable", worker.status().get("currentDomain"));
        assertTrue(ws.stream().mapToLong(ActivityWindow::domainUnavailableMsOrZero).sum() > 10_000,
                ws.stream().map(ActivityWindow::toJson).toList().toString());
        assertTrue(ws.stream().anyMatch(w -> w.apps().containsKey("chromium")), "application tracking continued");
        assertTrue(domainTotal(ws) <= 6_000, "only the short fresh stretch was attributed");
    }

    @Test
    void anUnfocusedBrowserPrivateTabsAndNonBrowserForegroundGiveNoDomain() throws Exception {
        domainRig("named", Set.of());
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        enableApps();
        domainSettings.enable(1);
        worker.cycle();
        for (String[] c : new String[][] {{"false", "example.com", "browser-not-focused"}, {"true", null, "private"},
                {"true", null, "non-web"}}) {
            tracker.accept(Boolean.parseBoolean(c[0]), c[1], c[2]);
            ticks(2);
            assertEquals("unavailable", worker.status().get("currentDomain"), c[2]);
        }
        app.next = AppSource.Reading.ok("editor");   // a non-browser is foreground: domain is not applicable
        tracker.accept(true, "example.com", "ok");
        ticks(2);
        assertEquals("not a browser", worker.status().get("currentDomain"));
        worker.finalizeSession(agent.clockOut());
        assertEquals(0, domainTotal(sink.records(sid)));
    }

    @Test
    void domainsStopAtBreakAndClockOutAndWhenConsentIsWithdrawn() throws Exception {
        domainRig("named", Set.of());
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        enableApps();
        domainSettings.enable(1);
        worker.cycle();
        tracker.accept(true, "example.com", "ok");
        ticks(3);
        agent.startBreak("tea");
        tracker.accept(true, "example.com", "ok");
        ticks(5);
        assertNull(worker.status().get("currentDomain"), "nothing during a break");
        assertNull(tracker.read().domain() == null ? null : "kept", "the tracker was cleared when measuring stopped");
        agent.resume();
        worker.cycle();
        tracker.accept(true, "example.com", "ok");
        ticks(2);
        domainSettings.disable();
        ticks(2);
        assertNull(worker.status().get("currentDomain"), "consent withdrawn: nothing recorded");
        worker.finalizeSession(agent.clockOut());
        long total = domainTotal(sink.records(sid));
        assertTrue(total <= 12_000, "only the measured stretches: " + total);
    }

    @Test
    void domainsNeedApplicationMonitoringAndTheirOwnConsent() throws Exception {
        domainRig("named", Set.of());
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        domainSettings.enable(1); // apps consent is NOT given
        worker.cycle();
        tracker.accept(true, "example.com", "ok");
        ticks(4);
        assertEquals(0, app.reads, "no application consent: the app source is not read");
        assertNull(worker.status().get("currentDomain"));
        enableApps();
        domainSettings.disable();                    // apps on, domains off
        worker.cycle();
        tracker.accept(true, "example.com", "ok");
        ticks(4);
        worker.finalizeSession(agent.clockOut());
        assertEquals(0, domainTotal(sink.records(sid)));
    }

    @Test
    void theAllowlistMapsUnlistedDomainsToOtherBeforeStorageAndDiagnostics() throws Exception {
        domainRig("allowlist", Set.of("example.com"));
        app.next = AppSource.Reading.ok("chromium");
        String sid = clockIn();
        enable();
        enableApps();
        domainSettings.enable(1);
        worker.cycle();
        for (int i = 0; i < 8; i++) {
            tracker.accept(true, "bank-of-secrets.example.org", "ok");
            ticks(1);
        }
        worker.finalizeSession(agent.clockOut());
        String all = String.join("\n", sink.activityWindows(sid)) + worker.status();
        assertFalse(all.contains("bank-of-secrets"), "an unlisted domain never reaches storage or status");
        assertTrue(all.contains("OTHER"));
    }

    // ---- B3: a stalled native read must not hold up a session boundary ----

    /** An idle source whose reads can be parked on a latch; every read after arming blocks until released. */
    static final class GateIdle implements IdleSource {
        volatile java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        volatile java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        volatile boolean armed;
        final java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public String name() {
            return "gate-idle";
        }

        @Override
        public Reading read() {
            reads.incrementAndGet();
            if (armed) {
                entered.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return Reading.ok(100);
        }
    }

    private long measuredMs(String sid) throws Exception {
        long m = 0;
        for (ActivityWindow w : sink.records(sid)) {
            m += w.belowThresholdMs() + w.idleMs() + w.unknownMs();
        }
        return m;
    }

    @Test
    void clockOutCompletesWhileANativeReadIsStalledAndTheLateResultIsDiscarded() throws Exception {
        GateIdle gate = new GateIdle();
        worker = new ActivityWorker(store, settings, appSettings, sink, () -> gate, () -> app, "named", Set.of(),
                s -> bound, 300_000, 2_000, 1L << 40, wall::get, () -> wall.get() * 1_000_000L);
        String first = clockIn();
        enable();
        worker.cycle();
        ticks(4);                                   // a measured interval exists for the first session
        gate.armed = true;
        wall.addAndGet(2_000);
        Thread reader = new Thread(worker::cycle, "stalled-cycle");
        reader.start();
        assertTrue(gate.entered.await(5, java.util.concurrent.TimeUnit.SECONDS), "the read is parked");

        wall.addAndGet(1_000);
        com.keyring.agent.Session done = agent.clockOut();
        java.util.concurrent.CompletableFuture<Void> finalized = java.util.concurrent.CompletableFuture.runAsync(() -> worker.finalizeSession(done));
        finalized.get(5, java.util.concurrent.TimeUnit.SECONDS);   // fails (times out) if finalization waits for the read
        assertEquals(1, gate.release.getCount(), "the read is still parked");
        List<ActivityWindow> before = sink.records(first);
        assertFalse(before.isEmpty(), "the interval was finalized at clock-out");
        long measuredBefore = measuredMs(first);

        gate.release.countDown();
        reader.join(5_000);
        assertFalse(reader.isAlive());
        assertEquals(before.size(), sink.records(first).size(), "the late read opened nothing and duplicated nothing");
        assertEquals(measuredBefore, measuredMs(first), "the late read was discarded, not applied after the boundary");
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (ActivityWindow w : sink.records(first)) {
            assertTrue(ids.add(w.startMs() + "/" + w.endMs()), "no window is duplicated");
        }

        // the next session is unaffected by the stale read
        gate.armed = false;
        wall.addAndGet(60_000);
        String second = clockIn();
        worker.cycle();
        ticks(4);
        worker.finalizeSession(agent.clockOut());
        assertFalse(sink.records(second).isEmpty());
        assertEquals(measuredBefore, measuredMs(first), "nothing leaked into the first session");
    }

    @Test
    void aReadThatBeganBeforeABreakIsNotAppliedAfterIt() throws Exception {
        GateIdle gate = new GateIdle();
        worker = new ActivityWorker(store, settings, appSettings, sink, () -> gate, () -> app, "named", Set.of(),
                s -> bound, 300_000, 2_000, 1L << 40, wall::get, () -> wall.get() * 1_000_000L);
        String sid = clockIn();
        enable();
        worker.cycle();
        ticks(3);
        gate.armed = true;
        wall.addAndGet(2_000);
        Thread reader = new Thread(worker::cycle, "stalled-cycle");
        reader.start();
        assertTrue(gate.entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        agent.startBreak("tea");
        wall.addAndGet(1_000);
        java.util.concurrent.CompletableFuture.runAsync(worker::cycle).get(5, java.util.concurrent.TimeUnit.SECONDS); // sees the break at once
        assertEquals(ActivityWorker.State.WAITING, worker.state());
        gate.release.countDown();
        reader.join(5_000);
        assertEquals(ActivityWorker.State.WAITING, worker.state(), "the stale read did not revive monitoring during the break");
        assertNotNull(sid);
    }
}
