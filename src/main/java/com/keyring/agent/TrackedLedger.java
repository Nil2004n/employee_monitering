package com.keyring.agent;

import com.keyring.auth.Json;
import com.keyring.util.Durable;
import com.keyring.util.JsonOut;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * What this computer has tracked, per finished session and per local day, so the window can show "today" and "this week" without asking the server.
 * One entry per session id (recording the same session again changes nothing), kept for about two months. It is a convenience figure for the person at the
 * keyboard: the server's timesheet, built from the uploaded sessions, stays the record. Days before this file existed are simply not in it.
 */
public final class TrackedLedger {
    private static final int KEEP_DAYS = 62;

    private final Path file;

    public TrackedLedger(Path file) {
        this.file = file;
    }

    /** Today's and this week's (Monday to Sunday) tracked time on this computer, and the first day the figures cover. */
    public record Summary(long todayMs, long weekMs, ZoneId zone, LocalDate since) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("todayMs", todayMs);
            m.put("weekMs", weekMs);
            m.put("zone", zone.getId());
            m.put("since", since == null ? null : since.toString());
            return m;
        }
    }

    /** Remembers a finished session's days. Idempotent; an unreadable file is replaced rather than blocking the clock-out. */
    public synchronized void record(Session closed, ZoneId zone, long nowMillis) throws IOException {
        if (closed == null || closed.isActive() || "none".equals(closed.sessionId())) {
            return;
        }
        Map<String, Map<String, Long>> all = load();
        if (all.containsKey(closed.sessionId())) {
            return;
        }
        Map<String, Long> days = new LinkedHashMap<>();
        TrackedTime.byDay(closed, nowMillis, zone).forEach((d, ms) -> days.put(d.toString(), ms));
        all.put(closed.sessionId(), days);
        LocalDate oldest = LocalDate.now(zone).minusDays(KEEP_DAYS);
        all.values().removeIf(d -> d.keySet().stream().allMatch(k -> LocalDate.parse(k).isBefore(oldest)));
        Durable.write(file, JsonOut.write(all));
    }

    /**
     * The figures as of {@code now}: the remembered sessions, plus the current one (live while it runs; once finished and not yet remembered, counted from its
     * events, never twice).
     */
    public synchronized Summary summary(Session current, long nowMillis, ZoneId zone) {
        Map<String, Map<String, Long>> all = load();
        TreeMap<LocalDate, Long> days = new TreeMap<>();
        all.values().forEach(m -> m.forEach((d, ms) -> days.merge(LocalDate.parse(d), ms, Long::sum)));
        if (current != null && !"none".equals(current.sessionId()) && (current.isActive() || !all.containsKey(current.sessionId()))) {
            TrackedTime.byDay(current, nowMillis, zone).forEach((d, ms) -> days.merge(d, ms, Long::sum));
        }
        LocalDate today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate();
        LocalDate monday = today.with(DayOfWeek.MONDAY);
        long week = 0;
        for (Map.Entry<LocalDate, Long> e : days.entrySet()) {
            if (!e.getKey().isBefore(monday) && !e.getKey().isAfter(monday.plusDays(6))) {
                week += e.getValue();
            }
        }
        return new Summary(days.getOrDefault(today, 0L), week, zone, days.isEmpty() ? null : days.firstKey());
    }

    private Map<String, Map<String, Long>> load() {
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        try {
            if (!Files.exists(file)) {
                return out;
            }
            Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            if (parsed instanceof Map<?, ?> top) {
                for (Map.Entry<?, ?> e : top.entrySet()) {
                    if (e.getValue() instanceof Map<?, ?> days) {
                        Map<String, Long> d = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> x : days.entrySet()) {
                            if (x.getValue() instanceof Number n && String.valueOf(x.getKey()).matches("\\d{4}-\\d{2}-\\d{2}")) {
                                d.put(String.valueOf(x.getKey()), n.longValue());
                            }
                        }
                        out.put(String.valueOf(e.getKey()), d);
                    }
                }
            }
        } catch (Exception unreadable) {
            return new LinkedHashMap<>(); // a damaged convenience file counts as empty; it is rewritten at the next clock-out
        }
        return out;
    }
}
