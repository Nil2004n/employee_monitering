package com.xyz.auth;

import java.io.IOException;

/** The server could not be reached (offline, DNS, TLS, timeout). Retryable. */
public class NetworkException extends IOException {
    public NetworkException(String message, Throwable cause) {
        super(message, cause);
    }
}
