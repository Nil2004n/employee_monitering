package com.keyring.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Per-user login startup for the agent. Everything is installed inside the
 * current user's profile: no administrator rights and no machine-wide
 * service, because only a process in the user's own desktop session can
 * capture that user's desktop.
 *
 * <ul>
 *   <li>Linux: a systemd <em>user</em> unit (restart on failure), started by
 *       an XDG autostart entry so it receives the desktop's environment.</li>
 *   <li>macOS: a LaunchAgent limited to the Aqua (GUI) session.</li>
 *   <li>Windows: a script in the user's Startup folder (no supervision).</li>
 * </ul>
 * Uninstalling removes only these startup files; profile data is untouched.
 */
public final class Autostart {
    public enum Os { LINUX, MACOS, WINDOWS }

    /** Runs a platform tool; returns its exit code. Injectable for tests. */
    public interface Runner {
        int run(List<String> command) throws IOException;
    }

    public static final String UNIT = "keyring-agent.service";
    public static final String LAUNCHD_LABEL = "com.keyring.agent";

    private final Os os;
    private final Path userHome;
    private final Runner runner;
    private final List<String> agentCommand;

    public Autostart(Os os, Path userHome, Runner runner, List<String> agentCommand) {
        this.os = os;
        this.userHome = userHome;
        this.runner = runner;
        this.agentCommand = List.copyOf(agentCommand);
    }

    public static Os currentOs() throws IOException {
        String name = System.getProperty("os.name", "").toLowerCase();
        if (name.startsWith("linux")) {
            return Os.LINUX;
        }
        if (name.startsWith("mac")) {
            return Os.MACOS;
        }
        if (name.startsWith("windows")) {
            return Os.WINDOWS;
        }
        throw new IOException("startup integration is not supported on " + name);
    }

    public static Runner processRunner() {
        return command -> {
            Process p = new ProcessBuilder(command).inheritIO().start();
            try {
                if (!p.waitFor(30, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return -1;
                }
                return p.exitValue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        };
    }

    public List<Path> files() {
        return switch (os) {
            case LINUX -> List.of(
                    userHome.resolve(".config/systemd/user/" + UNIT),
                    userHome.resolve(".config/autostart/keyring-agent.desktop"));
            case MACOS -> List.of(
                    userHome.resolve("Library/LaunchAgents/" + LAUNCHD_LABEL + ".plist"));
            case WINDOWS -> List.of(userHome.resolve(
                    "AppData/Roaming/Microsoft/Windows/Start Menu/Programs/Startup/keyring-agent.cmd"));
        };
    }

    public boolean isInstalled() {
        return files().stream().allMatch(Files::isRegularFile);
    }

    /** Writes the startup files. Returns human-readable notes. */
    public List<String> install() throws IOException {
        List<Path> files = files();
        List<String> notes = new ArrayList<>();
        switch (os) {
            case LINUX -> {
                write(files.get(0), systemdUnit());
                write(files.get(1), desktopEntry());
                if (runner.run(List.of("systemctl", "--user", "daemon-reload")) != 0) {
                    notes.add("warning: systemctl --user daemon-reload failed");
                }
                notes.add("starts at next desktop login; start now with: "
                        + "systemctl --user import-environment DISPLAY XAUTHORITY && "
                        + "systemctl --user start " + UNIT);
            }
            case MACOS -> {
                write(files.get(0), launchAgent());
                notes.add("starts at next login; start now with: launchctl bootstrap gui/$(id -u) "
                        + files.get(0));
                notes.add("grant Screen Recording permission to the Java runtime in "
                        + "System Settings > Privacy & Security");
            }
            case WINDOWS -> {
                write(files.get(0), startupScript());
                notes.add("starts at next sign-in; start now with: keyring agent start");
                notes.add("the Startup folder does not restart a crashed agent");
            }
        }
        files.forEach(f -> notes.add("installed " + f));
        return notes;
    }

    public List<String> uninstall() throws IOException {
        List<String> notes = new ArrayList<>();
        if (os == Os.LINUX && Files.exists(files().get(0))) {
            runner.run(List.of("systemctl", "--user", "stop", UNIT));
        }
        if (os == Os.MACOS && Files.exists(files().get(0))) {
            runner.run(List.of("launchctl", "unload", files().get(0).toString()));
        }
        for (Path f : files()) {
            if (Files.deleteIfExists(f)) {
                notes.add("removed " + f);
            }
        }
        if (os == Os.LINUX) {
            runner.run(List.of("systemctl", "--user", "daemon-reload"));
        }
        notes.add("local sessions, pending evidence and credentials were not touched");
        return notes;
    }

    String systemdUnit() {
        return """
                [Unit]
                Description=KeyRing employee agent (user session)
                StartLimitIntervalSec=300
                StartLimitBurst=5

                [Service]
                Type=simple
                ExecStart=%s
                Restart=on-failure
                RestartSec=10
                # 3 = another agent or collector already owns the profile
                RestartPreventExitStatus=3
                SuccessExitStatus=143
                """.formatted(agentCommand.stream().map(Autostart::systemdQuote)
                .collect(Collectors.joining(" ")));
    }

    static String desktopEntry() {
        return """
                [Desktop Entry]
                Type=Application
                Name=KeyRing employee agent
                Comment=Starts the KeyRing agent inside this desktop session
                Exec=sh -c "systemctl --user import-environment DISPLAY XAUTHORITY WAYLAND_DISPLAY XDG_SESSION_TYPE; systemctl --user restart keyring-agent.service"
                NoDisplay=true
                X-GNOME-Autostart-enabled=true
                """;
    }

    String launchAgent() {
        String args = agentCommand.stream()
                .map(a -> "    <string>" + xml(a) + "</string>")
                .collect(Collectors.joining("\n"));
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                  <key>Label</key><string>%s</string>
                  <key>ProgramArguments</key>
                  <array>
                %s
                  </array>
                  <key>RunAtLoad</key><true/>
                  <key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict>
                  <key>ThrottleInterval</key><integer>10</integer>
                  <key>LimitLoadToSessionType</key><string>Aqua</string>
                </dict>
                </plist>
                """.formatted(LAUNCHD_LABEL, args);
    }

    String startupScript() {
        // %% escapes a literal percent sign in a batch file.
        return "@echo off\r\nstart \"\" " + agentCommand.stream()
                .map(a -> "\"" + a.replace("%", "%%") + "\"")
                .collect(Collectors.joining(" ")) + "\r\n";
    }

    private static String systemdQuote(String a) {
        return "\"" + a.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("%", "%%").replace("$", "$$") + "\"";
    }

    private static String xml(String a) {
        return a.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
