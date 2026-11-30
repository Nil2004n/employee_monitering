package com.xyz.auth;

/** Authentication failed, was cancelled, or timed out. Never carries tokens. */
public class AuthException extends Exception {
    public AuthException(String message) {
        super(message);
    }

    public AuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
