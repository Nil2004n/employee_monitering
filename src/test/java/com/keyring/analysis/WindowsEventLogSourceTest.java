package com.keyring.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** The Windows Event Log reader with a fake wevtutil: nothing here runs Windows code (a Windows-only test covers the real tool). */
class WindowsEventLogSourceTest {
    static String event(long id, String provider, int eventId, int level, String time, String... data) {
        StringBuilder d = new StringBuilder();
        for (String x : data) d.append("<Data>").append(x).append("</Data>");
        return "<Event xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\"><System><Provider Name=\"" + provider + "\"/>"
                + "<EventID Qualifiers=\"0\">" + eventId + "</EventID><Level>" + level + "</Level><TimeCreated SystemTime=\"" + time + "\"/>"
                + "<EventRecordID>" + id + "</EventRecordID><Channel>Application</Channel><Computer>SECRET-HOST</Computer>"
                + "<Security UserID=\"S-1-5-21-999\"/></System><EventData>" + d + "</EventData></Event>";
    }

    /** Scripted wevtutil: answers by what is asked. */
    static class Fake implements WindowsEventLogSource.Runner {
        final List<List<String>> asked = new ArrayList<>();
        Function<List<String>, Result> answer;

        @Override public Result run(List<String> command, int maxBytes, long timeoutMs) throws IOException {
            asked.add(command);
            return answer.apply(command);
        }
    }

    static final String T0 = "2026-12-08T07:00:00.0000000Z";   // the baseline event
    static final String T1 = "2026-12-08T07:00:05.1234567Z";
    static final long T0MS = java.time.Instant.parse(T0).toEpochMilli();

    private final AtomicLong wall = new AtomicLong(T0MS + 1_000);

    private WindowsEventLogSource source(Fake f, Set<String> approved) {
        return new WindowsEventLogSource(WindowsEventLogSource.Log.APPLICATION, "wevtutil.exe", f, approved, wall::get);
    }

    /** A fake whose newest event is record 100 and which then returns {@code batch} for any poll. */
    private Fake fake(String batch) {
        Fake f = new Fake();
        f.answer = cmd -> cmd.contains("/rd:true")
                ? new WindowsEventLogSource.Runner.Result(0, event(100, "Some Provider", 1, 4, T0), false)
                : new WindowsEventLogSource.Runner.Result(0, batch, false);
        return f;
    }

    @Test
    void baselineIsTheNewestRecordAndOnlyNewerEventsAreRead() {
        Fake f = fake(event(100, "Application Error", 1000, 2, T0, "chrome.exe")      // the baseline itself: not new
                + event(101, "Application Error", 1000, 2, T1, "chrome.exe"));
        WindowsEventLogSource s = source(f, Set.of("chrome"));
        assertEquals(SourceHealth.State.OK, s.baseline().state());
        assertEquals("100", s.position());
        LogSource.Poll p = s.poll(50);
        assertEquals(1, p.events().size(), "record 100 is the baseline, never reported");
        assertEquals(1, p.stale());
        assertEquals(LogEvent.Cat.APP_CRASH, p.events().get(0).category());
        assertEquals("chrome", p.events().get(0).identifier());
        assertEquals("101", p.next());
    }

    @Test
    void theQueryNeverTouchesTheSecurityLogAndAsksOnlyForNewRecords() {
        Fake f = fake("");
        WindowsEventLogSource s = source(f, Set.of());
        s.poll(25);
        List<String> poll = f.asked.get(f.asked.size() - 1);
        assertEquals("Application", poll.get(2));
        assertTrue(poll.stream().anyMatch(a -> a.startsWith("/q:*[System[(EventRecordID>100)")), poll.toString());
        assertTrue(poll.contains("/c:25"));
        assertTrue(f.asked.stream().noneMatch(c -> c.contains("Security")));
    }

    @Test
    void eachSupportedCategoryIsRecognisedWithoutKeepingMessageTextOrHostNames() {
        String batch = event(101, "Application Error", 1000, 2, T1, "chrome.exe")
                + event(102, ".NET Runtime", 1026, 2, T1, "Application: devenv.exe\nFramework Version: v4\nSECRET MESSAGE TEXT")
                + event(103, "Application Hang", 1002, 2, T1, "winword.exe")
                + event(104, "Service Control Manager", 7034, 2, T1, "Print Spooler")
                + event(105, "Microsoft-Windows-Kernel-Power", 42, 4, T1)
                + event(106, "Microsoft-Windows-Power-Troubleshooter", 1, 4, T1)
                + event(107, "Microsoft-Windows-Resource-Exhaustion-Detector", 2004, 3, T1)
                + event(108, "Some Unapproved App", 5, 2, T1, "private text")
                + event(109, "Windows Error Reporting", 1001, 2, T1, "dup");
        WindowsEventLogSource s = source(fake(batch), Set.of("chrome", "devenv", "winword"));
        s.baseline();
        LogSource.Poll p = s.poll(50);
        List<String> cats = p.events().stream().map(LogEvent::category).toList();
        assertEquals(List.of(LogEvent.Cat.APP_CRASH, LogEvent.Cat.APP_CRASH, LogEvent.Cat.APP_ERROR, LogEvent.Cat.SERVICE_FAILURE,
                LogEvent.Cat.SYSTEM_SLEEP, LogEvent.Cat.SYSTEM_RESUME, LogEvent.Cat.RESOURCE_PRESSURE, LogEvent.Cat.OTHER_ERROR), cats);
        assertEquals(1, p.filtered(), "Windows Error Reporting duplicates the crash and is not counted twice");
        assertEquals("chrome", p.events().get(0).identifier());
        assertEquals("devenv", p.events().get(1).identifier());
        assertEquals("winword", p.events().get(2).identifier());
        assertNull(p.events().get(3).identifier(), "Print Spooler is not on the allowlist");
        assertNull(p.events().get(7).identifier(), "an unapproved provider is never named");
        String all = p.events().toString();
        assertFalse(all.contains("SECRET"), all);
        assertFalse(all.contains("private text"), all);
        assertFalse(all.contains("S-1-5-21"), all);
        assertFalse(all.contains("Print Spooler"), all);
    }

    @Test
    void anUnapprovedApplicationIsCountedButNotNamed() {
        WindowsEventLogSource s = source(fake(event(101, "Application Error", 1000, 2, T1, "secretapp.exe")), Set.of("chrome"));
        s.baseline();
        LogEvent e = s.poll(50).events().get(0);
        assertEquals(LogEvent.Cat.APP_CRASH, e.category());
        assertNull(e.identifier());
    }

    @Test
    void anEventOlderThanTheBaselineTimeIsStaleEvenWithAHigherRecordId() {
        WindowsEventLogSource s = source(fake(event(101, "Application Error", 1000, 2, "2026-12-08T06:00:00Z", "chrome.exe")), Set.of("chrome"));
        s.baseline();
        LogSource.Poll p = s.poll(50);
        assertTrue(p.events().isEmpty());
        assertEquals(1, p.stale());
        assertEquals(SourceHealth.State.DEGRADED, p.health().state(), "skipped entries are reported, not hidden");
    }

    @Test
    void commitMovesThePositionAndTheNextQueryAsksFromThere() {
        Fake f = fake(event(101, "Application Error", 1000, 2, T1, "chrome.exe") + event(102, "Application Error", 1000, 2, T1, "chrome.exe"));
        WindowsEventLogSource s = source(f, Set.of());
        s.baseline();
        LogSource.Poll p = s.poll(50);
        assertEquals("100", s.position(), "polling alone does not advance: a failed save re-reads the same events");
        s.commit(p);
        assertEquals("102", s.position());
        s.poll(50);
        assertTrue(f.asked.get(f.asked.size() - 1).stream().anyMatch(a -> a.contains("EventRecordID>102")));
        s.restore("100");
        assertEquals("100", s.position());
    }

    @Test
    void accessDeniedIsPermissionDeniedNeverZeroEvents() {
        Fake f = new Fake();
        f.answer = cmd -> new WindowsEventLogSource.Runner.Result(5, "", false);
        WindowsEventLogSource s = source(f, Set.of());
        assertEquals(SourceHealth.State.PERMISSION_DENIED, s.baseline().state());
        LogSource.Poll p = s.poll(10);
        assertEquals(SourceHealth.State.PERMISSION_DENIED, p.health().state());
        assertTrue(p.events().isEmpty());
        assertFalse(p.health().usable());
    }

    @Test
    void aMissingWevtutilIsUnavailable() {
        Fake g = new Fake() {
            @Override public Result run(List<String> command, int maxBytes, long timeoutMs) throws IOException { throw new IOException("Cannot run program"); }
        };
        assertEquals(SourceHealth.State.UNAVAILABLE, source(g, Set.of()).baseline().state());
        assertEquals(SourceHealth.State.UNAVAILABLE, source(g, Set.of()).poll(10).health().state());
    }

    @Test
    void anUnreadableEventResetsToNowInsteadOfGuessing() {
        WindowsEventLogSource s = source(fake("<Event><System>broken"), Set.of());
        s.baseline();
        // not a complete event: nothing to split, so it is simply no events
        assertTrue(s.poll(10).events().isEmpty());
        WindowsEventLogSource t = source(fake("<Event><System></System></Event>"), Set.of());
        t.baseline();
        LogSource.Poll p = t.poll(10);
        assertTrue(p.cursorReset());
        assertEquals(1, p.malformed());
        assertEquals(SourceHealth.State.DEGRADED, p.health().state());
    }

    @Test
    void aDoctypeOrEntityIsRefusedNotExpanded() {
        String evil = "<!DOCTYPE x [<!ENTITY a SYSTEM \"file:///etc/passwd\">]>" + event(101, "Application Error", 1000, 2, T1, "&a;");
        assertNull(WindowsEventLogSource.parse(evil));
    }

    @Test
    void aClearedLogIsDetectedAndResetToNow() {
        Fake f = new Fake();
        long[] newest = {100};
        f.answer = cmd -> cmd.contains("/rd:true")
                ? new WindowsEventLogSource.Runner.Result(0, newest[0] == 0 ? "" : event(newest[0], "P", 1, 4, T0), false)
                : new WindowsEventLogSource.Runner.Result(0, "", false);
        WindowsEventLogSource s = source(f, Set.of());
        s.baseline();
        assertEquals("100", s.position());
        newest[0] = 3;               // the log was cleared and has started again from a low number
        wall.addAndGet(61_000);      // past the once-a-minute check
        LogSource.Poll p = s.poll(10);
        assertTrue(p.cursorReset(), "a position above the newest record would hide everything new");
        assertEquals("3", s.position());
    }

    @Test
    void windowsDisclosureNamesTheEventLogAndTheLimitsAndLinuxWordingIsUnchanged() {
        String win = MonitoringSettings.disclosure(Set.of("user", "system"), Set.of("chrome"), true);
        assertTrue(win.contains("Windows Application event log"));
        assertTrue(win.contains("wevtutil.exe"));
        assertTrue(win.contains("The Security log is never read"));
        assertFalse(win.contains("journal"), win);
        assertFalse(win.contains("connectivity"), "Windows does not offer connectivity events");
        String linux = MonitoringSettings.disclosure(Set.of("user"), Set.of(), false);
        assertTrue(linux.contains("your own user journal"));
        assertTrue(linux.contains("network connectivity interruptions"));
        assertEquals("log-monitoring/1", MonitoringSettings.DISCLOSURE_VERSION);
    }

    @Test
    void theSourcesForWindowsAreTheTwoEventLogs() {
        String saved = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            List<LogSource> sources = LogSources.forConfig(null).create(Set.of("user", "system"));
            assertEquals(List.of("windows-application-log", "windows-system-log"), sources.stream().map(LogSource::id).toList());
        } finally {
            System.setProperty("os.name", saved);
        }
    }
}
