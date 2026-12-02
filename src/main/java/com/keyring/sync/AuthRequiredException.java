package com.keyring.sync;

import com.keyring.auth.ConfigException;

/** Only an interactive sign-in can fix this; background retries must stop. */
public class AuthRequiredException extends ConfigException {
    public AuthRequiredException(String message) {
        super(message);
    }
}
