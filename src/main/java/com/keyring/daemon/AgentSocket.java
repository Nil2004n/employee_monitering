package com.keyring.daemon;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Location of the local control socket. It is a Unix domain socket (also
 * available on Windows 10+), so there is no network listener of any kind.
 * It normally lives inside the owner-only profile directory.
 */
public final class AgentSocket {
    /** sun_path is 104-108 bytes depending on the OS. */
    static final int MAX_PATH_BYTES = 100;

    private AgentSocket() {}

    public static Path path(Path home) throws IOException {
        // The fallback folder is prepared only if the normal path does not fit: a lookup (keyring status) has no side effect otherwise.
        return pathWithFallback(home, () -> runtimeDir(System.getenv(), com.keyring.platform.HostOs.current()));
    }

    /** Supplies the fallback directory on demand; may create and secure it. */
    interface RuntimeDirSupplier {
        String get() throws IOException;
    }

    /**
     * The per-user directory used when the profile path is too long for a socket. Linux: XDG_RUNTIME_DIR. Windows has none, so a
     * folder under the user's own LOCALAPPDATA is created and restricted to the owner (fails closed if that cannot be done).
     */
    static String runtimeDir(java.util.Map<String, String> env, com.keyring.platform.HostOs os) throws IOException {
        if (os != com.keyring.platform.HostOs.WINDOWS) {
            return env.get("XDG_RUNTIME_DIR");
        }
        String local = env.get("LOCALAPPDATA");
        if (local == null || local.isBlank()) {
            return null;
        }
        Path dir = Path.of(local, "keyring-run");
        Files.createDirectories(dir);
        com.keyring.platform.ProfileAccess.secureDirectory(dir);
        return dir.toString();
    }

    static Path path(Path home, String runtimeDir) throws IOException {
        return pathWithFallback(home, () -> runtimeDir);
    }

    static Path pathWithFallback(Path home, RuntimeDirSupplier fallback) throws IOException {
        Path normal = home.toAbsolutePath().normalize().resolve("agent.sock");
        if (fits(normal)) {
            return normal;
        }
        // Long profile path: use the per-user runtime directory (0700, owned by
        // the user). A world-writable temp dir is deliberately not a fallback.
        String runtimeDir;
        try {
            runtimeDir = fallback.get();
        } catch (IOException e) {
            throw new IOException("profile path is too long for a local socket (" + normal
                    + ") and the private fallback folder could not be prepared or secured (" + e.getMessage()
                    + "); set KEYRING_HOME to a shorter directory", e);
        }
        if (runtimeDir != null && !runtimeDir.isBlank() && Files.isDirectory(Path.of(runtimeDir))) {
            Path alternative = Path.of(runtimeDir, "keyring-" + shortHash(normal.toString()) + ".sock");
            if (fits(alternative)) {
                return alternative;
            }
        }
        throw new IOException("profile path is too long for a local socket (" + normal
                + "); set KEYRING_HOME to a shorter directory");
    }

    private static boolean fits(Path p) {
        return p.toString().getBytes(StandardCharsets.UTF_8).length <= MAX_PATH_BYTES;
    }

    private static String shortHash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
