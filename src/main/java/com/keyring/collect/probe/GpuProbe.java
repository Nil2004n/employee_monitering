package com.keyring.collect.probe;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GPU utilization and dedicated memory from NVIDIA's {@code nvidia-smi} or the
 * Linux amdgpu driver. Intel, Apple and virtual GPUs report unsupported.
 */
public final class GpuProbe implements Probe {
    private final Platform platform;
    private final int intervalSec;

    public GpuProbe(Platform platform, int intervalSec) {
        this.platform = platform;
        this.intervalSec = intervalSec;
    }

    @Override
    public String kind() {
        return "gpu";
    }

    @Override
    public int intervalSec() {
        return intervalSec;
    }

    @Override
    public Result read() {
        List<Map<String, Object>> gpus = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        String problem = null;
        if (platform.os() == Platform.Os.LINUX || platform.os() == Platform.Os.WINDOWS) {
            try {
                Platform.Output o = platform.run(List.of("nvidia-smi",
                        "--query-gpu=name,utilization.gpu,memory.used,memory.total",
                        "--format=csv,noheader,nounits"), 10);
                if (o.exit() == 0) {
                    for (String line : o.text().split("\r?\n")) {
                        String[] f = line.split(",");
                        if (f.length == 4) {
                            gpus.add(gpu(f[0].trim(), number(f[1]), mib(f[2]), mib(f[3])));
                        }
                    }
                    sources.add("nvidia-smi");
                } else {
                    problem = "nvidia-smi exit " + o.exit();
                }
            } catch (IOException e) {
                // Not installed is the normal case without an NVIDIA GPU.
                if (e.getMessage() != null && e.getMessage().contains("timed out")) {
                    problem = e.getMessage();
                }
            }
        }
        if (platform.os() == Platform.Os.LINUX) {
            amd(gpus, sources);
        }
        if (!gpus.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("gpus", gpus);
            return Result.ok(String.join(", ", sources), data, null);
        }
        return problem != null ? Result.failed("nvidia-smi", problem)
                : Result.unsupported("no supported GPU metric source (NVIDIA or Linux amdgpu); "
                + "Intel, Apple and virtual GPUs are not measured");
    }

    private void amd(List<Map<String, Object>> gpus, List<String> sources) {
        Path drm = platform.root().resolve("sys/class/drm");
        if (!Files.isDirectory(drm)) {
            return;
        }
        try (DirectoryStream<Path> cards = Files.newDirectoryStream(drm, "card[0-9]")) {
            for (Path card : cards) {
                Path device = card.resolve("device");
                Double busy = file(device.resolve("gpu_busy_percent"));
                if (busy == null) {
                    continue;
                }
                Double used = file(device.resolve("mem_info_vram_used"));
                Double total = file(device.resolve("mem_info_vram_total"));
                gpus.add(gpu(card.getFileName().toString(), busy,
                        used == null ? null : used.longValue(),
                        total == null ? null : total.longValue()));
                if (!sources.contains("amdgpu sysfs")) {
                    sources.add("amdgpu sysfs");
                }
            }
        } catch (IOException ignored) {
            // Reported as unsupported when nothing else was found.
        }
    }

    private static Map<String, Object> gpu(String name, Double utilization, Long used, Long total) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("utilization_pct", utilization);
        m.put("vram_used_bytes", used);
        m.put("vram_total_bytes", total);
        return m;
    }

    private static Double file(Path p) {
        try {
            return number(Files.readString(p));
        } catch (IOException e) {
            return null;
        }
    }

    /** Null for "[N/A]" and other non-numbers. */
    private static Double number(String s) {
        try {
            return Double.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long mib(String s) {
        Double v = number(s);
        return v == null ? null : v.longValue() * 1024 * 1024;
    }
}
