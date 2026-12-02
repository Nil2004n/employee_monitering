package com.keyring.collect.probe;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One optional collector. Values carry their units in their names. A probe
 * that cannot measure says why; it never substitutes zero, and an
 * unavailable measurement says nothing about the employee's activity.
 */
public interface Probe {
    enum Status { OK, UNSUPPORTED, DENIED, FAILED }

    /**
     * @param source where the values came from (e.g. "/proc/net/dev")
     * @param data   measurements; empty unless status is OK
     * @param detail reason when not OK, or a limitation of an OK reading
     */
    record Result(Status status, String source, Map<String, Object> data, String detail) {
        public static Result ok(String source, Map<String, Object> data, String limitation) {
            return new Result(Status.OK, source, data, limitation);
        }

        public static Result unsupported(String reason) {
            return new Result(Status.UNSUPPORTED, null, new LinkedHashMap<>(), reason);
        }

        public static Result denied(String source, String reason) {
            return new Result(Status.DENIED, source, new LinkedHashMap<>(), reason);
        }

        public static Result failed(String source, String reason) {
            return new Result(Status.FAILED, source, new LinkedHashMap<>(), reason);
        }
    }

    /** Stable kind stored with every observation. */
    String kind();

    /** Minimum seconds of collecting time between readings. */
    int intervalSec();

    /** May block for a few seconds; never runs concurrently with another probe. */
    Result read();
}
