package com.keyring.platform;

import java.util.Locale;
import java.util.Map;

/**
 * The one place that decides which operating system and architecture the agent is running on.
 * Declared targets: Linux x86_64 (X11 is a separate, per-session check), Windows 11 x64 and macOS on
 * Apple Silicon. Every other combination is reported as unsupported with a reason; nothing silently
 * falls back to another system's tools.
 */
public enum HostOs {
    LINUX, WINDOWS, MACOS, OTHER;

    /** Developer override that allows an undeclared combination to start (never set by an installer). */
    public static final String ALLOW_UNSUPPORTED_ENV = "KEYRING_ALLOW_UNSUPPORTED_PLATFORM";

    public static HostOs parse(String osName) {
        String n = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (n.startsWith("linux")) {
            return LINUX;
        }
        if (n.startsWith("windows")) {
            return WINDOWS;
        }
        if (n.startsWith("mac") || n.startsWith("darwin")) {
            return MACOS;
        }
        return OTHER;
    }

    public static HostOs current() {
        return parse(System.getProperty("os.name", ""));
    }

    /** {@code amd64}/{@code x86_64} -> {@code x86_64}; {@code arm64}/{@code aarch64} -> {@code aarch64}. */
    public static String normalizeArch(String osArch) {
        String a = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        return switch (a) {
            case "amd64", "x86_64", "x64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> a.isEmpty() ? "unknown" : a;
        };
    }

    /** One operating system plus architecture. */
    public record Host(HostOs os, String arch, String osName) {
        public static Host current() {
            return of(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
        }

        public static Host of(String osName, String osArch) {
            return new Host(parse(osName), normalizeArch(osArch), osName == null ? "" : osName);
        }

        /** True for the declared targets only. */
        public boolean declaredTarget() {
            return switch (os) {
                case LINUX, WINDOWS -> arch.equals("x86_64");
                case MACOS -> arch.equals("aarch64");
                case OTHER -> false;
            };
        }

        /** Why this combination is not a declared target, or null when it is. */
        public String unsupportedReason() {
            if (declaredTarget()) {
                return null;
            }
            return switch (os) {
                case OTHER -> "the operating system '" + osName + "' is not supported "
                        + "(Linux x86_64, Windows 11 x64 and macOS on Apple Silicon are the targets)";
                case LINUX -> "Linux on " + arch + " is not a supported target (Linux x86_64 only)";
                case WINDOWS -> "Windows on " + arch + " is not a supported target (Windows 11 x64 only)";
                case MACOS -> "macOS on " + arch + " is not a supported target (Apple Silicon only; "
                        + "Intel Macs are not supported)";
            };
        }

        /**
         * Like {@link #unsupportedReason()}, and on Windows also checks the architecture of the OPERATING SYSTEM, not just of this runtime:
         * an x64 runtime running under emulation on an ARM64 Windows reports amd64 from the JVM. {@code PROCESSOR_ARCHITEW6432}, when present,
         * is the native architecture; otherwise {@code PROCESSOR_ARCHITECTURE}. An unreadable or unknown value is refused, never assumed to be x64.
         */
        public String unsupportedReason(Map<String, String> env) {
            String base = unsupportedReason();
            if (base != null || os != WINDOWS) {
                return base;
            }
            String w = env.get("PROCESSOR_ARCHITEW6432");
            String nativeArch = normalizeArch(w != null && !w.isBlank() ? w : env.get("PROCESSOR_ARCHITECTURE"));
            if (nativeArch.equals("unknown")) {
                return "the architecture of this Windows could not be determined (Windows 11 x64 only)";
            }
            if (!nativeArch.equals("x86_64")) {
                return "Windows on " + nativeArch + " is not a supported target (Windows 11 x64 only; an x64 runtime emulated on another "
                        + "architecture does not count)";
            }
            return null;
        }

        /** Refuses to continue on an undeclared combination unless the developer override is set. */
        public void requireDeclared(Map<String, String> env) {
            String reason = unsupportedReason(env);
            if (reason != null && !"1".equals(env.get(ALLOW_UNSUPPORTED_ENV))) {
                throw new UnsupportedPlatformException(reason + ". Set " + ALLOW_UNSUPPORTED_ENV
                        + "=1 only for development.");
            }
        }
    }

    public static final class UnsupportedPlatformException extends RuntimeException {
        public UnsupportedPlatformException(String message) {
            super(message);
        }
    }
}
