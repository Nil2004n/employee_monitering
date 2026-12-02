package com.keyring.analysis;

import com.keyring.util.JsonOut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic journal entries and a scripted journalctl. No real logs are used anywhere. */
final class Fx {
    static final String BOOT = "d07b2cdac7e94b6eb70e34e0296fd122";
    /** Strings that must never appear in anything stored, uploaded or shown. */
    static final String[] CANARIES = {"hunter2", "/home/alice/secret", "alice", "token=abc123", "kali-laptop", "10.1.2.3"};

    private Fx() {}

    static String cursor(int seq) {
        return String.format("s=1fbc10aea57541c987ea818237f4a967;i=%x;b=%s;m=%x;t=%x;x=1", seq, BOOT, 1_000_000L + seq * 1000L, 5L);
    }

    /** A journal entry as journalctl -o json would print it (plus fields we never request). */
    static Map<String, Object> entry(int seq, long atMs, Map<String, Object> fields) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("__CURSOR", cursor(seq));
        m.put("__REALTIME_TIMESTAMP", Long.toString(atMs * 1000));
        m.put("__MONOTONIC_TIMESTAMP", Long.toString(1_000_000L + seq * 1000L));
        m.put("_BOOT_ID", BOOT);
        m.putAll(fields);
        // Present in a real journal; must be ignored.
        m.put("_HOSTNAME", "kali-laptop");
        m.put("_EXE", "/home/alice/bin/tool");
        m.put("_CMDLINE", "tool --password hunter2");
        m.put("_UID", "1000");
        return m;
    }

    static Map<String, Object> f(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static int pids = 100;

    static Map<String, Object> crash(String comm) {
        return f("MESSAGE_ID", JournalEntryParser.COREDUMP, "COREDUMP_COMM", comm, "PRIORITY", "2",
                "COREDUMP_PID", Integer.toString(pids++),
                "MESSAGE", "Process 99 (" + comm + ") of user 1000 dumped core. /home/alice/secret token=abc123");
    }

    static Map<String, Object> appError(String ident) {
        return f("PRIORITY", "3", "SYSLOG_IDENTIFIER", ident,
                "MESSAGE", "failed to open /home/alice/secret.txt password=hunter2 https://10.1.2.3/x?token=abc123");
    }

    /** A scripted journalctl: serves a list of entries by cursor like the real one. */
    static final class FakeJournal implements JournalRunner {
        final List<Map<String, Object>> entries = new ArrayList<>();
        final List<List<String>> commands = new ArrayList<>();
        Problem problem = Problem.NONE;
        boolean missing;
        boolean noCursorOnBaseline;
        boolean replayUnknownCursor; // like the real journal: an unmatched cursor replays old entries
        List<Map<String, Object>> replayEntries = List.of();
        List<Line> rawOverride;

        int tailSeq() {
            return entries.isEmpty() ? 0 : Integer.parseInt(String.valueOf(entries.get(entries.size() - 1).get("__SEQ")));
        }

        void add(Map<String, Object> e) {
            e.put("__SEQ", Integer.toString(entries.size() + 1)); // test-only bookkeeping, removed on output
            entries.add(e);
        }

        @Override
        public Output run(List<String> command, int maxLines, int maxLineBytes, long timeoutMs) throws java.io.IOException {
            commands.add(command);
            if (missing) {
                throw new java.io.IOException("Cannot run program");
            }
            if (problem != Problem.NONE) {
                return new Output(1, List.of(), false, problem);
            }
            if (command.contains("--show-cursor")) {
                if (noCursorOnBaseline) {
                    return new Output(0, List.of(), false, Problem.NONE);
                }
                int seq = tailSeq();
                return new Output(0, List.of(new Line("-- cursor: " + cursor(seq), false, null)), false, Problem.NONE);
            }
            if (rawOverride != null) {
                return new Output(0, rawOverride, false, Problem.NONE);
            }
            String after = command.stream().filter(a -> a.startsWith("--after-cursor=")).map(a -> a.substring(15)).findFirst().orElse(null);
            List<Map<String, Object>> source = entries;
            int from = 0;
            if (after != null) {
                if (after.equals("garbage")) {
                    return new Output(1, List.of(), false, Problem.SEEK_FAILED);
                }
                int idx = -1;
                for (int i = 0; i < entries.size(); i++) {
                    if (cursor(Integer.parseInt((String) entries.get(i).get("__SEQ"))).equals(after)) {
                        idx = i;
                    }
                }
                if (idx >= 0) {
                    from = idx + 1;
                } else if (replayUnknownCursor) {
                    source = replayEntries;
                }
            }
            List<Line> lines = new ArrayList<>();
            boolean truncated = false;
            for (int i = from; i < source.size(); i++) {
                if (lines.size() >= maxLines) {
                    truncated = true;
                    break;
                }
                Map<String, Object> e = new LinkedHashMap<>(source.get(i));
                e.remove("__SEQ");
                lines.add(new Line(JsonOut.write(e), false, null));
            }
            return new Output(0, lines, truncated, Problem.NONE);
        }
    }

    static JournalSource source(FakeJournal j, Set<String> approved) {
        return new JournalSource(JournalSource.Scope.USER, "journalctl", approved, j, () -> 1_796_000_000_000L);
    }
}
