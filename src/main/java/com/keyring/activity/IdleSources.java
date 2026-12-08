package com.keyring.activity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Chooses an idle-time source for this desktop, and reports honestly when there is none. */
public final class IdleSources {
    private IdleSources() {}

    /** Runs a short command; throws IOException when it is missing, hangs or prints too much. */
    public interface Runner {
        record Output(int exit, String stdout) {}

        Output run(List<String> command, long timeoutMs) throws IOException;
    }

    /** Real runner: argument list (no shell), output capped, killed on timeout. */
    public static Runner processRunner() {
        return (command, timeoutMs) -> {
            Process p = new ProcessBuilder(command).redirectErrorStream(false)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                p.getOutputStream().close();
                byte[] buf;
                try (InputStream in = p.getInputStream()) {
                    buf = in.readNBytes(512);
                }
                if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                    throw new IOException("timed out");
                }
                return new Runner.Output(p.exitValue(), new String(buf, StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } finally {
                p.destroyForcibly();
            }
        };
    }

    /** A source that says why it cannot read, and never pretends. */
    static IdleSource unsupported(String name, String why) {
        return new IdleSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Reading read() {
                return Reading.of(State.UNSUPPORTED, why);
            }
        };
    }

    /**
     * @param osName  {@code os.name}
     * @param env     environment (display server hints)
     * @param command configured replacement command (prints idle milliseconds), or null
     */
    public static IdleSource detect(String osName, Map<String, String> env, String command, Runner runner) {
        String os = osName == null ? "" : osName.toLowerCase();
        if (os.startsWith("windows")) {
            if (command != null && !command.isBlank()) {
                return new CommandSource("configured idle command", List.of(command.trim()), runner);
            }
            return WindowsProbe.idleSource(WindowsProbe.shared());
        }
        if (!os.startsWith("linux")) {
            return unsupported("none", "idle time is not implemented on this operating system yet");
        }
        if (command != null && !command.isBlank()) {
            return new CommandSource("configured idle command", List.of(command.trim()), runner);
        }
        boolean wayland = "wayland".equalsIgnoreCase(env.get("XDG_SESSION_TYPE")) || env.get("WAYLAND_DISPLAY") != null;
        if (wayland) {
            String desktop = String.valueOf(env.get("XDG_CURRENT_DESKTOP")).toUpperCase();
            if (desktop.contains("GNOME")) {
                return new GnomeSource(runner);
            }
            return unsupported("none", "Wayland session: only GNOME's IdleMonitor is supported; "
                    + "ext-idle-notify-v1 is not implemented");
        }
        if (env.get("DISPLAY") == null || env.get("DISPLAY").isBlank()) {
            return unsupported("none", "no display: idle time needs a desktop session");
        }
        return new CommandSource("xprintidle", List.of("xprintidle"), runner);
    }

    private static final Pattern NUMBER = Pattern.compile("(\\d{1,15})");

    /** A command that prints idle milliseconds (xprintidle, or a configured equivalent). */
    static final class CommandSource implements IdleSource {
        private final String name;
        private final List<String> command;
        private final Runner runner;

        CommandSource(String name, List<String> command, Runner runner) {
            this.name = name;
            this.command = command;
            this.runner = runner;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public Reading read() {
            try {
                Runner.Output o = runner.run(command, 2000);
                Matcher m = NUMBER.matcher(o.stdout().strip());
                if (o.exit() != 0) {
                    return Reading.of(State.FAILED, name + " exited with " + o.exit());
                }
                if (!m.matches()) {
                    return Reading.of(State.FAILED, name + " printed something that is not a number");
                }
                return Reading.ok(Long.parseLong(m.group(1)));
            } catch (IOException e) {
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("error=2") || msg.contains("No such file") || msg.contains("Cannot run program")) {
                    return Reading.of(State.UNSUPPORTED, name + " is not installed");
                }
                return Reading.of(State.FAILED, name + " could not be read");
            }
        }
    }

    /** GNOME Shell's idle monitor over the session bus (works on X11 and Wayland GNOME). */
    static final class GnomeSource implements IdleSource {
        private final Runner runner;

        GnomeSource(Runner runner) {
            this.runner = runner;
        }

        @Override
        public String name() {
            return "GNOME IdleMonitor";
        }

        @Override
        public Reading read() {
            try {
                Runner.Output o = runner.run(List.of("gdbus", "call", "--session",
                        "--dest", "org.gnome.Mutter.IdleMonitor",
                        "--object-path", "/org/gnome/Mutter/IdleMonitor/Core",
                        "--method", "org.gnome.Mutter.IdleMonitor.GetIdletime"), 2000);
                Matcher m = Pattern.compile("uint64\\s+(\\d{1,15})").matcher(o.stdout());
                if (o.exit() == 0 && m.find()) {
                    return Reading.ok(Long.parseLong(m.group(1)));
                }
                return Reading.of(State.FAILED, "GNOME IdleMonitor did not answer");
            } catch (IOException e) {
                return Reading.of(State.UNSUPPORTED, "gdbus or GNOME IdleMonitor is not available");
            }
        }
    }
}
