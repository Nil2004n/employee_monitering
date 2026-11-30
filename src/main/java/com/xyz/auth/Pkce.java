package com.xyz.auth;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** PKCE (S256) parameters plus a CSRF state token. */
public final class Pkce {
    private final String verifier;
    private final String challenge;
    private final String state;

    private Pkce(String verifier, String challenge, String state) {
        this.verifier = verifier;
        this.challenge = challenge;
        this.state = state;
    }

    public static Pkce generate() {
        SecureRandom random = new SecureRandom();
        byte[] v = new byte[48];
        random.nextBytes(v);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(v);
        byte[] s = new byte[24];
        random.nextBytes(s);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(s);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            String challenge = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(sha.digest(
                            verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            return new Pkce(verifier, challenge, state);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public String verifier() { return verifier; }
    public String challenge() { return challenge; }
    public String state() { return state; }
}
