package com.keyring.collect.probe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Parsers and status mapping against recorded formats; not real platforms. */
class ProbeTest {
    @TempDir
    Path root;

    private Platform platform(Platform.Os os, String output, int exit) {
        return new Platform() {
            @Override
            public Os os() {
                return os;
            }

            @Override
            public Path root() {
                return root;
            }

            @Override
            public Output run(List<String> command, int timeoutSeconds) throws IOException {
                if (output == null) {
                    throw new IOException("Cannot run program \"" + command.get(0) + "\"");
                }
                return new Output(exit, output);
            }
        };
    }

    private void file(String path, String content) throws IOException {
        Path p = root.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Probe.Result r, String key) {
        return (List<Map<String, Object>>) r.data().get(key);
    }

    @Test
    void processCpuNeedsTwoReadingsAndMemoryIsBytes() throws Exception {
        file("proc/7/status", "Name:\tjava\nVmRSS:\t    2048 kB\n");
        AtomicLong nanos = new AtomicLong(1);
        Duration[] cpu = {Duration.ofSeconds(1)};
        ProcessProbe probe = new ProcessProbe(platform(Platform.Os.LINUX, null, 0), 60,
                () -> List.of(new ProcessProbe.Proc(7, "java", cpu[0]),
                        new ProcessProbe.Proc(8, "gone", null)), nanos::get);
        Map<String, Object> first = rows(probe.read(), "top").get(0);
        assertNull(first.get("cpu_pct_of_one_core"), "unknown, not zero");
        assertEquals(2048L * 1024, first.get("rss_bytes"));
        nanos.addAndGet(Duration.ofSeconds(10).toNanos());
        cpu[0] = Duration.ofSeconds(6);
        List<Map<String, Object>> second = rows(probe.read(), "top");
        assertEquals(50.0, second.get(0).get("cpu_pct_of_one_core"));
        assertNull(second.get(1).get("rss_bytes"));
        assertEquals(java.util.Set.of("pid", "name", "cpu_pct_of_one_core", "rss_bytes"),
                second.get(0).keySet(), "no arguments, paths or titles");
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void linuxNetworkCountersAndConnectionAttributionWithoutAddresses() throws Exception {
        file("proc/net/dev", "h1\nh2\n    lo: 1 1 0 0 0 0 0 0 1 1 0 0 0 0 0 0\n"
                + "  eth0: 1000 5 0 0 0 0 0 0 2000 6 0 0 0 0 0 0\n");
        file("proc/net/tcp", "header\n0: 0100007F:1F90 08080808:01BB 01 0:0 0:0 0 1000 0 555 1\n"
                + "1: 0100007F:1F91 00000000:0000 0A 0:0 0:0 0 1000 0 556 1\n");
        file("proc/42/comm", "browser\n");
        Files.createDirectories(root.resolve("proc/42/fd"));
        Files.createSymbolicLink(root.resolve("proc/42/fd/3"), Path.of("socket:[555]"));
        Files.createSymbolicLink(root.resolve("proc/42/fd/4"), Path.of("socket:[556]"));
        Probe.Result r = new NetworkProbe(platform(Platform.Os.LINUX, null, 0), 30).read();
        assertEquals(Probe.Status.OK, r.status());
        assertEquals(1, rows(r, "interfaces").size(), "loopback excluded");
        assertEquals(1000L, rows(r, "interfaces").get(0).get("rx_bytes_total"));
        assertEquals(2000L, rows(r, "interfaces").get(0).get("tx_bytes_total"));
        assertEquals(1, rows(r, "established_tcp_by_process").get(0).get("connections"));
        assertFalse(r.data().toString().contains("08080808"));
    }

    @Test
    void macAndWindowsNetstatFormats() {
        Probe.Result mac = NetworkProbe.mac(new Platform.Output(0,
                "Name Mtu Network Address Ipkts Ierrs Ibytes Opkts Oerrs Obytes Coll\n"
                + "lo0 16384 <Link#1> 10 0 999 10 0 999 0\n"
                + "en0 1500 <Link#4> aa:bb:cc:dd:ee:ff 10 0 1234 20 0 5678 0\n"
                + "en0 1500 192.168.1 192.168.1.2 10 - 1234 20 - 5678 -\n"));
        assertEquals(1, rows(mac, "interfaces").size());
        assertEquals(5678L, rows(mac, "interfaces").get(0).get("tx_bytes_total"));
        Probe.Result win = NetworkProbe.windows(new Platform.Output(0,
                "Interface Statistics\r\n\r\n                    Received      Sent\r\n\r\n"
                + "Bytes                     111111      222222\r\n"
                + "Unicast packets                5           6\r\n"));
        assertEquals(111111L, rows(win, "interfaces").get(0).get("rx_bytes_total"));
        assertEquals(Probe.Status.FAILED,
                NetworkProbe.windows(new Platform.Output(0, "nonsense")).status());
    }

    @Test
    void gpuSupportedSourcesAndHonestUnsupported() throws Exception {
        GpuProbe none = new GpuProbe(platform(Platform.Os.LINUX, null, 0), 30);
        assertEquals(Probe.Status.UNSUPPORTED, none.read().status());
        assertTrue(none.read().data().isEmpty(), "never a zero reading");
        Probe.Result nvidia = new GpuProbe(platform(Platform.Os.WINDOWS,
                "RTX, 37, 1024, [N/A]\r\n", 0), 30).read();
        assertEquals(37.0, rows(nvidia, "gpus").get(0).get("utilization_pct"));
        assertEquals(1L << 30, rows(nvidia, "gpus").get(0).get("vram_used_bytes"));
        assertNull(rows(nvidia, "gpus").get(0).get("vram_total_bytes"));
        file("sys/class/drm/card0/device/gpu_busy_percent", "12\n");
        file("sys/class/drm/card0/device/mem_info_vram_used", "4096\n");
        Probe.Result amd = none.read();
        assertEquals("amdgpu sysfs", amd.source());
        assertEquals(4096L, rows(amd, "gpus").get(0).get("vram_used_bytes"));
        assertEquals(Probe.Status.UNSUPPORTED,
                new GpuProbe(platform(Platform.Os.MACOS, "x", 0), 30).read().status());
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void locationCarriesSourceAccuracyTimeAndPermission() throws Exception {
        Probe.Result fix = new LocationProbe(platform(Platform.Os.WINDOWS,
                "FIX 12.5 -3.25 40 2026-01-01T00:00:00Z\r\n", 0), 900).read();
        assertEquals("windows-location-service", fix.source());
        assertEquals(-3.25, fix.data().get("longitude_deg"));
        assertEquals(40.0, fix.data().get("accuracy_m"));
        assertEquals("2026-01-01T00:00:00Z", fix.data().get("fix_at"));
        assertEquals("granted", fix.data().get("permission"));
        assertEquals(Probe.Status.DENIED, new LocationProbe(
                platform(Platform.Os.WINDOWS, "DENIED\r\n", 0), 900).read().status());
        assertEquals(Probe.Status.UNSUPPORTED, new LocationProbe(
                platform(Platform.Os.MACOS, "", 0), 900).read().status());
        assertEquals(Probe.Status.UNSUPPORTED, new LocationProbe(
                platform(Platform.Os.LINUX, "", 0), 900).read().status());
        Path client = root.resolve("usr/libexec/geoclue-2.0/demos/where-am-i");
        file("usr/libexec/geoclue-2.0/demos/where-am-i", "x");
        Files.setPosixFilePermissions(client, PosixFilePermissions.fromString("rwx------"));
        Probe.Result linux = new LocationProbe(platform(Platform.Os.LINUX,
                "New location:\nLatitude:    1.5°\nLongitude:   2.5°\nAccuracy:    100 meters\n",
                0), 900).read();
        assertEquals(100.0, linux.data().get("accuracy_m"));
        assertEquals(Probe.Status.DENIED, new LocationProbe(platform(Platform.Os.LINUX,
                "Access denied", 1), 900).read().status());
    }
}
