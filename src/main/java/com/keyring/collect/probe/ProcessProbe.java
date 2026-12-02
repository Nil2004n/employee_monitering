package com.keyring.collect.probe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The signed-in user's busiest processes: executable name, pid, CPU and
 * resident memory. Command-line arguments, window titles, paths and other
 * users' processes are deliberately not read.
 */
public final class ProcessProbe implements Probe {
    /** One running process as seen by the JVM. */
    public record Proc(long pid, String name, Duration cpu) {}

    private static final int TOP = 15;

    private final Platform platform;
    private final int intervalSec;
    private final Supplier<List<Proc>> source;
    private final LongSupplier nanoTime;
    private Map<Long, Duration> previousCpu = new HashMap<>();
    private long previousAt;

    public ProcessProbe(Platform platform, int intervalSec) {
        this(platform, intervalSec, ProcessProbe::ownProcesses, System::nanoTime);
    }

    ProcessProbe(Platform platform, int intervalSec, Supplier<List<Proc>> source,
                 LongSupplier nanoTime) {
        this.platform = platform;
        this.intervalSec = intervalSec;
        this.source = source;
        this.nanoTime = nanoTime;
    }

    @Override
    public String kind() {
        return "processes";
    }

    @Override
    public int intervalSec() {
        return intervalSec;
    }

    static List<Proc> ownProcesses() {
        Optional<String> me = ProcessHandle.current().info().user();
        List<Proc> out = new ArrayList<>();
        ProcessHandle.allProcesses().forEach(handle -> {
            ProcessHandle.Info info = handle.info();
            if (me.isEmpty() || !me.equals(info.user()) || info.command().isEmpty()) {
                return;
            }
            String command = info.command().get();
            int slash = Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\'));
            out.add(new Proc(handle.pid(), command.substring(slash + 1),
                    info.totalCpuDuration().orElse(null)));
        });
        return out;
    }

    @Override
    public synchronized Result read() {
        List<Proc> processes = source.get();
        if (processes.isEmpty()) {
            return Result.unsupported("the operating system exposes no process information");
        }
        long now = nanoTime.getAsLong();
        long elapsed = previousAt == 0 ? 0 : now - previousAt;
        Map<Long, Long> memory;
        String memoryNote = null;
        try {
            memory = residentBytes(processes);
        } catch (IOException | RuntimeException e) {
            memory = Map.of();
            memoryNote = "memory unavailable: " + e.getMessage();
        }
        Map<Long, Duration> cpuNow = new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Proc p : processes) {
            Double percent = null; // needs two readings of the same process
            Duration before = previousCpu.get(p.pid());
            if (p.cpu() != null) {
                cpuNow.put(p.pid(), p.cpu());
                if (before != null && elapsed > 0 && p.cpu().compareTo(before) >= 0) {
                    percent = Math.round(p.cpu().minus(before).toNanos() * 1000.0 / elapsed) / 10.0;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pid", p.pid());
            row.put("name", p.name());
            row.put("cpu_pct_of_one_core", percent);
            row.put("rss_bytes", memory.get(p.pid()));
            rows.add(row);
        }
        previousCpu = cpuNow;
        previousAt = now;
        rows.sort(Comparator
                .comparingDouble((Map<String, Object> r) -> number(r, "cpu_pct_of_one_core"))
                .thenComparingDouble(r -> number(r, "rss_bytes")).reversed());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("own_process_count", processes.size());
        data.put("top", new ArrayList<>(rows.subList(0, Math.min(TOP, rows.size()))));
        return Result.ok("ProcessHandle", data, memoryNote);
    }

    private static double number(Map<String, Object> row, String key) {
        return row.get(key) instanceof Number n ? n.doubleValue() : -1;
    }

    private Map<Long, Long> residentBytes(List<Proc> processes) throws IOException {
        Map<Long, Long> out = new HashMap<>();
        switch (platform.os()) {
            case LINUX -> {
                for (Proc p : processes) {
                    Path status = platform.root().resolve("proc/" + p.pid() + "/status");
                    try {
                        for (String line : Files.readAllLines(status)) {
                            if (line.startsWith("VmRSS:")) {
                                out.put(p.pid(), Long.parseLong(
                                        line.replaceAll("[^0-9]", "")) * 1024);
                            }
                        }
                    } catch (IOException gone) {
                        // The process ended between listing and reading.
                    }
                }
            }
            case MACOS -> {
                for (String line : platform.run(List.of("ps", "-axo", "pid=,rss="), 10)
                        .text().split("\n")) {
                    String[] f = line.trim().split("\\s+");
                    if (f.length == 2) {
                        out.put(Long.parseLong(f[0]), Long.parseLong(f[1]) * 1024);
                    }
                }
            }
            case WINDOWS -> {
                // "name","pid","session","n","12,345 K" (thousands separator varies)
                for (String line : platform.run(List.of("tasklist", "/fo", "csv", "/nh"), 15)
                        .text().split("\r?\n")) {
                    String[] f = line.split("\",\"");
                    if (f.length == 5) {
                        String digits = f[4].replaceAll("[^0-9]", "");
                        if (!digits.isEmpty()) {
                            out.put(Long.parseLong(f[1]), Long.parseLong(digits) * 1024);
                        }
                    }
                }
            }
            default -> throw new IOException("not supported on this system");
        }
        return out;
    }
}
