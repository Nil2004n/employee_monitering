package com.keyring.analysis;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one journal entry (already limited to allowlisted fields) into at most
 * one {@link LogEvent}. Classification uses structured fields wherever systemd
 * provides them; free text is read only for three fixed families (kernel
 * out-of-memory, NetworkManager, systemd-networkd), matched with fixed
 * patterns, and is never copied into the result.
 */
final class JournalEntryParser {
    /** The only fields requested from journalctl. Everything else stays in the journal. */
    static final String FIELDS = String.join(",", "MESSAGE_ID", "PRIORITY", "SYSLOG_IDENTIFIER",
            "_COMM", "_TRANSPORT", "UNIT", "USER_UNIT", "_SYSTEMD_UNIT", "_SYSTEMD_USER_UNIT",
            "UNIT_RESULT", "N_RESTARTS", "COREDUMP_COMM", "COREDUMP_SIGNAL", "COREDUMP_PID", "MESSAGE");

    static final String COREDUMP = "fc2e22bc6ee647b6b90729ab34a250b1";
    static final String ABNORMAL_TERMINATION = "1f4e0a44a88649939aaea34fc6da8c95";
    static final String SLEEP_ENTERED = "6bbd95ee977941e497c48be27c254128";
    static final String SLEEP_LEFT = "8811e6df2a8e40f58a94cea26f8ebf14";
    static final String UNIT_FAILED = "d9b373ed55a64feb8242e02dbe79a49c";
    static final String START_JOB_FAILED = "be02cf6855d2428ba40df7e9d022f03d";
    static final String RESTART_SCHEDULED = "5eb03494b6584870a536b337290809b3";
    static final String OOM_KILLED = "fe6faa94e7774663a0da52717891d8ef";
    static final String OOMD_KILLED = "d989611b15e44c9dbf31e3c81256e4ed";

    /** Entries that the query matches on message id; used to build the query. */
    static final String[] MESSAGE_IDS = {COREDUMP, ABNORMAL_TERMINATION, SLEEP_ENTERED, SLEEP_LEFT,
            UNIT_FAILED, START_JOB_FAILED, RESTART_SCHEDULED, OOM_KILLED, OOMD_KILLED};

    private static final Pattern KERNEL_OOM_NAME = Pattern.compile("Killed process \\d+ \\(([^)]{1,15})\\)");
    private static final Pattern NM_LOSS = Pattern.compile(
            "state change: (?:activated|ip-check|ip-config|secondaries) -> (?:unavailable|disconnected|deactivating|failed)"
                    + "|connectivity state changed from '\\w+' to '(?:none|limited|portal)'");
    private static final Pattern NM_RESTORED = Pattern.compile(
            "state change: [a-z-]+ -> activated|connectivity state changed from '\\w+' to 'full'");
    private static final int MAX_MESSAGE_CHARS = 1024;

    enum Outcome { EVENT, FILTERED, MALFORMED }

    record Parsed(Outcome outcome, LogEvent event, String cursor, String boot, long monotonicUs) {}

    private JournalEntryParser() {}

    static Parsed parse(Map<String, Object> f, String sourceId, Set<String> approved) {
        String cursor = text(f.get("__CURSOR"));
        String boot = text(f.get("_BOOT_ID"));
        Long realUs = number(f.get("__REALTIME_TIMESTAMP"));
        Long monoUs = number(f.get("__MONOTONIC_TIMESTAMP"));
        if (cursor == null || boot == null || realUs == null || monoUs == null) {
            return new Parsed(Outcome.MALFORMED, null, cursor, boot, monoUs == null ? 0 : monoUs);
        }
        long atMs = realUs / 1000;
        LogEvent event = classify(f, sourceId, approved, atMs, cursor);
        return new Parsed(event == null ? Outcome.FILTERED : Outcome.EVENT, event, cursor, boot, monoUs);
    }

    private static LogEvent classify(Map<String, Object> f, String src, Set<String> approved,
                                     long at, String cursor) {
        String id = text(f.get("MESSAGE_ID"));
        String result = text(f.get("UNIT_RESULT"));
        String unit = unitName(f);
        Integer priority = priority(f.get("PRIORITY"));
        if (COREDUMP.equals(id) || ABNORMAL_TERMINATION.equals(id)) {
            // The process number only separates two crashes in the same second; it is not kept.
            return crash(src, at, ident(approved, text(f.get("COREDUMP_COMM")), unit),
                    number(f.get("COREDUMP_SIGNAL")), number(f.get("COREDUMP_PID")));
        }
        if (OOM_KILLED.equals(id) || OOMD_KILLED.equals(id)) {
            return event(src, at, LogEvent.Cat.RESOURCE_PRESSURE, "critical", ident(approved, unit), null,
                    "oom|" + at / 1000);
        }
        if (UNIT_FAILED.equals(id) || START_JOB_FAILED.equals(id)) {
            if ("oom-kill".equals(result)) {
                return event(src, at, LogEvent.Cat.RESOURCE_PRESSURE, "critical", ident(approved, unit),
                        null, "oom|" + at / 1000);
            }
            if ("core-dump".equals(result) || "signal".equals(result)) {
                return crash(src, at, ident(approved, unit), null, null);
            }
            return event(src, at, LogEvent.Cat.SERVICE_FAILURE, "error", ident(approved, unit), null,
                    src + "|" + cursor);
        }
        if (RESTART_SCHEDULED.equals(id)) {
            return event(src, at, LogEvent.Cat.SERVICE_RESTART, "warning", ident(approved, unit),
                    number(f.get("N_RESTARTS")), src + "|" + cursor);
        }
        if (SLEEP_ENTERED.equals(id)) {
            return event(src, at, LogEvent.Cat.SYSTEM_SLEEP, "info", null, null, src + "|" + cursor);
        }
        if (SLEEP_LEFT.equals(id)) {
            return event(src, at, LogEvent.Cat.SYSTEM_RESUME, "info", null, null, src + "|" + cursor);
        }
        String identifier = text(f.get("SYSLOG_IDENTIFIER"));
        String message = message(f.get("MESSAGE"));
        if (message != null && ("NetworkManager".equals(identifier) || "systemd-networkd".equals(identifier))) {
            String category = connectivity(identifier, message);
            if (category != null) {
                return event(src, at, category,
                        category.equals(LogEvent.Cat.CONNECTIVITY_LOSS) ? "warning" : "info",
                        null, null, src + "|" + cursor);
            }
            return null;
        }
        if (message != null && "kernel".equals(text(f.get("_TRANSPORT")))
                && (message.startsWith("Out of memory: Killed process") || message.contains("oom-kill:constraint="))) {
            Matcher m = KERNEL_OOM_NAME.matcher(message);
            String name = m.find() ? m.group(1) : null;
            return event(src, at, LogEvent.Cat.RESOURCE_PRESSURE, "critical", ident(approved, name), null,
                    "oom|" + at / 1000);
        }
        if (priority != null && priority <= 3) {
            String who = ident(approved, text(f.get("SYSLOG_IDENTIFIER")), text(f.get("_COMM")), unit);
            return who == null
                    ? event(src, at, LogEvent.Cat.OTHER_ERROR, "error", null, null, src + "|" + cursor)
                    : event(src, at, LogEvent.Cat.APP_ERROR, "error", who, priority.longValue(),
                    src + "|" + cursor);
        }
        return null;
    }

    private static LogEvent crash(String src, long at, String who, Long signal, Long pid) {
        // The same crash can be logged by two journals: key it by what happened, not by cursor.
        return event(src, at, LogEvent.Cat.APP_CRASH, "error", who, signal,
                "crash|" + who + "|" + pid + "|" + at / 1000);
    }

    private static LogEvent event(String src, long at, String category, String severity,
                                  String who, Long value, String dedup) {
        return new LogEvent(at, src, category, severity, who, value, dedup);
    }

    private static String connectivity(String identifier, String message) {
        if ("systemd-networkd".equals(identifier)) {
            if (message.contains("Lost carrier")) {
                return LogEvent.Cat.CONNECTIVITY_LOSS;
            }
            return message.contains("Gained carrier") ? LogEvent.Cat.CONNECTIVITY_RESTORED : null;
        }
        if (NM_LOSS.matcher(message).find()) {
            return LogEvent.Cat.CONNECTIVITY_LOSS;
        }
        return NM_RESTORED.matcher(message).find() ? LogEvent.Cat.CONNECTIVITY_RESTORED : null;
    }

    /** First candidate that the employee's allowlist approves, else null (never the raw name). */
    static String ident(Set<String> approved, String... candidates) {
        for (String c : candidates) {
            if (c == null) {
                continue;
            }
            String key = c.toLowerCase(Locale.ROOT);
            if (approved.contains(key)) {
                return key;
            }
        }
        return null;
    }

    private static String unitName(Map<String, Object> f) {
        for (String key : new String[] {"UNIT", "USER_UNIT", "_SYSTEMD_USER_UNIT", "_SYSTEMD_UNIT"}) {
            String v = text(f.get(key));
            if (v != null) {
                int at = v.indexOf('@');
                String base = at > 0 ? v.substring(0, at) : v;
                int dot = base.lastIndexOf('.');
                return dot > 0 ? base.substring(0, dot) : base;
            }
        }
        return null;
    }

    private static Integer priority(Object o) {
        Long n = number(o);
        return n == null ? null : n.intValue();
    }

    private static String text(Object o) {
        return o instanceof String s && !s.isEmpty() && s.length() <= 512 ? s : null;
    }

    /** Binary or oversized messages are not classified. The text is transient. */
    private static String message(Object o) {
        return o instanceof String s && s.length() <= MAX_MESSAGE_CHARS ? s : null;
    }

    private static Long number(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        if (o instanceof String s && s.length() <= 20) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
