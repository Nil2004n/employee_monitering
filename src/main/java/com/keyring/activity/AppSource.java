package com.keyring.activity;

/**
 * Where the foreground application's normalized id comes from. Only an id is read: never a window title,
 * file name, command line, or any window content.
 */
public interface AppSource {
    /** One reading. {@code appId} is meaningful only when the state is OK. */
    record Reading(IdleSource.State state, String appId, String detail) {
        public static Reading ok(String appId) {
            return new Reading(IdleSource.State.OK, appId, null);
        }

        public static Reading of(IdleSource.State state, String detail) {
            return new Reading(state, null, detail);
        }
    }

    String name();

    Reading read();
}
