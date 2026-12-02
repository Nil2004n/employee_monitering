package com.keyring.auth;

import java.time.Instant;
import java.util.Objects;

/**
 * Authenticated identity + tokens. Tokens never appear in {@code toString},
 * logs, or {@code session.json}.
 */
public final class AuthState {
    private final String userId;
    private final String email;
    private final String accessToken;
    private final String refreshToken;
    private final long expiresAtEpochMilli;

    public AuthState(String userId, String email, String accessToken,
                     String refreshToken, long expiresAtEpochMilli) {
        this.userId = Objects.requireNonNull(userId);
        this.email = email;
        this.accessToken = Objects.requireNonNull(accessToken);
        this.refreshToken = refreshToken;
        this.expiresAtEpochMilli = expiresAtEpochMilli;
    }

    public String userId() { return userId; }
    public String email() { return email; }
    public String accessToken() { return accessToken; }
    public String refreshToken() { return refreshToken; }

    public boolean isExpired() {
        return System.currentTimeMillis() + 60_000 >= expiresAtEpochMilli;
    }

    public Instant expiresAt() { return Instant.ofEpochMilli(expiresAtEpochMilli); }

    /** Safe one-line summary for logs and status screens. */
    public String describe() {
        return "user " + userId + (email == null ? "" : " <" + email + ">")
                + " (expires " + expiresAt() + ")";
    }

    @Override
    public String toString() {
        return describe();
    }
}
