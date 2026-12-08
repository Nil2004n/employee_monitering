package com.keyring.secure;

import com.keyring.util.Durable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Uses each operating system's own credential protection through its standard
 * tool. Secrets travel on stdin/stdout only, never on a command line.
 * <ul>
 *   <li>Linux: Secret Service (GNOME Keyring, KWallet) via {@code secret-tool}.</li>
 *   <li>macOS: login Keychain via {@code security}.</li>
 *   <li>Windows: DPAPI for the current user via PowerShell; the protected blob
 *       is kept under {@code keys/} and is useless to other accounts.</li>
 * </ul>
 */
public final class OsKeyVault implements KeyVault {
    public enum Os { LINUX, MACOS, WINDOWS }

    /** Result of running a platform tool. {@code timedOut} means it was killed. */
    public record Output(int exit, String stdout, String stderr, boolean timedOut) {}

    public interface Runner {
        Output run(List<String> command, String stdin) throws IOException;
    }

    private static final String SERVICE = "keyring-agent";
    /** Values and names are restricted so they are safe inside tool commands. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9+/=_.:-]{1,8192}");
    private static final int MAC_NOT_FOUND = 44;

    private final Os os;
    private final Path home;
    private final Runner runner;

    public OsKeyVault(Os os, Path home, Runner runner) {
        this.os = os;
        this.home = home;
        this.runner = runner;
    }

    public static OsKeyVault forCurrentOs(Path home) {
        com.keyring.platform.HostOs host = com.keyring.platform.HostOs.current();
        Os os = host == com.keyring.platform.HostOs.WINDOWS ? Os.WINDOWS
                : host == com.keyring.platform.HostOs.MACOS ? Os.MACOS : Os.LINUX;
        return new OsKeyVault(os, home, processRunner(20));
    }

    @Override
    public String describe() {
        return switch (os) {
            case LINUX -> "Secret Service keyring (secret-tool)";
            case MACOS -> "macOS Keychain";
            case WINDOWS -> "Windows DPAPI";
        };
    }

    @Override
    public Optional<String> get(String name) throws KeyUnavailableException {
        check(name);
        switch (os) {
            case LINUX -> {
                Output o = run(List.of("secret-tool", "lookup", "service", SERVICE,
                        "account", name), null);
                if (o.exit() == 0) {
                    return Optional.of(o.stdout().strip());
                }
                if (o.exit() == 1 && o.stderr().isBlank()) {
                    return Optional.empty();
                }
                throw failed("read", o);
            }
            case MACOS -> {
                Output o = run(List.of("security", "find-generic-password", "-s", SERVICE,
                        "-a", name, "-w"), null);
                if (o.exit() == 0) {
                    return Optional.of(o.stdout().strip());
                }
                if (o.exit() == MAC_NOT_FOUND) {
                    return Optional.empty();
                }
                throw failed("read", o);
            }
            default -> {
                Path blob = blob(name);
                if (!Files.isRegularFile(blob)) {
                    return Optional.empty();
                }
                try {
                    Output o = run(dpapi("Unprotect"),
                            Files.readString(blob, StandardCharsets.US_ASCII).strip());
                    if (o.exit() == 0 && !o.stdout().isBlank()) {
                        return Optional.of(new String(java.util.Base64.getDecoder()
                                .decode(o.stdout().strip()), StandardCharsets.UTF_8));
                    }
                    throw failed("read", o);
                } catch (KeyUnavailableException e) {
                    throw e;
                } catch (IOException | IllegalArgumentException e) {
                    throw new KeyUnavailableException("cannot read " + blob + ": " + e.getMessage());
                }
            }
        }
    }

    @Override
    public void put(String name, String value) throws KeyUnavailableException {
        check(name);
        check(value);
        switch (os) {
            case LINUX -> require(run(List.of("secret-tool", "store",
                    "--label=KeyRing agent (" + name + ")", "service", SERVICE, "account", name),
                    value));
            case MACOS -> {
                // Interactive mode reads the command, and the secret, from stdin.
                require(run(List.of("security", "-i"), "add-generic-password -U -s "
                        + SERVICE + " -a " + name + " -w " + value + "\n"));
                if (!get(name).map(value::equals).orElse(false)) {
                    throw new KeyUnavailableException("the Keychain did not keep the key; "
                            + "unlock the login keychain and retry");
                }
            }
            default -> {
                Output o = run(dpapi("Protect"), java.util.Base64.getEncoder()
                        .encodeToString(value.getBytes(StandardCharsets.UTF_8)));
                require(o);
                try {
                    Durable.write(blob(name), o.stdout().strip());
                } catch (IOException e) {
                    throw new KeyUnavailableException("cannot store protected key: "
                            + e.getMessage());
                }
            }
        }
    }

    @Override
    public void delete(String name) throws KeyUnavailableException {
        check(name);
        switch (os) {
            case LINUX -> {
                Output o = run(List.of("secret-tool", "clear", "service", SERVICE, "account", name), null);
                if (o.exit() != 0 && !o.stderr().isBlank()) {
                    throw failed("remove", o);
                }
            }
            case MACOS -> {
                Output o = run(List.of("security", "delete-generic-password", "-s", SERVICE, "-a", name), null);
                if (o.exit() != 0 && o.exit() != MAC_NOT_FOUND) {
                    throw failed("remove", o);
                }
            }
            default -> {
                try {
                    Files.deleteIfExists(blob(name));
                } catch (IOException e) {
                    throw new KeyUnavailableException("cannot remove protected key: " + e.getMessage());
                }
            }
        }
    }

    private Path blob(String name) {
        return home.resolve("keys").resolve(name.replace(':', '_') + ".dpapi");
    }

    /** Base64 in on stdin, DPAPI (CurrentUser), base64 out. */
    private static List<String> dpapi(String operation) {
        String script = "$ErrorActionPreference='Stop';"
                + "Add-Type -AssemblyName System.Security;"
                + "$in=[Convert]::FromBase64String([Console]::In.ReadToEnd().Trim());"
                + "$out=[Security.Cryptography.ProtectedData]::" + operation
                + "($in,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser);"
                + "[Console]::Out.Write([Convert]::ToBase64String($out))";
        return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script);
    }

    private Output run(List<String> command, String stdin) throws KeyUnavailableException {
        try {
            Output o = runner.run(command, stdin);
            if (o.timedOut()) {
                throw new KeyUnavailableException(describe() + " did not answer: it is probably "
                        + "locked. Unlock it (log in to the desktop keyring), then retry.");
            }
            return o;
        } catch (KeyUnavailableException e) {
            throw e;
        } catch (IOException e) {
            throw new KeyUnavailableException(describe() + " is not available: " + e.getMessage()
                    + (os == Os.LINUX ? " (install libsecret-tools and a keyring service)" : ""));
        }
    }

    private void require(Output o) throws KeyUnavailableException {
        if (o.exit() != 0) {
            throw failed("write", o);
        }
    }

    private KeyUnavailableException failed(String operation, Output o) {
        String detail = o.stderr().strip().replaceAll("\\s+", " ");
        if (detail.length() > 200) {
            detail = detail.substring(0, 200);
        }
        return new KeyUnavailableException("cannot " + operation + " the key in " + describe()
                + " (exit " + o.exit() + (detail.isEmpty() ? "" : ": " + detail)
                + "). Unlock it and retry.");
    }

    private static void check(String s) throws KeyUnavailableException {
        if (s == null || !SAFE.matcher(s).matches()) {
            throw new KeyUnavailableException("refusing an unsafe key name or value");
        }
    }

    public static Runner processRunner(int timeoutSeconds) {
        return (command, stdin) -> {
            Process p = new ProcessBuilder(command).start();
            CompletableFuture<byte[]> out = drain(p.getInputStream());
            CompletableFuture<byte[]> err = drain(p.getErrorStream());
            try (var in = p.getOutputStream()) {
                if (stdin != null) {
                    in.write(stdin.getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) {
                // The tool exited early; its exit status explains why.
            }
            try {
                if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return new Output(-1, "", "", true);
                }
                return new Output(p.exitValue(),
                        new String(out.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8),
                        new String(err.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8), false);
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } catch (java.util.concurrent.ExecutionException
                     | java.util.concurrent.TimeoutException e) {
                throw new IOException("cannot read the tool's output", e);
            }
        };
    }

    private static CompletableFuture<byte[]> drain(java.io.InputStream in) {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try (in) {
                result.complete(in.readAllBytes());
            } catch (IOException e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }
}
