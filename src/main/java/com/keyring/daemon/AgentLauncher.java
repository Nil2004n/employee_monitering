package com.keyring.daemon;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Starts a detached agent process from the same runtime and classpath. */
public final class AgentLauncher {
    private AgentLauncher() {}

    static boolean isWindows() {
        return com.keyring.platform.HostOs.current() == com.keyring.platform.HostOs.WINDOWS;
    }

    static boolean isMac() {
        return com.keyring.platform.HostOs.current() == com.keyring.platform.HostOs.MACOS;
    }

    /** The command that runs the agent in the foreground (also used by autostart). */
    public static List<String> agentCommand() {
        List<String> cmd = new ArrayList<>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin",
                isWindows() ? "javaw.exe" : "java").toString());
        if (isMac()) {
            cmd.add("-Dapple.awt.UIElement=true"); // no Dock icon for the agent
        }
        for (String key : new String[] {"keyring.home", "keyring.config"}) {
            String v = System.getProperty(key);
            if (v != null && !v.isBlank()) {
                cmd.add("-D" + key + "=" + Paths.get(v).toAbsolutePath());
            }
        }
        StringBuilder cp = new StringBuilder();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (!entry.isBlank()) {
                cp.append(cp.length() == 0 ? "" : File.pathSeparator)
                        .append(Paths.get(entry).toAbsolutePath());
            }
        }
        cmd.add("-cp");
        cmd.add(cp.toString());
        cmd.add("com.keyring.cli.Main");
        cmd.add("agent");
        cmd.add("run");
        return cmd;
    }

    /**
     * The profile is protected first, then the log is rotated and protected, and only then may the agent's output be redirected into it.
     * If the protection cannot be established this throws and no log is opened (the agent is not started with an unprotected log).
     */
    static Path prepareLog(Path home) throws IOException {
        com.keyring.platform.ProfileAccess.secureDirectory(home);
        Path log = home.resolve("agent.log");
        if (Files.isRegularFile(log) && Files.size(log) > 1_000_000) {
            Files.move(log, home.resolve("agent.log.1"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        com.keyring.platform.ProfileAccess.secureFile(log);
        return log;
    }

    /**
     * Starts the agent detached from this terminal/window and waits until it
     * answers. Output goes to {@code agent.log} in the profile directory.
     */
    public static void startDetached(Path home) throws IOException {
        AgentClient client = new AgentClient(home);
        if (client.isRunning()) {
            return;
        }
        Path log = prepareLog(home);
        List<String> cmd = new ArrayList<>(agentCommand());
        if (Files.isExecutable(Paths.get("/usr/bin/setsid"))) {
            cmd.add(0, "/usr/bin/setsid"); // survive the launching terminal
        }
        Process p = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                .redirectInput(ProcessBuilder.Redirect.from(
                        new File(isWindows() ? "NUL" : "/dev/null")))
                .start();
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (System.nanoTime() < deadline) {
            if (client.isRunning()) {
                return;
            }
            if (!p.isAlive() && p.exitValue() != 0) {
                break;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while starting the agent", e);
            }
        }
        throw new IOException("the agent did not start; see " + log);
    }
}
