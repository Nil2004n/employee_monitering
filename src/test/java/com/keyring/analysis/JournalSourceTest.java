package com.keyring.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.keyring.analysis.Fx.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalSourceTest {
    private static final long NOW = 1_796_000_000_000L;

    private static LogEvent only(LogSource.Poll p) {
        assertEquals(1, p.events().size(), p.toString());
        return p.events().get(0);
    }

    @Test
    void classifiesApprovedCategoriesFromStructuredFields() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("keyring-demo-app", "myapp"));
        assertEquals(SourceHealth.State.OK, s.baseline().state());
        j.add(entry(1, NOW, crash("keyring-demo-app")));
        j.add(entry(2, NOW, f("MESSAGE_ID", JournalEntryParser.UNIT_FAILED, "UNIT", "myapp.service", "UNIT_RESULT", "oom-kill", "PRIORITY", "3")));
        j.add(entry(3, NOW, f("MESSAGE_ID", JournalEntryParser.RESTART_SCHEDULED, "UNIT", "myapp.service", "N_RESTARTS", "4", "PRIORITY", "6")));
        j.add(entry(4, NOW, f("MESSAGE_ID", JournalEntryParser.SLEEP_ENTERED, "PRIORITY", "6")));
        j.add(entry(5, NOW, f("MESSAGE_ID", JournalEntryParser.SLEEP_LEFT, "PRIORITY", "6")));
        j.add(entry(6, NOW, appError("myapp")));
        j.add(entry(7, NOW, appError("someone-elses-app")));
        j.add(entry(8, NOW, f("MESSAGE_ID", JournalEntryParser.UNIT_FAILED, "UNIT", "unapproved.service", "UNIT_RESULT", "exit-code", "PRIORITY", "3")));
        LogSource.Poll p = s.poll(100);
        List<String> cats = p.events().stream().map(LogEvent::category).toList();
        assertEquals(List.of("APP_CRASH", "RESOURCE_PRESSURE", "SERVICE_RESTART", "SYSTEM_SLEEP", "SYSTEM_RESUME",
                "APP_ERROR", "OTHER_ERROR", "SERVICE_FAILURE"), cats);
        assertEquals("keyring-demo-app", p.events().get(0).identifier());
        assertEquals("myapp", p.events().get(1).identifier());
        assertEquals(4L, p.events().get(2).value());
        assertNull(p.events().get(6).identifier(), "an unapproved application is counted, never named");
        assertNull(p.events().get(7).identifier());
    }

    @Test
    void nothingSensitiveSurvivesNormalization() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("myapp"));
        s.baseline();
        j.add(entry(1, NOW, appError("myapp")));
        j.add(entry(2, NOW, crash("myapp")));
        String all = s.poll(10).events().toString();
        for (String canary : CANARIES) {
            assertFalse(all.contains(canary), canary);
        }
    }

    @Test
    void kernelOomAndNetworkFamiliesAreMatchedWithFixedPatterns() {
        FakeJournal j = new FakeJournal();
        JournalSource s = new JournalSource(JournalSource.Scope.SYSTEM, "journalctl", Set.of("firefox"), j, () -> NOW);
        s.baseline();
        j.add(entry(1, NOW, f("_TRANSPORT", "kernel", "PRIORITY", "3", "SYSLOG_IDENTIFIER", "kernel",
                "MESSAGE", "Out of memory: Killed process 4242 (firefox) total-vm:1kB")));
        j.add(entry(2, NOW, f("SYSLOG_IDENTIFIER", "NetworkManager", "PRIORITY", "6",
                "MESSAGE", "<info>  device (wlan0): state change: activated -> disconnected (reason 'ssid-not-found')")));
        j.add(entry(3, NOW, f("SYSLOG_IDENTIFIER", "NetworkManager", "PRIORITY", "6",
                "MESSAGE", "<info>  device (wlan0): state change: ip-check -> activated (reason 'none')")));
        j.add(entry(4, NOW, f("SYSLOG_IDENTIFIER", "systemd-networkd", "PRIORITY", "6", "MESSAGE", "eth0: Lost carrier")));
        j.add(entry(5, NOW, f("SYSLOG_IDENTIFIER", "NetworkManager", "PRIORITY", "6", "MESSAGE", "<info> some unrelated chatter")));
        j.add(entry(6, NOW, f("SYSLOG_IDENTIFIER", "NetworkManager", "PRIORITY", "6", "MESSAGE", List.of(104, 105)))); // binary
        LogSource.Poll p = s.poll(10);
        assertEquals(List.of("RESOURCE_PRESSURE", "CONNECTIVITY_LOSS", "CONNECTIVITY_RESTORED", "CONNECTIVITY_LOSS"),
                p.events().stream().map(LogEvent::category).toList());
        assertEquals("firefox", p.events().get(0).identifier());
        assertTrue(p.events().stream().noneMatch(e -> e.toString().contains("wlan0")), "interface names are dropped");
        assertEquals(2, p.filtered());
    }

    @Test
    void thePositionStartsAtNowAndNeverReadsHistory() {
        FakeJournal j = new FakeJournal();
        j.add(entry(1, NOW - 3_600_000, crash("old"))); // before enablement
        j.add(entry(2, NOW - 1_000, crash("old")));
        JournalSource s = source(j, Set.of("old", "new"));
        s.baseline();
        assertEquals(0, s.poll(10).events().size());
        j.add(entry(3, NOW, crash("new")));
        assertEquals("new", only(s.poll(10)).identifier());
    }

    @Test
    void anUncommittedBatchIsReadAgainAndACommittedOneIsNot() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        j.add(entry(1, NOW, crash("a")));
        LogSource.Poll first = s.poll(10);
        assertEquals(1, first.events().size());
        assertEquals(1, s.poll(10).events().size(), "not committed: read again after a failed save");
        String before = s.position();
        s.commit(first);
        assertEquals(0, s.poll(10).events().size());
        s.restore(before);
        assertEquals(1, s.poll(10).events().size(), "restore puts the position back");
    }

    @Test
    void anInvalidCursorResetsToNowAndIsReportedNotSilentlyBackfilled() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        s.restore("garbage");
        j.add(entry(1, NOW, crash("a")));
        LogSource.Poll p = s.poll(10);
        assertTrue(p.cursorReset());
        assertEquals(SourceHealth.State.DEGRADED, p.health().state());
        assertEquals(0, p.events().size(), "events between the loss and the reset are a coverage gap, not replayed");
    }

    @Test
    void replayedOldEntriesAreRejectedEvenIfTheJournalReturnsThem() {
        FakeJournal j = new FakeJournal();
        j.add(entry(1, NOW, crash("a"))); // the tail entry at baseline time
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        // An unmatched cursor makes the real journal restart from older entries (rotation, vacuum).
        j.replayUnknownCursor = true;
        s.restore("s=00000000000000000000000000000001;i=1;b=00000000000000000000000000000001;m=1;t=1;x=1");
        j.replayEntries = List.of(entryOtherBoot(1), entry(1, NOW - 5_000, crash("a")));
        LogSource.Poll p = s.poll(10);
        assertEquals(2, p.stale(), "old boot and pre-baseline entries are dropped and counted");
        assertEquals(0, p.events().size());
        assertEquals(SourceHealth.State.DEGRADED, p.health().state());
    }

    private static java.util.Map<String, Object> entryOtherBoot(int seq) {
        java.util.Map<String, Object> e = entry(seq, NOW - 86_400_000L, crash("a"));
        e.put("_BOOT_ID", "ffffffffffffffffffffffffffffffff");
        return e;
    }

    @Test
    void permissionDeniedUnavailableAndTimeoutAreDistinctStates() {
        FakeJournal j = new FakeJournal();
        j.problem = JournalRunner.Problem.PERMISSION;
        JournalSource s = new JournalSource(JournalSource.Scope.SYSTEM, "journalctl", Set.of(), j, () -> NOW);
        SourceHealth h = s.baseline();
        assertEquals(SourceHealth.State.PERMISSION_DENIED, h.state());
        assertTrue(h.detail().contains("no privileges were requested"));
        assertEquals(0, s.poll(10).events().size());
        assertFalse(j.commands.stream().flatMap(List::stream).anyMatch(a -> a.equals("sudo") || a.contains("usermod")));

        FakeJournal gone = new FakeJournal();
        gone.missing = true;
        assertEquals(SourceHealth.State.UNAVAILABLE, source(gone, Set.of()).baseline().state());

        FakeJournal slow = new FakeJournal();
        slow.problem = JournalRunner.Problem.TIMEOUT;
        assertEquals(SourceHealth.State.DEGRADED, source(slow, Set.of()).baseline().state());
    }

    @Test
    void anEmptyJournalFallsBackToSinceNowAndStillGuardsByTime() {
        FakeJournal j = new FakeJournal();
        j.noCursorOnBaseline = true;
        JournalSource s = source(j, Set.of("a"));
        assertEquals(SourceHealth.State.OK, s.baseline().state());
        j.add(entry(1, NOW - 10_000, crash("a")));
        j.add(entry(2, NOW + 1_000, crash("a")));
        LogSource.Poll p = s.poll(10);
        assertEquals(1, p.events().size());
        assertEquals(1, p.stale());
        assertTrue(j.commands.get(1).stream().anyMatch(a -> a.startsWith("--since=@")));
    }

    @Test
    void malformedAndOversizedEntriesAreSkippedAndCounted() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        String good = com.keyring.util.JsonOut.write(entry(3, NOW, crash("a")));
        j.rawOverride = List.of(
                new JournalRunner.Line("{not json \"__CURSOR\":\"" + cursor(1) + "\"", false, null),
                new JournalRunner.Line(null, true, cursor(2)),
                new JournalRunner.Line(good, false, null));
        LogSource.Poll p = s.poll(10);
        assertEquals(1, p.malformed());
        assertEquals(1, p.oversize());
        assertEquals(1, p.events().size());
        assertEquals(cursor(3), p.next());
        // An oversized entry whose cursor cannot be found: start over from now instead of looping on it.
        j.rawOverride = List.of(new JournalRunner.Line(null, true, null));
        assertTrue(s.poll(10).cursorReset());
    }

    @Test
    void theQueryIsAllowlistedAndContainsNoLogContent() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        j.add(entry(1, NOW, appError("a")));
        s.poll(10);
        List<String> cmd = j.commands.get(1);
        assertEquals("journalctl", cmd.get(0));
        assertTrue(cmd.contains("--user"));
        assertTrue(cmd.stream().anyMatch(a -> a.startsWith("--output-fields=") && !a.contains("_HOSTNAME")
                && !a.contains("_EXE") && !a.contains("_CMDLINE") && !a.contains("_UID")));
        assertTrue(cmd.contains("PRIORITY=3") && cmd.contains("+"));
        for (String a : cmd) {
            for (String canary : CANARIES) {
                assertFalse(a.contains(canary));
            }
        }
        JournalSource sys = new JournalSource(JournalSource.Scope.SYSTEM, "journalctl", Set.of(), j, () -> NOW);
        sys.baseline();
        sys.poll(10);
        assertTrue(j.commands.get(j.commands.size() - 1).contains("--system"));
    }

    @Test
    void aBatchIsCappedAndTheRestWaits() {
        FakeJournal j = new FakeJournal();
        JournalSource s = source(j, Set.of("a"));
        s.baseline();
        for (int i = 1; i <= 7; i++) {
            j.add(entry(i, NOW, appError("a")));
        }
        LogSource.Poll p = s.poll(3);
        assertEquals(3, p.events().size());
        assertTrue(p.capped());
        s.commit(p);
        assertEquals(3, s.poll(3).events().size());
    }
}
