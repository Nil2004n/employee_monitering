package com.keyring.activity;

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
 * The employee's explicit choice to enable work-activity monitoring (idle time and input activity level;
 * later increments add application and domain usage under their own feature names). OFF until the file
 * says otherwise; unreadable means off; consent is valid only for the exact disclosure version it was
 * given for, so a changed disclosure asks again.
 */
public final class ActivitySettings {
    public static final String DISCLOSURE_VERSION = "work-activity/1";
    public static final String FEATURE_IDLE = "idle";

    public record State(boolean enabled, long enabledAtMs, Set<String> features, String disclosure) {
        public static State off() {
            return new State(false, 0, Set.of(), null);
        }

        /** True only when enabled for this feature under the current disclosure text. */
        public boolean allows(String feature) {
            return enabled && features.contains(feature) && DISCLOSURE_VERSION.equals(disclosure);
        }
    }

    private final Path file;

    public ActivitySettings(Path home) {
        this.file = home.resolve("activity.json");
    }

    public synchronized State load() {
        try {
            if (!Files.isRegularFile(file)) {
                return State.off();
            }
            JsonIn r = JsonIn.parse(Files.readString(file, StandardCharsets.UTF_8));
            Set<String> features = new LinkedHashSet<>();
            if (r.get("features") instanceof List<?> l) {
                l.forEach(o -> features.add(String.valueOf(o)));
            }
            Long at = r.optLong("enabledAt");
            return new State(Boolean.TRUE.equals(r.get("enabled")), at == null ? 0 : at, features, r.str("disclosure"));
        } catch (IOException | RuntimeException e) {
            return State.off();
        }
    }

    public synchronized void enable(Set<String> features, long nowMs) throws IOException {
        write(true, nowMs, features);
    }

    public synchronized void disable() throws IOException {
        State s = load();
        write(false, s.enabledAtMs(), s.features());
    }

    private void write(boolean enabled, long at, Set<String> features) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("enabledAt", at);
        m.put("features", new TreeSet<>(features));
        m.put("disclosure", DISCLOSURE_VERSION);
        Durable.write(file, JsonOut.write(m));
    }

    /** What the employee is shown before enabling; lists exactly what is and is not collected. */
    public static String disclosure(int idleThresholdSec, String idleSourceName) {
        return "Work-activity monitoring measures, ONLY while a work session is RUNNING, whether you were using\n"
                + "the keyboard or pointer. It is not active before you enable it, during breaks, or after clock-out,\n"
                + "and nothing is back-filled.\n\n"
                + "Collected, per minute: seconds active, seconds idle (no input for " + idleThresholdSec + " seconds or more),\n"
                + "seconds the idle-time source could not be read, and a coarse input-activity level (none, low,\n"
                + "moderate, high). The only input read is \"time since the last input\" from " + idleSourceName + ".\n\n"
                + "NOT collected: which keys, what you typed, clipboard, passwords, pointer positions or paths,\n"
                + "application or window names, web addresses, page contents, or screen contents. No input events\n"
                + "are counted or logged.\n\n"
                + "When the source is unsupported, denied or fails, that time is reported as unknown; it is never\n"
                + "treated as idleness. Results stay encrypted on this computer and upload after clock-out. They are\n"
                + "device-reported and editable by you; they are not tamper-proof. You can turn this off at any time.\n";
    }
}
