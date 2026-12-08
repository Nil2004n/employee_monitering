package com.keyring.platform;

/**
 * One vocabulary for what a collector is doing. None of the non-ACTIVE states is "zero activity":
 * a missing measurement is shown as missing, never as 0.
 */
public enum CollectorState {
    OFF("Off"),
    UNSUPPORTED("Not available on this system"),
    PERMISSION_DENIED("Permission denied"),
    PERMISSION_WITHDRAWN("Permission was withdrawn"),
    NOT_MEASURED("Not measured"),
    ACTIVE("On");

    private final String label;

    CollectorState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Whether the state means "no usable measurement" (and so must never be read as zero). */
    public boolean isGap() {
        return this != ACTIVE && this != OFF;
    }

    public static CollectorState fromIdle(com.keyring.activity.IdleSource.State s) {
        return switch (s) {
            case OK -> ACTIVE;
            case UNSUPPORTED -> UNSUPPORTED;
            case DENIED -> PERMISSION_DENIED;
            case FAILED -> NOT_MEASURED;
        };
    }

    public static CollectorState fromScreenshot(com.keyring.collect.ScreenshotProvider.Outcome o) {
        return switch (o) {
            case OK -> ACTIVE;
            case UNSUPPORTED -> UNSUPPORTED;
            case DENIED -> PERMISSION_DENIED;
            case FAILED -> NOT_MEASURED;
        };
    }

    public static CollectorState fromHealth(com.keyring.analysis.SourceHealth.State s) {
        return switch (s) {
            case OK -> ACTIVE;
            case UNAVAILABLE -> UNSUPPORTED;
            case PERMISSION_DENIED -> PERMISSION_DENIED;
            case DEGRADED -> NOT_MEASURED;
        };
    }
}
