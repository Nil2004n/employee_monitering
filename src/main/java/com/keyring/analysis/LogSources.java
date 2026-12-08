package com.keyring.analysis;

import com.keyring.auth.SupabaseConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Builds the log sources for the operating system and the employee's configuration. */
public final class LogSources {
    private LogSources() {}

    public static Set<String> configuredSources(SupabaseConfig config) {
        return config == null ? Set.of("user") : config.logSources();
    }

    public static Set<String> approvedApps(SupabaseConfig config) {
        return config == null ? Set.of() : config.approvedApps();
    }

    /** The text shown before monitoring can be enabled, for this configuration. */
    public static String disclosure(SupabaseConfig config) {
        return MonitoringSettings.disclosure(configuredSources(config), approvedApps(config));
    }

    public static AnalysisWorker.SourceFactory forConfig(SupabaseConfig config) {
        return names -> {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.startsWith("windows")) {
                // EXPERIMENTAL (refused unless the experimental switch is on): "user" reads the Windows Application log, "system" the System log.
                List<LogSource> win = new ArrayList<>();
                if (names.contains("user")) {
                    win.add(new WindowsEventLogSource(WindowsEventLogSource.Log.APPLICATION, approvedApps(config)));
                }
                if (names.contains("system")) {
                    win.add(new WindowsEventLogSource(WindowsEventLogSource.Log.SYSTEM, approvedApps(config)));
                }
                return win;
            }
            if (os.startsWith("mac")) {
                return List.of(new Unsupported("macos-unified-log"));
            }
            String journalctl = config == null ? "journalctl" : config.journalctl();
            List<LogSource> sources = new ArrayList<>();
            if (names.contains("user")) {
                sources.add(new JournalSource(JournalSource.Scope.USER, journalctl, approvedApps(config)));
            }
            if (names.contains("system")) {
                sources.add(new JournalSource(JournalSource.Scope.SYSTEM, journalctl, approvedApps(config)));
            }
            return sources;
        };
    }

    /** A source that is defined but not implemented: it reports so and never pretends to read. */
    static final class Unsupported implements LogSource {
        private final String id;

        Unsupported(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public SourceHealth baseline() {
            return new SourceHealth(SourceHealth.State.UNAVAILABLE,
                    "not supported on this operating system yet (not implemented or tested)");
        }

        @Override
        public Poll poll(int maxEntries) {
            return Poll.empty(baseline());
        }

        @Override
        public void commit(Poll poll) {
        }

        @Override
        public String position() {
            return null;
        }

        @Override
        public void restore(String position) {
        }

        @Override
        public SourceHealth skipToTail() {
            return baseline();
        }
    }
}
