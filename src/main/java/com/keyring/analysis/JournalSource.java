package com.keyring.analysis;

import com.keyring.auth.AuthException;
import com.keyring.auth.Json;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads new entries from the systemd journal with {@code journalctl}.
 *
 * <ul>
 *   <li>{@link Scope#USER}: the signed-in user's own journal ({@code --user}).</li>
 *   <li>{@link Scope#SYSTEM}: the system journal ({@code --system}), only when the
 *       employee configured it, and only if the account can already read it.
 *       Nothing is done to gain access: no sudo, no group changes.</li>
 * </ul>
 * Only an allowlist of fields is requested, and only entries that can be one of
 * the supported event categories are selected by the query.
 */
public final class JournalSource implements LogSource {
    public enum Scope {
        USER("--user", "user-journal"), SYSTEM("--system", "system-journal");

        final String flag;
        final String id;

        Scope(String flag, String id) {
            this.flag = flag;
            this.id = id;
        }
    }

    static final int MAX_LINE_BYTES = 16 * 1024;
    private static final long TIMEOUT_MS = 5_000;
    private static final Pattern CURSOR_OK = Pattern.compile("[A-Za-z0-9=;_\\-]{1,200}");
    private static final Pattern BASELINE = Pattern.compile("(?m)^-- cursor: ([A-Za-z0-9=;_\\-]{1,200})$");
    private static final Pattern BOOT_IN_CURSOR = Pattern.compile("(?:^|;)b=([0-9a-f]{32})(?:;|$)");
    private static final Pattern MONO_IN_CURSOR = Pattern.compile("(?:^|;)m=([0-9a-f]{1,16})(?:;|$)");

    private final Scope scope;
    private final String journalctl;
    private final JournalRunner runner;
    private final Set<String> approved;
    private final java.util.function.LongSupplier wallMs;

    private String cursor;        // committed position, or null before baseline
    private String baselineBoot;  // boot of the baseline; entries from another boot are stale
    private long baselineMonoUs;  // entries older than this (same boot) are stale
    private long sinceEpochSec;   // fallback when the journal gave no cursor
    private boolean baselined;

    public JournalSource(Scope scope, String journalctl, Set<String> approved) {
        this(scope, journalctl, approved, JournalRunner.process(), System::currentTimeMillis);
    }

    JournalSource(Scope scope, String journalctl, Set<String> approved, JournalRunner runner,
                  java.util.function.LongSupplier wallMs) {
        this.scope = scope;
        this.journalctl = journalctl;
        this.approved = Set.copyOf(approved);
        this.runner = runner;
        this.wallMs = wallMs;
    }

    @Override
    public String id() {
        return scope.id;
    }

    @Override
    public SourceHealth baseline() {
        baselined = false;
        cursor = null;
        baselineBoot = null;
        baselineMonoUs = 0;
        JournalRunner.Output out;
        try {
            out = runner.run(List.of(journalctl, scope.flag, "--no-pager", "-n", "0", "--show-cursor",
                    "-o", "cat"), 4, 512, TIMEOUT_MS);
        } catch (IOException e) {
            return new SourceHealth(SourceHealth.State.UNAVAILABLE, "journalctl cannot be run on this system");
        }
        SourceHealth refused = refusal(out.problem(), out.exit());
        if (refused != null) {
            return refused;
        }
        for (JournalRunner.Line line : out.lines()) {
            Matcher m = line.text() == null ? null : BASELINE.matcher(line.text());
            if (m != null && m.find()) {
                cursor = m.group(1);
                Matcher boot = BOOT_IN_CURSOR.matcher(cursor);
                Matcher mono = MONO_IN_CURSOR.matcher(cursor);
                baselineBoot = boot.find() ? boot.group(1) : null;
                baselineMonoUs = mono.find() ? Long.parseLong(mono.group(1), 16) : 0;
                baselined = true;
                return SourceHealth.ok();
            }
        }
        // An empty journal gives no cursor: fall back to "since now" with a wall-clock guard.
        sinceEpochSec = wallMs.getAsLong() / 1000;
        baselined = true;
        return new SourceHealth(SourceHealth.State.OK, "readable (empty journal)");
    }

    private static SourceHealth refusal(JournalRunner.Problem problem, int exit) {
        return switch (problem) {
            case PERMISSION -> new SourceHealth(SourceHealth.State.PERMISSION_DENIED,
                    "this account cannot read that journal; no privileges were requested");
            case TIMEOUT -> new SourceHealth(SourceHealth.State.DEGRADED, "journalctl timed out");
            case SEEK_FAILED, OTHER -> new SourceHealth(SourceHealth.State.UNAVAILABLE,
                    "journalctl failed (exit " + exit + ")");
            default -> null;
        };
    }

    @Override
    public SourceHealth skipToTail() {
        return baseline();
    }

    @Override
    public Poll poll(int maxEntries) {
        if (!baselined) {
            SourceHealth h = baseline();
            if (h.state() != SourceHealth.State.OK) {
                return Poll.empty(h);
            }
        }
        List<String> cmd = new ArrayList<>(List.of(journalctl, scope.flag, "--no-pager", "-o", "json",
                "--output-fields=" + JournalEntryParser.FIELDS));
        if (cursor != null) {
            if (!CURSOR_OK.matcher(cursor).matches()) {
                return reset("cursor was invalid");
            }
            cmd.add("--after-cursor=" + cursor);
        } else {
            cmd.add("--since=@" + sinceEpochSec);
        }
        cmd.addAll(matches());
        JournalRunner.Output out;
        try {
            out = runner.run(cmd, maxEntries, MAX_LINE_BYTES, TIMEOUT_MS);
        } catch (IOException e) {
            return Poll.empty(new SourceHealth(SourceHealth.State.UNAVAILABLE,
                    "journalctl cannot be run on this system"));
        }
        if (out.problem() == JournalRunner.Problem.SEEK_FAILED) {
            return reset("cursor was invalid");
        }
        SourceHealth refused = refusal(out.problem(), out.exit());
        if (refused != null) {
            return Poll.empty(refused);
        }
        return parse(out);
    }

    private Poll reset(String why) {
        SourceHealth h = baseline();
        return new Poll(List.of(), null, 0, 0, 0, 0, false, true,
                h.state() == SourceHealth.State.OK ? new SourceHealth(SourceHealth.State.DEGRADED, why + "; reset to now") : h);
    }

    private Poll parse(JournalRunner.Output out) {
        List<LogEvent> events = new ArrayList<>();
        int filtered = 0, malformed = 0, oversize = 0, stale = 0;
        String next = null;
        boolean lost = false;
        for (JournalRunner.Line line : out.lines()) {
            if (line.oversize()) {
                oversize++;
                if (line.cursor() != null) {
                    next = line.cursor();
                } else {
                    lost = true; // cannot step past it: restart from "now"
                    break;
                }
                continue;
            }
            Map<String, Object> fields;
            try {
                fields = Json.obj(Json.parse(line.text()), "entry");
            } catch (AuthException | RuntimeException e) {
                malformed++;
                Matcher m = CURSOR_IN_TEXT.matcher(line.text());
                if (m.find()) {
                    next = m.group(1);
                    continue;
                }
                lost = true;
                break;
            }
            JournalEntryParser.Parsed p = JournalEntryParser.parse(fields, scope.id, approved);
            if (p.cursor() != null && CURSOR_OK.matcher(p.cursor()).matches()) {
                next = p.cursor();
            }
            if (p.outcome() == JournalEntryParser.Outcome.MALFORMED) {
                malformed++;
                continue;
            }
            if (isStale(p, fields)) {
                stale++;
                continue;
            }
            if (p.outcome() == JournalEntryParser.Outcome.FILTERED) {
                filtered++;
            } else {
                events.add(p.event());
            }
        }
        if (lost) {
            SourceHealth h = baseline();
            return new Poll(events, null, filtered, malformed, oversize, stale, false, true,
                    new SourceHealth(SourceHealth.State.DEGRADED, "an unreadable entry; reset to now"));
        }
        boolean degraded = stale > 0 || malformed > 0 || oversize > 0;
        SourceHealth health = degraded
                ? new SourceHealth(SourceHealth.State.DEGRADED, "some entries were skipped") : SourceHealth.ok();
        return new Poll(events, next, filtered, malformed, oversize, stale, out.truncated(), false, health);
    }

    private static final Pattern CURSOR_IN_TEXT = Pattern.compile("\"__CURSOR\"\\s*:\\s*\"([A-Za-z0-9=;_\\-]{1,200})\"");

    /**
     * Replay protection (strictly newer than the baseline entry). A cursor that the journal cannot match positions the
     * read somewhere earlier, so an entry is accepted only if it is provably
     * newer than the baseline: same boot and a later monotonic time, or (when
     * the journal had no cursor) a later wall-clock time.
     */
    private boolean isStale(JournalEntryParser.Parsed p, Map<String, Object> fields) {
        if (baselineBoot != null) {
            return !baselineBoot.equals(p.boot()) || p.monotonicUs() <= baselineMonoUs;
        }
        Object rt = fields.get("__REALTIME_TIMESTAMP");
        try {
            long ms = Long.parseLong(String.valueOf(rt)) / 1000;
            return ms < sinceEpochSec * 1000;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    @Override
    public String position() {
        return cursor;
    }

    @Override
    public void restore(String position) {
        cursor = position;
    }

    @Override
    public void commit(Poll poll) {
        if (poll.next() != null) {
            cursor = poll.next();
        }
    }

    /** The query: entries that can be one of the supported categories, and nothing else. */
    private List<String> matches() {
        List<String> m = new ArrayList<>();
        for (String id : JournalEntryParser.MESSAGE_IDS) {
            m.add("MESSAGE_ID=" + id);
        }
        m.add("+");
        for (int p = 0; p <= 3; p++) {
            m.add("PRIORITY=" + p);
        }
        if (scope == Scope.SYSTEM) {
            m.add("+");
            m.add("SYSLOG_IDENTIFIER=NetworkManager");
            m.add("SYSLOG_IDENTIFIER=systemd-networkd");
        }
        return m;
    }

    @Override
    public String toString() {
        return "JournalSource[" + scope.id + " since " + Instant.ofEpochSecond(sinceEpochSec) + "]";
    }
}
