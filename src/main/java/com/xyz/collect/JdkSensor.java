package com.xyz.collect;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;

/**
 * JDK-only sensor (no extra dependencies): system CPU utilization and
 * physical memory via {@code com.sun.management.OperatingSystemMXBean}.
 * Negative or missing platform values map to null (unavailable), never zero.
 */
public final class JdkSensor implements Sensor {
    @Override
    public Reading read() {
        try {
            OperatingSystemMXBean base = ManagementFactory.getOperatingSystemMXBean();
            if (!(base instanceof com.sun.management.OperatingSystemMXBean mx)) {
                return new Reading(null, null, null,
                        "platform MXBean unavailable on this JVM");
            }
            double cpu = mx.getCpuLoad(); // 0-1, negative when unavailable
            Double cpuLoad = (cpu < 0.0 || Double.isNaN(cpu)) ? null : cpu;
            long total = mx.getTotalMemorySize();
            long free = mx.getFreeMemorySize();
            Long totalB = total <= 0 ? null : total;
            Long availB = (free < 0 || totalB == null) ? null : free;
            String err = null;
            if (cpuLoad == null || totalB == null) {
                err = "cpu=" + (cpuLoad == null ? "unavailable" : "ok")
                        + " mem=" + (totalB == null ? "unavailable" : "ok");
            }
            return new Reading(cpuLoad, totalB, availB, err);
        } catch (SecurityException e) {
            return new Reading(null, null, null, "denied: " + e.getMessage());
        } catch (Exception e) {
            return new Reading(null, null, null, "sensor failure: " + e.getMessage());
        }
    }
}
