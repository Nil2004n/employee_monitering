package com.keyring.auth;

/** Authentication failed, was cancelled, or timed out. Never carries tokens. */
public class AuthException extends Exception {
    private final int httpStatus;

    public AuthException(String message) {
        super(message);
        this.httpStatus = 0;
    }

    public AuthException(String message, int httpStatus) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public AuthException(String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = 0;
    }

    /** HTTP status of a server refusal, or 0. 401 = token, 403 = policy. */
    public int httpStatus() {
        return httpStatus;
    }
}
