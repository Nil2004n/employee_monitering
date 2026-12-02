package com.keyring.collect.probe;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cumulative interface byte counters (since the counter's last reset), and on
 * Linux the number of established TCP connections per own process. No packet
 * contents, addresses, host names or ports are recorded. Per-process byte
 * counts need privileged capture and are not collected.
 */
public final class NetworkProbe implements Probe {
    private static final Pattern SOCKET = Pattern.compile("socket:\\[(\\d+)]");

    private final Platform platform;
    private final int intervalSec;

    public NetworkProbe(Platform platform, int intervalSec) {
        this.platform = platform;
        this.intervalSec = intervalSec;
    }

    @Override
    public String kind() {
        return "network";
    }

    @Override
    public int intervalSec() {
        return intervalSec;
    }

    @Override
    public Result read() {
        try {
            return switch (platform.os()) {
                case LINUX -> linux();
                case MACOS -> mac(platform.run(List.of("netstat", "-ibn"), 10));
                case WINDOWS -> windows(platform.run(List.of("netstat", "-e"), 10));
                default -> Result.unsupported("no network counter source on this system");
            };
        } catch (IOException | RuntimeException e) {
            return Result.failed(null, "network counters failed: " + e.getMessage());
        }
    }

    private static Map<String, Object> iface(String name, long rx, long tx) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("rx_bytes_total", rx);
        m.put("tx_bytes_total", tx);
        return m;
    }

    private Result linux() throws IOException {
        List<Map<String, Object>> interfaces = new ArrayList<>();
        for (String line : Files.readAllLines(platform.root().resolve("proc/net/dev"))) {
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = line.substring(0, colon).trim();
            String[] f = line.substring(colon + 1).trim().split("\\s+");
            if (!"lo".equals(name) && f.length >= 9) {
                interfaces.add(iface(name, Long.parseLong(f[0]), Long.parseLong(f[8])));
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("interfaces", interfaces);
        String limitation = "per-process byte counts are not available without privileges";
        try {
            data.put("established_tcp_by_process", connectionsByProcess());
        } catch (IOException e) {
            limitation += "; connection attribution failed: " + e.getMessage();
        }
        return Result.ok("/proc/net/dev", data, limitation);
    }

    private List<Map<String, Object>> connectionsByProcess() throws IOException {
        Set<String> established = new HashSet<>();
        for (String table : new String[] {"proc/net/tcp", "proc/net/tcp6"}) {
            Path p = platform.root().resolve(table);
            if (!Files.isRegularFile(p)) {
                continue;
            }
            for (String line : Files.readAllLines(p)) {
                String[] f = line.trim().split("\\s+");
                if (f.length > 9 && "01".equals(f[3])) {
                    established.add(f[9]); // socket inode; addresses are discarded
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try (DirectoryStream<Path> processes = Files.newDirectoryStream(
                platform.root().resolve("proc"), "[0-9]*")) {
            for (Path process : processes) {
                int count = 0;
                // Only the user's own descriptors are readable; others are skipped.
                try (DirectoryStream<Path> fds = Files.newDirectoryStream(process.resolve("fd"))) {
                    for (Path fd : fds) {
                        try {
                            Matcher m = SOCKET.matcher(Files.readSymbolicLink(fd).toString());
                            if (m.matches() && established.contains(m.group(1))) {
                                count++;
                            }
                        } catch (IOException | UnsupportedOperationException closed) {
                            // Descriptor vanished.
                        }
                    }
                } catch (IOException notOurs) {
                    continue;
                }
                if (count > 0) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("pid", Long.parseLong(process.getFileName().toString()));
                    row.put("name", Files.readString(process.resolve("comm")).strip());
                    row.put("connections", count);
                    out.add(row);
                }
            }
        }
        return out;
    }

    static Result mac(Platform.Output o) {
        if (o.exit() != 0) {
            return Result.failed("netstat -ibn", "netstat exit " + o.exit());
        }
        List<Map<String, Object>> interfaces = new ArrayList<>();
        for (String line : o.text().split("\n")) {
            String[] f = line.trim().split("\\s+");
            // Link-level rows only: Name Mtu <Link#n> [Address] Ipkts Ierrs Ibytes Opkts Oerrs Obytes Coll
            if (f.length >= 10 && f[2].startsWith("<Link#") && !f[0].startsWith("lo")) {
                int n = f.length;
                interfaces.add(iface(f[0].replace("*", ""), Long.parseLong(f[n - 5]),
                        Long.parseLong(f[n - 2])));
            }
        }
        if (interfaces.isEmpty()) {
            return Result.failed("netstat -ibn", "unrecognized netstat output");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("interfaces", interfaces);
        return Result.ok("netstat -ibn", data, "per-process attribution not collected on macOS");
    }

    static Result windows(Platform.Output o) {
        if (o.exit() != 0) {
            return Result.failed("netstat -e", "netstat exit " + o.exit());
        }
        // Labels are localized; the first row holding two numbers is the byte row.
        Matcher m = Pattern.compile("(?m)^\\D*?\\s(\\d+)\\s+(\\d+)\\s*$").matcher(o.text());
        if (!m.find()) {
            return Result.failed("netstat -e", "unrecognized netstat output");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("interfaces", List.of(iface("all", Long.parseLong(m.group(1)),
                Long.parseLong(m.group(2)))));
        return Result.ok("netstat -e", data, "totals for all interfaces; the Windows counter "
                + "may wrap at 4 GiB; no per-process attribution");
    }
}
