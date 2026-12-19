package com.keyring.agent;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrackedTimeTest {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata"), BERLIN = ZoneId.of("Europe/Berlin"), UTC = ZoneId.of("UTC");

    static long at(ZoneId z, String local) { return ZonedDateTime.of(java.time.LocalDateTime.parse(local), z).toInstant().toEpochMilli(); }

    static Session session(String id, SessionState state, Long out, SessionEvent... ev) {
        long in = ev[0].atEpochMilli();
        return new Session(id, "WS", "emp", in, out, state, null, null, List.of(ev));
    }

    static SessionEvent e(String type, long at) { return new SessionEvent(type + at, type, at, null); }

    @Test
    void breaksAreNotTrackedAndAFinishedSessionAddsItsRunningTime() {
        long in = at(UTC, "2026-12-14T09:00:00"), br = at(UTC, "2026-12-14T11:00:00"), back = at(UTC, "2026-12-14T11:30:00"), out = at(UTC, "2026-12-14T13:00:00");
        Session s = session("s1", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("BREAK_START", br), e("RESUME", back), e("CLOCK_OUT", out));
        assertEquals(Map.of(LocalDate.of(2026, 12, 14), (2 * 60 + 90) * 60_000L), TrackedTime.byDay(s, out + 1, UTC), "09:00-11:00 and 11:30-13:00 = 3 h 30 min");
    }

    @Test
    void aSessionThatCrossesMidnightIsSplitAtLocalMidnight() {
        long in = at(IST, "2026-12-14T22:00:00"), out = at(IST, "2026-12-15T01:30:00");
        Session s = session("s2", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("CLOCK_OUT", out));
        Map<LocalDate, Long> d = TrackedTime.byDay(s, out, IST);
        assertEquals(2 * 3_600_000L, d.get(LocalDate.of(2026, 12, 14)));
        assertEquals(90 * 60_000L, d.get(LocalDate.of(2026, 12, 15)));
    }

    @Test
    void aDaylightSavingDayIsNotAssumedToBe24Hours() {
        // Europe/Berlin: clocks go back on 2026-10-25, so that day has 25 hours; working through it all day is 25 hours, not 24.
        long in = at(BERLIN, "2026-10-25T00:00:00"), out = at(BERLIN, "2026-10-26T00:00:00");
        Session s = session("s3", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("CLOCK_OUT", out));
        assertEquals(25 * 3_600_000L, TrackedTime.byDay(s, out, BERLIN).get(LocalDate.of(2026, 10, 25)));
    }

    @Test
    void aRunningSessionCountsUpToNowAndABreakStopsTheClock() {
        long in = at(UTC, "2026-12-14T09:00:00"), now = at(UTC, "2026-12-14T10:30:00");
        Session running = session("s4", SessionState.RUNNING, null, e("CLOCK_IN", in));
        assertEquals(90 * 60_000L, TrackedTime.byDay(running, now, UTC).get(LocalDate.of(2026, 12, 14)));
        long br = at(UTC, "2026-12-14T10:00:00");
        Session onBreak = new Session("s5", "WS", "emp", in, null, SessionState.ON_BREAK, "tea", br, List.of(e("CLOCK_IN", in), e("BREAK_START", br)));
        assertEquals(60 * 60_000L, TrackedTime.byDay(onBreak, now + 3_600_000L, UTC).get(LocalDate.of(2026, 12, 14)), "time on a break is not tracked, however long it lasts");
    }

    @Test
    void anOddEventOrderNeverGivesNegativeTime() {
        long t = at(UTC, "2026-12-14T09:00:00");
        Session s = session("s6", SessionState.CLOCKED_OUT, t, e("CLOCK_IN", t), e("CLOCK_OUT", t - 5000));
        assertTrue(TrackedTime.byDay(s, t, UTC).values().stream().allMatch(v -> v >= 0));
    }

    @Test
    void theLedgerGivesTodayAndTheWeekMondayToSundayAndCountsTheLiveSession(@TempDir Path dir) throws Exception {
        TrackedLedger l = new TrackedLedger(dir.resolve("tracked-days.json"));
        // Sunday 13 Dec belongs to the PREVIOUS week; Monday 14 and Tuesday 15 Dec to this one (today = Tuesday 15 Dec)
        long sunIn = at(UTC, "2026-12-13T09:00:00"), sunOut = at(UTC, "2026-12-13T12:00:00");
        l.record(session("sun", SessionState.CLOCKED_OUT, sunOut, e("CLOCK_IN", sunIn), e("CLOCK_OUT", sunOut)), UTC, sunOut);
        long monIn = at(UTC, "2026-12-14T09:00:00"), monOut = at(UTC, "2026-12-14T11:00:00");
        l.record(session("mon", SessionState.CLOCKED_OUT, monOut, e("CLOCK_IN", monIn), e("CLOCK_OUT", monOut)), UTC, monOut);
        long tueIn = at(UTC, "2026-12-15T09:00:00"), tueOut = at(UTC, "2026-12-15T09:30:00");
        l.record(session("tue1", SessionState.CLOCKED_OUT, tueOut, e("CLOCK_IN", tueIn), e("CLOCK_OUT", tueOut)), UTC, tueOut);
        long liveIn = at(UTC, "2026-12-15T10:00:00"), now = at(UTC, "2026-12-15T10:45:00");
        TrackedLedger.Summary sum = l.summary(session("live", SessionState.RUNNING, null, e("CLOCK_IN", liveIn)), now, UTC);
        assertEquals((30 + 45) * 60_000L, sum.todayMs());
        assertEquals((2 * 60 + 30 + 45) * 60_000L, sum.weekMs(), "Monday 2 h + Tuesday 30 min + the running 45 min; Sunday is last week");
        assertEquals(LocalDate.of(2026, 12, 13), sum.since());
    }

    @Test
    void recordingTheSameSessionTwiceCountsItOnce(@TempDir Path dir) throws Exception {
        TrackedLedger l = new TrackedLedger(dir.resolve("tracked-days.json"));
        long in = at(UTC, "2026-12-15T09:00:00"), out = at(UTC, "2026-12-15T10:00:00");
        Session s = session("same", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("CLOCK_OUT", out));
        l.record(s, UTC, out); l.record(s, UTC, out);
        assertEquals(3_600_000L, l.summary(null, out, UTC).todayMs());
        assertEquals(3_600_000L, l.summary(s, out, UTC).todayMs(), "a finished session that is both remembered and still the current one is not added twice");
    }

    @Test
    void aFinishedSessionNotYetRememberedIsStillCountedFromItsEvents(@TempDir Path dir) throws Exception {
        TrackedLedger l = new TrackedLedger(dir.resolve("tracked-days.json"));
        long in = at(UTC, "2026-12-15T09:00:00"), out = at(UTC, "2026-12-15T10:00:00");
        Session s = session("legacy", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("CLOCK_OUT", out));
        assertEquals(3_600_000L, l.summary(s, out, UTC).todayMs(), "e.g. the session closed before this file existed and is still the current one");
    }

    @Test
    void aDamagedLedgerCountsAsEmptyAndNeverBlocksARecording(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("tracked-days.json");
        Files.writeString(f, "{ this is not json");
        TrackedLedger l = new TrackedLedger(f);
        assertEquals(0, l.summary(null, 0, UTC).todayMs());
        long in = at(UTC, "2026-12-15T09:00:00"), out = at(UTC, "2026-12-15T09:10:00");
        l.record(session("fresh", SessionState.CLOCKED_OUT, out, e("CLOCK_IN", in), e("CLOCK_OUT", out)), UTC, out);
        assertEquals(600_000L, l.summary(null, out, UTC).todayMs());
    }

    @Test
    void theAgentRemembersAClockOutAndReportsItTheSameDay(@TempDir Path dir) throws Exception {
        AgentService a = new AgentService(new SessionStore(dir));
        a.clockIn("WS", null);
        Thread.sleep(30);
        a.clockOut();
        TrackedLedger.Summary s = a.tracked(System.currentTimeMillis(), ZoneId.systemDefault());
        assertTrue(s.todayMs() >= 0 && s.weekMs() >= s.todayMs());
        assertTrue(Files.exists(dir.resolve("tracked-days.json")), "the clock-out wrote the ledger");
        long before = a.tracked(System.currentTimeMillis(), ZoneId.systemDefault()).todayMs();
        a.clockOut(); // a repeated clock-out changes nothing
        assertTrue(a.tracked(System.currentTimeMillis(), ZoneId.systemDefault()).todayMs() - before < 1000, "a repeated clock-out adds nothing");
    }
}
