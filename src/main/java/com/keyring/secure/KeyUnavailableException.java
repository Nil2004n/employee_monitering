package com.keyring.secure;

import java.io.IOException;

/** The OS key store cannot supply the profile key. Nothing was lost or deleted. */
public class KeyUnavailableException extends IOException {
    public KeyUnavailableException(String message) {
        super(message);
    }
}
