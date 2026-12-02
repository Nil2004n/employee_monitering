package com.keyring.analysis;

/**
 * One approved log event after local normalization. It carries no message
 * text, host name, user name, path, URL or command line: only a category, a
 * severity, an identifier that the employee's allowlist approved (or null),
 * one number, and a deduplication key that never leaves the device.
 */
public record LogEvent(long atMs, String source, String category, String severity,
                       String identifier, Long value, String dedupId) {

    /** The only event categories this feature produces. */
    public static final class Cat {
        public static final String APP_CRASH = "APP_CRASH";
        public static final String SERVICE_FAILURE = "SERVICE_FAILURE";
        public static final String SERVICE_RESTART = "SERVICE_RESTART";
        public static final String RESOURCE_PRESSURE = "RESOURCE_PRESSURE";
        public static final String CONNECTIVITY_LOSS = "CONNECTIVITY_LOSS";
        public static final String CONNECTIVITY_RESTORED = "CONNECTIVITY_RESTORED";
        public static final String SYSTEM_SLEEP = "SYSTEM_SLEEP";
        public static final String SYSTEM_RESUME = "SYSTEM_RESUME";
        public static final String APP_ERROR = "APP_ERROR";
        public static final String OTHER_ERROR = "OTHER_ERROR";

        private Cat() {}
    }
}
