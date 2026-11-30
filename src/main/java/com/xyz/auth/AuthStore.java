package com.xyz.auth;

import com.xyz.agent.SessionStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

/**
 * Holds the current login.
 *
 * <p>Default mode is <b>memory-only</b>: tokens vanish when the process ends.
 * File persistence ({@code auth.json}, owner-only 0600) is used only when the
 * user explicitly opts in with {@code auth.persist-tokens=true}, and login
 * prints a warning in that case. Refresh tokens are never stored silently in
 * plaintext; OS-keyring integration is deferred hardening (see status.md).
 */
public final class AuthStore {
    private final Path file;
    private final boolean persist;
    private volatile AuthState current;
    private volatile boolean signInNeeded;
    private volatile long revision;

    public AuthStore(SessionStore store, boolean persist) {
        this(store.dir().resolve("auth.json"), persist);
    }

    AuthStore(Path file, boolean persist) {
        this.file = file;
        this.persist = persist;
        this.current = loadFile();
    }

    /** Changes whenever someone signs in or out; background work resumes on it. */
    public long revision() { return revision; }

    /** True after the server rejected this login: only the user can fix it. */
    public boolean signInNeeded() { return signInNeeded; }

    /** Keeps the identity (for attribution) but stops further automatic attempts. */
    public synchronized void markSignInNeeded() {
        signInNeeded = true;
    }

    /** Stores a refreshed token unless the user signed out or in again meanwhile. */
    public synchronized boolean saveRefreshed(AuthState previous, AuthState fresh)
            throws IOException {
        if (current != previous) {
            return false;
        }
        save(fresh);
        return true;
    }

    public synchronized void save(AuthState state) throws IOException {
        signInNeeded = false;
        revision++;
        current = state;
        if (persist) {
            Files.writeString(file, toJson(state), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(file, EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE));
            } catch (IOException | UnsupportedOperationException ignored) {
                // Best effort (non-POSIX).
            }
        }
    }

    public synchronized void clear() throws IOException {
        signInNeeded = false;
        revision++;
        current = null;
        Files.deleteIfExists(file);
    }

    public AuthState current() {
        AuthState s = current;
        if (s == null && persist) {
            s = loadFile();
            current = s;
        }
        return s;
    }

    public boolean isPersisting() { return persist; }

    private AuthState loadFile() {
        try {
            if (!persist || !Files.isRegularFile(file)) {
                return null;
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            String uid = str(json, "userId");
            String email = opt(json, "email");
            String at = str(json, "accessToken");
            String rt = opt(json, "refreshToken");
            long exp = Long.parseLong(req(json, "expiresAt"));
            if (uid == null || at == null) {
                return null;
            }
            return new AuthState(uid, email, at, rt, exp);
        } catch (Exception e) {
            return null; // Corrupt cache is not fatal; user logs in again.
        }
    }

    static String toJson(AuthState s) {
        return "{\"userId\":" + q(s.userId()) + ",\"email\":" + q(s.email())
                + ",\"accessToken\":" + q(s.accessToken())
                + ",\"refreshToken\":" + q(s.refreshToken())
                + ",\"expiresAt\":" + s.expiresAt().toEpochMilli() + "}";
    }

    private static String q(String v) {
        return v == null ? "null"
                : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String req(String json, String key) {
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return null;
        }
        int e = i + k.length();
        while (e < json.length() && ",}".indexOf(json.charAt(e)) < 0) {
            e++;
        }
        String t = json.substring(i + k.length(), e).trim();
        return "null".equals(t) ? null : t;
    }

    private static String str(String json, String key) {
        String v = req(json, key);
        return v != null && v.startsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    private static String opt(String json, String key) {
        return str(json, key);
    }
}
