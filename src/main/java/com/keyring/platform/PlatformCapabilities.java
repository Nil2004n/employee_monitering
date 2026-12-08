package com.keyring.platform;

import java.util.Set;

/**
 * Which optional features this operating system's build offers. On Linux nothing changes: every
 * feature defers to its existing detection (X11 checks, missing tools, and so on). On Windows and
 * macOS the core release profile offers NO optional collector yet: an enable attempt is refused with
 * a reason before any consent is recorded, so no evidence can exist.
 *
 * <p>When a native collector is implemented and verified, it is allowed here by name, one at a time
 * ({@link #NATIVE_COLLECTORS}); nothing is enabled as a side effect of packaging.
 */
public final class PlatformCapabilities {
    private PlatformCapabilities() {}

    /** Features that collect or forward evidence about the user's work. */
    public static final Set<String> OPTIONAL = Set.of("monitor", "activity", "apps", "domains",
            "screenshots", "live-evidence", "live-screenshots");

    /**
     * Native collectors that have been implemented AND verified on an installed artifact for the
     * given OS. Empty today for Windows and macOS.
     */
    static Set<String> NATIVE_COLLECTORS(HostOs os) {
        return Set.of();
    }

    /**
     * Windows collectors that are IMPLEMENTED but NOT VERIFIED on a Windows machine. They stay refused unless the person (or a tester)
     * sets this variable to 1 in the agent's environment. Log monitoring on Windows reads the Event Log (Application, System) and is experimental too. macOS offers none of them.
     */
    public static final String EXPERIMENTAL_ENV = "KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS";
    static final Set<String> WINDOWS_EXPERIMENTAL = Set.of("activity", "apps", "domains", "screenshots", "monitor");

    public static String refusal(HostOs os, String feature) {
        return refusal(os, feature, System.getenv());
    }

    /** A user-facing reason this feature cannot be turned on here, or null when it may be tried. */
    public static String refusal(HostOs os, String feature, java.util.Map<String, String> env) {
        if (os == HostOs.WINDOWS && WINDOWS_EXPERIMENTAL.contains(feature) && "1".equals(env.get(EXPERIMENTAL_ENV))) {
            return null;
        }
        if (os == HostOs.LINUX || !OPTIONAL.contains(feature)) {
            return null; // Linux keeps its existing behaviour; live updates are shared sync logic.
        }
        if (os == HostOs.OTHER) {
            return "not available: this operating system is not supported";
        }
        if (NATIVE_COLLECTORS(os).contains(feature)) {
            return null;
        }
        String name = os == HostOs.WINDOWS ? "Windows" : "macOS";
        String hint = os == HostOs.WINDOWS && WINDOWS_EXPERIMENTAL.contains(feature)
                ? " (an unverified test build exists: set " + EXPERIMENTAL_ENV + "=1 for the agent to try it)" : "";
        return "not available on " + name + " in this release: " + label(feature)
                + " is not offered yet, so it cannot be turned on and records nothing" + hint;
    }

    /** The state to show for a feature that is not offered here (null when it is offered). */
    public static CollectorState state(HostOs os, String feature) {
        return refusal(os, feature) == null ? null : CollectorState.UNSUPPORTED;
    }

    private static String label(String feature) {
        return switch (feature) {
            case "monitor" -> "system-log monitoring";
            case "activity" -> "idle-time monitoring";
            case "apps" -> "foreground-application monitoring";
            case "domains" -> "browser-domain monitoring";
            case "screenshots" -> "screenshots";
            case "live-evidence" -> "live evidence";
            case "live-screenshots" -> "live screenshots";
            default -> feature;
        };
    }
}
