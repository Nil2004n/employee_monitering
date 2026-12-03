package com.keyring.activity;

/**
 * Where "milliseconds since the last keyboard or pointer input" comes from. Only that single
 * number is read: never which key, which button, where the pointer is, or what is on screen.
 */
public interface IdleSource {
    enum State { OK, UNSUPPORTED, DENIED, FAILED }

    /** One reading. {@code idleMs} is meaningful only when the state is OK. */
    record Reading(State state, long idleMs, String detail) {
        public static Reading ok(long idleMs) {
            return new Reading(State.OK, idleMs, null);
        }

        public static Reading of(State state, String detail) {
            return new Reading(state, 0, detail);
        }
    }

    /** Human-readable name of the mechanism (a tool or interface name, no paths). */
    String name();

    Reading read();
}
