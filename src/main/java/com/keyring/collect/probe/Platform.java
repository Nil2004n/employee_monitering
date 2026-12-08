package com.keyring.collect.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The file system and command access probes need; replaceable in tests. */
public interface Platform {
    enum Os { LINUX, MACOS, WINDOWS, OTHER }

    record Output(int exit, String text) {}

    Os os();

    /** Root of /proc and /sys (normally "/"). */
    Path root();

    /** Runs a tool with a time limit; throws when it is missing or hangs. */
    Output run(List<String> command, int timeoutSeconds) throws IOException;

    static Platform current() {
        com.keyring.platform.HostOs host = com.keyring.platform.HostOs.current();
        Os os = switch (host) {
            case LINUX -> Os.LINUX;
            case MACOS -> Os.MACOS;
            case WINDOWS -> Os.WINDOWS;
            case OTHER -> Os.OTHER;
        };
        return new Platform() {
            @Override
            public Os os() {
                return os;
            }

            @Override
            public Path root() {
                return Path.of("/");
            }

            @Override
            public Output run(List<String> command, int timeoutSeconds) throws IOException {
                // Output goes to a file so a large or stuck tool cannot block on a pipe.
                Path out = Files.createTempFile("keyring-probe", ".txt");
                try {
                    Process p = new ProcessBuilder(command)
                            .redirectOutput(out.toFile())
                            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                    p.getOutputStream().close();
                    if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                        p.destroyForcibly();
                        throw new IOException(command.get(0) + " timed out");
                    }
                    return new Output(p.exitValue(),
                            new String(Files.readAllBytes(out), StandardCharsets.UTF_8));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                } finally {
                    Files.deleteIfExists(out);
                }
            }
        };
    }
}
