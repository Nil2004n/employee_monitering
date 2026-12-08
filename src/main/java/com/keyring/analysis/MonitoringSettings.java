package com.keyring.analysis;

import com.keyring.util.Durable;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The employee's explicit choice to enable log monitoring, stored in the
 * profile. Monitoring is OFF until this file says otherwise, and turning it on
 * records which sources were disclosed. Nothing here is a configuration
 * default that can enable collection silently.
 */
public final class MonitoringSettings {
    public static final String DISCLOSURE_VERSION = "log-monitoring/1";

    /** The version the consent is valid for on THIS operating system: a Windows opt-in never counts on Linux or the other way round. Unchanged on Linux. */
    public static String disclosureVersion() {
        return DISCLOSURE_VERSION + com.keyring.activity.ActivitySettings.osSuffix();
    }

    public record State(boolean enabled, long enabledAtMs, Set<String> sources, String disclosure) {
        public static State off() {
            return new State(false, 0, Set.of(), null);
        }
    }

    private final Path file;
    private long cachedModified = -1;
    private long cachedSize = -1;
    private State cached = State.off();

    public MonitoringSettings(Path home) {
        this.file = home.resolve("monitoring.json");
    }

    public synchronized State load() {
        try {
            if (!Files.isRegularFile(file)) {
                return cached = State.off();
            }
            long m = Files.getLastModifiedTime(file).toMillis();
            long n = Files.size(file);
            if (m == cachedModified && n == cachedSize) {
                return cached;
            }
            JsonIn r = JsonIn.parse(Files.readString(file, StandardCharsets.UTF_8));
            Set<String> sources = new LinkedHashSet<>();
            if (r.get("sources") instanceof List<?> l) {
                l.forEach(o -> sources.add(String.valueOf(o)));
            }
            cached = new State(Boolean.TRUE.equals(r.get("enabled")), r.optLong("enabledAt") == null ? 0 : r.optLong("enabledAt"),
                    sources, r.str("disclosure"));
            cachedModified = m;
            cachedSize = n;
            return cached;
        } catch (IOException | RuntimeException e) {
            return cached = State.off(); // unreadable means off: never collect on a guess
        }
    }

    /** Records consent to the disclosed sources. */
    public synchronized void enable(Set<String> sources, long nowMs) throws IOException {
        write(true, nowMs, sources);
    }

    public synchronized void disable(long nowMs) throws IOException {
        State s = load();
        write(false, s.enabledAtMs(), s.sources());
    }

    private void write(boolean enabled, long at, Set<String> sources) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("enabledAt", at);
        m.put("sources", new TreeSet<>(sources));
        m.put("disclosure", disclosureVersion());
        Durable.write(file, JsonOut.write(m));
        cachedModified = -1;
    }

    /** What the employee is shown before enabling. */
    public static String disclosure(Set<String> sources, Set<String> approvedApps) {
        return disclosure(sources, approvedApps, com.keyring.platform.HostOs.current() == com.keyring.platform.HostOs.WINDOWS);
    }

    static String disclosure(Set<String> sources, Set<String> approvedApps, boolean windows) {
        StringBuilder sb = new StringBuilder();
        sb.append("Log monitoring reads system logs ONLY while a work session is RUNNING, and analyses them on\n")
                .append("this computer. It does not read logs from before you enable it, from breaks, or after clock-out.\n\n")
                .append("Sources: ");
        List<String> names = new java.util.ArrayList<>();
        if (windows) {
            if (sources.contains("user")) {
                names.add("the Windows Application event log");
            }
            if (sources.contains("system")) {
                names.add("the Windows System event log (only if this account can already read it)");
            }
        } else {
            if (sources.contains("user")) {
                names.add("your own user journal");
            }
            if (sources.contains("system")) {
                names.add("the system journal (only if this account can already read it)");
            }
        }
        sb.append(names.isEmpty() ? "none configured" : String.join(", ", names)).append(".\n");
        if (windows) {
            sb.append("They are read with the built-in wevtutil.exe. The Security log is never read and no administrator rights are used.\n")
                    .append("Per event only the time, the event id, the provider, the severity and (for crashes) the application file name\n")
                    .append("are read; the event message text is not kept.\n");
        }
        sb.append("Events looked for: application crashes and restarts, service failures, out-of-memory and\n")
                .append("resource pressure, ").append(windows ? "" : "network connectivity interruptions, ")
                .append("suspend/resume, and error-level entries\n")
                .append("from applications you approved");
        sb.append(approvedApps.isEmpty() ? " (none approved: such entries are only counted).\n"
                : ": " + String.join(", ", new TreeSet<>(approvedApps)) + ".\n");
        sb.append("\nKept and uploaded: counts, categories, severities, approved application names, memory/CPU\n")
                .append("figures and time windows, with explanations. NOT kept or uploaded: log messages, user or\n")
                .append("host names, file paths, URLs, command lines, keystrokes, clipboard, passwords, shell history,\n")
                .append("tokens, browser or document contents.\n\n")
                .append("These indicators describe the device and application, not your work or output. No productivity\n")
                .append("score is produced. You can turn this off at any time.\n");
        return sb.toString();
    }
}
