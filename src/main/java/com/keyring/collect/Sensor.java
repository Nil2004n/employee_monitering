package com.keyring.collect;

/**
 * One sensor reading. Null fields mean "unavailable", never measured zero.
 * Implementations must never fabricate values.
 */
public interface Sensor {
    /** Single system-wide reading. Never returns null; fields may be null. */
    Reading read();

    /** CPU fraction 0-1 (null = unavailable); memory bytes (null = unavailable). */
    record Reading(Double cpuLoad01, Long memTotalBytes, Long memAvailBytes, String error) {}
}
