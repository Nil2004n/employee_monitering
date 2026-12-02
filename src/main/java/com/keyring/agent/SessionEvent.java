package com.keyring.agent;

import java.util.Objects;

/** One lifecycle event. IDs are client-generated so retries stay idempotent. */
public final class SessionEvent {
    private final String id;
    private final String type; // CLOCK_IN, BREAK_START, RESUME, CLOCK_OUT
    private final long atEpochMilli;
    private final String reason; // nullable

    public SessionEvent(String id, String type, long atEpochMilli, String reason) {
        this.id = Objects.requireNonNull(id);
        this.type = Objects.requireNonNull(type);
        this.atEpochMilli = atEpochMilli;
        this.reason = reason;
    }

    public String id() { return id; }
    public String type() { return type; }
    public long atEpochMilli() { return atEpochMilli; }
    public String reason() { return reason; }
}
