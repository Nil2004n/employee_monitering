package com.keyring.analysis;

/**
 * State of one log source. "No events" is a normal OK result; it is never
 * reported as a failure, and an unavailable source is never reported as zero
 * events.
 */
public record SourceHealth(State state, String detail) {
    public enum State { OK, UNAVAILABLE, PERMISSION_DENIED, DEGRADED }

    public static SourceHealth ok() {
        return new SourceHealth(State.OK, "readable");
    }

    public boolean usable() {
        return state == State.OK || state == State.DEGRADED;
    }
}
