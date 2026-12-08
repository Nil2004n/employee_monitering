package com.keyring.activity;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Foreground-application sources and id normalization. Linux/X11 only so far. */
public final class AppSources {
    private AppSources() {}

    /** Reduces a window class to a safe, comparable id, or null when nothing usable remains. */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        if (s.endsWith(".exe")) {
            s = s.substring(0, s.length() - 4);
        }
        s = s.replaceAll("[^a-z0-9._-]", "-").replaceAll("-{2,}", "-").replaceAll("^[-.]+|[-.]+$", "");
        if (s.length() > 64) {
            s = s.substring(0, 64);
        }
        return s.isEmpty() ? null : s;
    }

    /**
     * Applies the naming mode: {@code named} keeps every normalized id; {@code allowlist} keeps only ids the
     * employee listed (config {@code activity.approved-apps}) and reports all others as {@code OTHER}.
     */
    public static String apply(String id, String mode, Set<String> approved) {
        if (id == null) {
            return ActivityWindow.OTHER;
        }
        return "allowlist".equals(mode) && !approved.contains(id) ? ActivityWindow.OTHER : id;
    }

    static AppSource unsupported(String name, String why) {
        return new AppSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Reading read() {
                return Reading.of(IdleSource.State.UNSUPPORTED, why);
            }
        };
    }

    public static AppSource detect(String osName, Map<String, String> env, IdleSources.Runner runner) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            return WindowsProbe.appSource(WindowsProbe.shared());
        }
        if (!os.startsWith("linux")) {
            return unsupported("none", "foreground application is not implemented on this operating system yet");
        }
        boolean wayland = "wayland".equalsIgnoreCase(env.get("XDG_SESSION_TYPE")) || env.get("WAYLAND_DISPLAY") != null;
        if (wayland) {
            return unsupported("none", "Wayland session: the foreground application is not exposed to other "
                    + "programs; not implemented");
        }
        if (env.get("DISPLAY") == null || env.get("DISPLAY").isBlank()) {
            return unsupported("none", "no display: the foreground application needs a desktop session");
        }
        return new X11Source(runner);
    }

    private static final Pattern ACTIVE = Pattern.compile("#\\s*(0x[0-9a-fA-F]+)");
    private static final Pattern CLASS = Pattern.compile("WM_CLASS\\(STRING\\)\\s*=\\s*\"([^\"]*)\"(?:,\\s*\"([^\"]*)\")?");

    /**
     * X11 with an EWMH window manager: {@code xprop -root _NET_ACTIVE_WINDOW}, then that window's
     * {@code WM_CLASS} only. The window title property is never requested.
     */
    static final class X11Source implements AppSource {
        private final IdleSources.Runner runner;

        X11Source(IdleSources.Runner runner) {
            this.runner = runner;
        }

        @Override
        public String name() {
            return "xprop (_NET_ACTIVE_WINDOW, WM_CLASS)";
        }

        @Override
        public Reading read() {
            try {
                IdleSources.Runner.Output root = runner.run(List.of("xprop", "-root", "_NET_ACTIVE_WINDOW"), 2000);
                if (root.exit() != 0) {
                    return Reading.of(IdleSource.State.FAILED, "xprop could not read the display");
                }
                Matcher a = ACTIVE.matcher(root.stdout());
                if (!a.find()) {
                    return Reading.of(IdleSource.State.UNSUPPORTED,
                            "the window manager does not report an active window (_NET_ACTIVE_WINDOW)");
                }
                String win = a.group(1);
                if (Long.decode(win) == 0L) {
                    return Reading.of(IdleSource.State.FAILED, "no window is in the foreground");
                }
                IdleSources.Runner.Output cls = runner.run(List.of("xprop", "-id", win, "WM_CLASS"), 2000);
                if (cls.exit() != 0) {
                    return Reading.of(IdleSource.State.FAILED, "the foreground window could not be read");
                }
                Matcher c = CLASS.matcher(cls.stdout());
                if (!c.find()) {
                    return Reading.of(IdleSource.State.FAILED, "the foreground window has no application class");
                }
                String id = normalize(c.group(2) != null && !c.group(2).isBlank() ? c.group(2) : c.group(1));
                return id == null ? Reading.of(IdleSource.State.FAILED, "the application class is unusable")
                        : Reading.ok(id);
            } catch (IOException e) {
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("error=2") || msg.contains("No such file") || msg.contains("Cannot run program")) {
                    return Reading.of(IdleSource.State.UNSUPPORTED, "xprop is not installed");
                }
                return Reading.of(IdleSource.State.FAILED, "xprop could not be read");
            }
        }
    }
}
