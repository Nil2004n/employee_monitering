package com.keyring.secure;

import java.io.IOException;

/** A sealed record that is structurally damaged or fails authentication: unreadable for good, not a transient key-store problem. */
public class DamagedRecordException extends IOException {
    private static final long serialVersionUID = 1L;

    public DamagedRecordException(String message) {
        super(message);
    }

    public DamagedRecordException(String message, Throwable cause) {
        super(message, cause);
    }
}
