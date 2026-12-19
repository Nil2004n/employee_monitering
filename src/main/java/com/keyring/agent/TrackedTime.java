package com.keyring.agent;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Work time of a session, from its own events, split into calendar days of one zone. "Tracked" time is the time the session was RUNNING: from clock-in or resume
 * to break or clock-out, exactly as the rating and the server's timesheet count it (breaks are not tracked). A session still running counts up to {@code now}.
 */
public final class TrackedTime {
    private TrackedTime() {}

    /** The RUNNING intervals {start, end} in epoch milliseconds. */
    public static List<long[]> intervals(Session s, long nowMillis) {
        List<long[]> out = new ArrayList<>();
        Long since = null;
        for (SessionEvent e : s.events()) {
            switch (e.type()) {
                case "CLOCK_IN", "RESUME" -> {
                    if (since == null) {
                        since = e.atEpochMilli();
                    }
                }
                case "BREAK_START", "CLOCK_OUT" -> {
                    if (since != null) {
                        out.add(new long[] {since, Math.max(since, e.atEpochMilli())});
                        since = null;
                    }
                }
                default -> { }
            }
        }
        if (since != null && s.state() == SessionState.RUNNING) {
            out.add(new long[] {since, Math.max(since, nowMillis)});
        }
        return out;
    }

    /** Milliseconds per local calendar day. A day is midnight to midnight in {@code zone}, so a daylight-saving day is 23 or 25 hours long, never assumed to be 24. */
    public static Map<LocalDate, Long> byDay(Session s, long nowMillis, ZoneId zone) {
        Map<LocalDate, Long> days = new LinkedHashMap<>();
        for (long[] iv : intervals(s, nowMillis)) {
            long cursor = iv[0];
            while (cursor < iv[1]) {
                LocalDate day = java.time.Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate();
                long midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
                long end = Math.min(iv[1], midnight);
                days.merge(day, end - cursor, Long::sum);
                cursor = end;
            }
        }
        return days;
    }
}
