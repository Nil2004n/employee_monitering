package com.keyring.auth;

import com.keyring.agent.SessionStore;
import com.keyring.secure.DataProtector;
import com.keyring.util.Durable;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the current login.
 *
 * <p>Default mode is <b>memory-only</b>: tokens vanish when the process ends.
 * With {@code auth.persist-tokens=true} the application stores them encrypted
 * ({@code auth.enc}) under the profile key held by the OS key store; if that
 * store is unavailable, saving fails rather than writing plaintext. A
 * plaintext {@code auth.json} from Phase 1 is migrated and then removed.
 * (Without a protector — tests only — the legacy plaintext file is used.)
 */
public final class AuthStore {
    private static final String CONTEXT = "auth";

    private final Path plainFile;
    private final Path sealedFile;
    private final boolean persist;
    private final DataProtector protector;
    private volatile AuthState current;
    private volatile boolean signInNeeded;
    private volatile long revision;
    private volatile String problem;
    private final AtomicBoolean loading = new AtomicBoolean();

    public AuthStore(SessionStore store, boolean persist) {
        this(store, persist, null);
    }

    public AuthStore(SessionStore store, boolean persist, DataProtector protector) {
        this.plainFile = store.dir().resolve("auth.json");
        this.sealedFile = store.dir().resolve("auth.enc");
        this.persist = persist;
        this.protector = protector;
        // Loaded on first use: a client that only sends commands to the agent
        // must never wait for a locked key store.
    }

    /** Changes whenever someone signs in or out; background work resumes on it. */
    public long revision() { return revision; }

    /** True after the server rejected this login: only the user can fix it. */
    public boolean signInNeeded() { return signInNeeded; }

    /** Why a stored login cannot be used (for example a locked keyring), or null. */
    public String problem() { return problem; }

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
        if (persist) {
            if (protector == null) {
                Durable.write(plainFile, toJson(state));
            } else {
                protector.retryNow(); // the employee is acting: ask the key store again
                try {
                    writeSealed(toJson(state));
                } catch (IOException e) {
                    throw new IOException("cannot store the sign-in securely: " + e.getMessage()
                            + " Fix the key store, or set auth.persist-tokens=false for "
                            + "memory-only sign-in.", e);
                }
            }
        }
        signInNeeded = false;
        problem = null;
        revision++;
        current = state;
    }

    /** Removes the stored login. The profile key and pending evidence remain. */
    public synchronized void clear() throws IOException {
        signInNeeded = false;
        problem = null;
        revision++;
        current = null;
        Files.deleteIfExists(sealedFile);
        Files.deleteIfExists(plainFile);
    }

    /** The login, loading the stored one if needed. Never queues behind a load. */
    public AuthState current() {
        AuthState s = current;
        if (s != null || !persist || !loading.compareAndSet(false, true)) {
            return s;
        }
        try {
            long before = revision;
            AuthState loaded = loadFile();
            synchronized (this) {
                if (current == null && revision == before) {
                    current = loaded; // unless someone signed in or out meanwhile
                }
                return current;
            }
        } finally {
            loading.set(false);
        }
    }

    /** The login already in memory; never touches the key store. */
    public AuthState cached() { return current; }

    public boolean isPersisting() { return persist; }

    /** Verified before the previous (plaintext) copy is removed. */
    private void writeSealed(String json) throws IOException {
        byte[] sealed = protector.seal(json.getBytes(StandardCharsets.UTF_8), CONTEXT);
        Durable.write(sealedFile, sealed);
        if (!json.equals(new String(protector.open(Files.readAllBytes(sealedFile), CONTEXT),
                StandardCharsets.UTF_8))) {
            throw new IOException("stored sign-in failed verification");
        }
        Files.deleteIfExists(plainFile);
    }

    private AuthState loadFile() {
        try {
            if (protector == null) {
                return Files.isRegularFile(plainFile)
                        ? fromJson(Files.readString(plainFile, StandardCharsets.UTF_8)) : null;
            }
            if (Files.isRegularFile(sealedFile)) {
                AuthState state = fromJson(new String(protector.open(
                        Files.readAllBytes(sealedFile), CONTEXT), StandardCharsets.UTF_8));
                Files.deleteIfExists(plainFile); // finishes an interrupted migration
                problem = null;
                return state;
            }
            if (Files.isRegularFile(plainFile)) {
                String json = Files.readString(plainFile, StandardCharsets.UTF_8);
                AuthState state = fromJson(json);
                writeSealed(json);
                problem = null;
                return state;
            }
            return null;
        } catch (Exception e) {
            // Nothing is deleted: the login returns once the cause is fixed.
            problem = "stored sign-in unavailable: " + e.getMessage();
            return null;
        }
    }

    private static AuthState fromJson(String json) throws IOException {
        JsonIn r = JsonIn.parse(json);
        return new AuthState(r.required("userId"), r.str("email"), r.required("accessToken"),
                r.str("refreshToken"), r.requiredLong("expiresAt"));
    }

    static String toJson(AuthState s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", s.userId());
        m.put("email", s.email());
        m.put("accessToken", s.accessToken());
        m.put("refreshToken", s.refreshToken());
        m.put("expiresAt", s.expiresAt().toEpochMilli());
        return JsonOut.write(m);
    }
}
