package com.keyring.analysis;

import com.keyring.activity.AppSources;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Reads new entries from the Windows Event Log (the Application and System logs) with the built-in {@code wevtutil.exe}. EXPERIMENTAL: written and
 * tested with fakes on Linux; the real {@code wevtutil} is exercised only by a Windows-only test on a CI runner.
 *
 * <p>Same contract as the journal source: nothing older than "now" is ever read (the position is an {@code EventRecordID}, and an entry must also be
 * newer than the baseline time), only events that can be one of the supported categories are selected by the query, no message text is kept (an
 * application file name is kept only if the employee approved it), and nothing is done to gain access (no elevation: a standard account can read the
 * Application and System logs; the Security log is never touched).
 */
public final class WindowsEventLogSource implements LogSource {
    public enum Log {
        APPLICATION("Application", "windows-application-log"), SYSTEM("System", "windows-system-log");

        final String channel;
        final String id;

        Log(String channel, String id) {
            this.channel = channel;
            this.id = id;
        }
    }

    /** Runs one bounded command; stderr is never kept (it can contain log text). */
    interface Runner {
        record Result(int exit, String stdout, boolean truncated) {}

        Result run(List<String> command, int maxBytes, long timeoutMs) throws IOException;

        static Runner process() {
            return (command, maxBytes, timeoutMs) -> {
                Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
                byte[] buf;
                boolean truncated = false;
                try (InputStream in = p.getInputStream()) {
                    buf = in.readNBytes(maxBytes);
                    truncated = buf.length >= maxBytes;
                }
                try {
                    if (truncated || !p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                        p.destroyForcibly();
                        if (!truncated) {
                            throw new IOException("timed out");
                        }
                    }
                } catch (InterruptedException e) {
                    p.destroyForcibly();
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
                return new Result(p.isAlive() ? -1 : p.exitValue(), new String(buf, StandardCharsets.UTF_8), truncated);
            };
        }
    }

    static final int MAX_EVENT_CHARS = 16 * 1024;
    static final int MAX_OUTPUT_BYTES = 2 * 1024 * 1024;
    private static final long TIMEOUT_MS = 10_000;
    private static final int ACCESS_DENIED = 5;
    private static final long CLEAR_CHECK_MS = 60_000;

    /** What one poll query selects: errors and criticals, plus the few non-error events that map to a supported category. */
    static final String SELECT = "(Level>=1 and Level<=2)"
            + " or (Provider[@Name='Microsoft-Windows-Kernel-Power'] and EventID=42)"
            + " or (Provider[@Name='Microsoft-Windows-Power-Troubleshooter'] and EventID=1)"
            + " or (Provider[@Name='Microsoft-Windows-Resource-Exhaustion-Detector'] and EventID=2004)";

    private static final Pattern DOTNET_APP = Pattern.compile("(?m)^Application:\\s*([^\\s\\\\/]{1,80}(?:\\.exe)?)\\s*$");

    private final Log log;
    private final String wevtutil;
    private final Runner runner;
    private final Set<String> approved;
    private final LongSupplier wallMs;

    private long lastRecordId;
    private long baselineMs;
    private boolean baselined;
    private long lastClearCheckMs;

    public WindowsEventLogSource(Log log, Set<String> approved) {
        this(log, "wevtutil.exe", Runner.process(), approved, System::currentTimeMillis);
    }

    WindowsEventLogSource(Log log, String wevtutil, Runner runner, Set<String> approved, LongSupplier wallMs) {
        this.log = log;
        this.wevtutil = wevtutil;
        this.runner = runner;
        this.approved = Set.copyOf(approved);
        this.wallMs = wallMs;
    }

    @Override
    public String id() {
        return log.id;
    }

    // ------------------------------------------------------------------ baseline: "now", never older

    @Override
    public SourceHealth baseline() {
        baselined = false;
        Runner.Result r;
        try {
            r = runner.run(List.of(wevtutil, "qe", log.channel, "/c:1", "/rd:true", "/f:xml"), MAX_OUTPUT_BYTES, TIMEOUT_MS);
        } catch (IOException e) {
            return new SourceHealth(SourceHealth.State.UNAVAILABLE, "wevtutil cannot be run on this system");
        }
        SourceHealth refused = refusal(r.exit());
        if (refused != null) {
            return refused;
        }
        List<String> events = split(r.stdout());
        lastRecordId = 0;
        baselineMs = wallMs.getAsLong();
        lastClearCheckMs = baselineMs;
        for (String xml : events) {
            Fields f = parse(xml);
            if (f != null && f.recordId > 0) {
                lastRecordId = f.recordId;
                baselineMs = Math.max(baselineMs, f.atMs);
                break;
            }
        }
        baselined = true;
        return events.isEmpty() ? new SourceHealth(SourceHealth.State.OK, "readable (empty log)") : SourceHealth.ok();
    }

    private static SourceHealth refusal(int exit) {
        if (exit == 0) {
            return null;
        }
        if (exit == ACCESS_DENIED) {
            return new SourceHealth(SourceHealth.State.PERMISSION_DENIED,
                    "this account cannot read that log; no privileges were requested");
        }
        return new SourceHealth(SourceHealth.State.UNAVAILABLE, "wevtutil failed (exit " + exit + ")");
    }

    @Override
    public SourceHealth skipToTail() {
        return baseline();
    }

    // ------------------------------------------------------------------ poll

    @Override
    public Poll poll(int maxEntries) {
        if (!baselined) {
            SourceHealth h = baseline();
            if (h.state() != SourceHealth.State.OK) {
                return Poll.empty(h);
            }
        }
        String query = "*[System[(EventRecordID>" + lastRecordId + ") and (" + SELECT + ")]]";
        Runner.Result r;
        try {
            r = runner.run(List.of(wevtutil, "qe", log.channel, "/q:" + query, "/c:" + maxEntries, "/f:xml"), MAX_OUTPUT_BYTES, TIMEOUT_MS);
        } catch (IOException e) {
            return Poll.empty(new SourceHealth(SourceHealth.State.UNAVAILABLE, "wevtutil cannot be run on this system"));
        }
        SourceHealth refused = refusal(r.exit());
        if (refused != null) {
            return Poll.empty(refused);
        }
        Poll p = parseBatch(split(r.stdout()), maxEntries, r.truncated());
        if (p.events().isEmpty() && p.next() == null && !p.cursorReset()) {
            Poll cleared = detectClear();
            if (cleared != null) {
                return cleared;
            }
        }
        return p;
    }

    private Poll parseBatch(List<String> chunks, int maxEntries, boolean outputCut) {
        List<LogEvent> events = new ArrayList<>();
        int filtered = 0, malformed = 0, oversize = 0, stale = 0;
        long next = -1;
        boolean lost = false;
        for (String xml : chunks) {
            if (xml.length() > MAX_EVENT_CHARS) {
                oversize++;
                lost = true; // cannot read its record id: cannot step past it
                break;
            }
            Fields f = parse(xml);
            if (f == null || f.recordId <= 0) {
                malformed++;
                lost = true;
                break;
            }
            next = Math.max(next, f.recordId);
            if (f.recordId <= lastRecordId || f.atMs < baselineMs) {
                stale++;
                continue;
            }
            LogEvent e = classify(f);
            if (e == null) {
                filtered++;
            } else {
                events.add(e);
            }
        }
        if (lost) {
            baseline();
            return new Poll(events, null, filtered, malformed, oversize, stale, false, true,
                    new SourceHealth(SourceHealth.State.DEGRADED, "an unreadable entry; reset to now"));
        }
        boolean degraded = stale > 0 || malformed > 0 || oversize > 0;
        return new Poll(events, next < 0 ? null : Long.toString(next), filtered, malformed, oversize, stale,
                outputCut || chunks.size() >= maxEntries,
                false, degraded ? new SourceHealth(SourceHealth.State.DEGRADED, "some entries were skipped") : SourceHealth.ok());
    }

    /** A cleared log starts numbering again from 1, so a remembered position above its newest record would hide everything new. Checked at most once a minute. */
    private Poll detectClear() {
        long now = wallMs.getAsLong();
        if (now - lastClearCheckMs < CLEAR_CHECK_MS) {
            return null;
        }
        lastClearCheckMs = now;
        try {
            Runner.Result r = runner.run(List.of(wevtutil, "qe", log.channel, "/c:1", "/rd:true", "/f:xml"), MAX_OUTPUT_BYTES, TIMEOUT_MS);
            if (r.exit() != 0) {
                return null;
            }
            List<String> newest = split(r.stdout());
            long newestId = 0;
            if (!newest.isEmpty()) {
                Fields f = parse(newest.get(0));
                newestId = f == null ? 0 : f.recordId;
            }
            if (newestId < lastRecordId) {
                baseline();
                return new Poll(List.of(), null, 0, 0, 0, 0, false, true,
                        new SourceHealth(SourceHealth.State.DEGRADED, "the log was cleared; reset to now"));
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    @Override
    public String position() {
        return Long.toString(lastRecordId);
    }

    @Override
    public void restore(String position) {
        try {
            lastRecordId = Long.parseLong(position);
        } catch (RuntimeException e) {
            // keep the current position
        }
    }

    @Override
    public void commit(Poll poll) {
        if (poll.next() != null) {
            try {
                lastRecordId = Math.max(lastRecordId, Long.parseLong(poll.next()));
            } catch (NumberFormatException ignored) {
                // never advance on a value that is not a record id
            }
        }
    }

    // ------------------------------------------------------------------ one event

    /** The only values read from an event. No message text is retained anywhere. */
    record Fields(long recordId, long atMs, String provider, int eventId, int level, String firstData) {}

    /** wevtutil prints events one after another (one line each, or run together): split on the closing tag. */
    static List<String> split(String stdout) {
        List<String> out = new ArrayList<>();
        int from = 0;
        while (true) {
            int end = stdout.indexOf("</Event>", from);
            if (end < 0) {
                break;
            }
            String chunk = stdout.substring(from, end + "</Event>".length()).strip();
            if (!chunk.isEmpty()) {
                out.add(chunk);
            }
            from = end + "</Event>".length();
        }
        return out;
    }

    static Fields parse(String xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            Document d = b.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            Element sys = first(d.getDocumentElement(), "System");
            if (sys == null) {
                return null;
            }
            Element provider = first(sys, "Provider");
            Element time = first(sys, "TimeCreated");
            if (provider == null || time == null) {
                return null;
            }
            long recordId = Long.parseLong(text(first(sys, "EventRecordID")).trim());
            int eventId = Integer.parseInt(text(first(sys, "EventID")).trim());
            Element lvl = first(sys, "Level");
            int level = lvl == null ? 4 : Integer.parseInt(text(lvl).trim());
            long atMs = Instant.parse(time.getAttribute("SystemTime")).toEpochMilli();
            String data = null;
            Element ed = first(d.getDocumentElement(), "EventData");
            if (ed != null) {
                NodeList list = ed.getElementsByTagName("Data");
                if (list.getLength() > 0) {
                    String t = list.item(0).getTextContent();
                    data = t == null || t.length() > 1024 ? null : t;
                }
            }
            return new Fields(recordId, atMs, provider.getAttribute("Name"), eventId, level, data);
        } catch (Exception e) {
            return null;
        }
    }

    private static Element first(Element parent, String tag) {
        NodeList l = parent.getElementsByTagName(tag);
        return l.getLength() == 0 ? null : (Element) l.item(0);
    }

    private static String text(Element e) {
        return e == null ? "" : e.getTextContent();
    }

    /** At most one {@link LogEvent} per entry; null when it is not one of the supported categories. */
    LogEvent classify(Fields f) {
        String src = log.id;
        String dedup = src + "|" + f.recordId;
        String p = f.provider;
        int id = f.eventId;
        if ("Application Error".equals(p) && id == 1000) {
            return crash(src, f, ident(f.firstData), dedup);
        }
        if (".NET Runtime".equals(p) && id == 1026) {
            Matcher m = f.firstData == null ? null : DOTNET_APP.matcher(f.firstData);
            return crash(src, f, ident(m != null && m.find() ? m.group(1) : null), dedup);
        }
        if ("Windows Error Reporting".equals(p) && id == 1001) {
            return null; // the same crash is already logged by Application Error
        }
        if ("Application Hang".equals(p) && id == 1002) {
            String who = ident(f.firstData);
            return who == null ? ev(src, f, LogEvent.Cat.OTHER_ERROR, "error", null, null, dedup)
                    : ev(src, f, LogEvent.Cat.APP_ERROR, "error", who, (long) f.level, dedup);
        }
        if ("Service Control Manager".equals(p) && (id == 7031 || id == 7034 || id == 7023 || id == 7000 || id == 7001)) {
            return ev(src, f, LogEvent.Cat.SERVICE_FAILURE, "error", ident(f.firstData), null, dedup);
        }
        if ("Microsoft-Windows-Kernel-Power".equals(p) && id == 42) {
            return ev(src, f, LogEvent.Cat.SYSTEM_SLEEP, "info", null, null, dedup);
        }
        if ("Microsoft-Windows-Power-Troubleshooter".equals(p) && id == 1) {
            return ev(src, f, LogEvent.Cat.SYSTEM_RESUME, "info", null, null, dedup);
        }
        if ("Microsoft-Windows-Resource-Exhaustion-Detector".equals(p) && id == 2004) {
            return ev(src, f, LogEvent.Cat.RESOURCE_PRESSURE, "warning", null, null, "oom|" + f.atMs / 1000);
        }
        if (f.level >= 1 && f.level <= 2) {
            String who = ident(p);
            String sev = f.level == 1 ? "critical" : "error";
            return who == null ? ev(src, f, LogEvent.Cat.OTHER_ERROR, sev, null, null, dedup)
                    : ev(src, f, LogEvent.Cat.APP_ERROR, sev, who, (long) f.level, dedup);
        }
        return null;
    }

    private LogEvent crash(String src, Fields f, String who, String dedup) {
        return ev(src, f, LogEvent.Cat.APP_CRASH, "error", who, null, "crash|" + who + "|" + f.atMs / 1000);
    }

    private static LogEvent ev(String src, Fields f, String category, String severity, String who, Long value, String dedup) {
        return new LogEvent(f.atMs, src, category, severity, who, value, dedup);
    }

    /** The application name only if the employee's allowlist approves it (else null: never the raw name). */
    private String ident(String raw) {
        String n = AppSources.normalize(raw);
        return n == null ? null : JournalEntryParser.ident(approved, n);
    }

    @Override
    public String toString() {
        return "WindowsEventLogSource[" + log.channel + " after record " + lastRecordId + "]";
    }
}
