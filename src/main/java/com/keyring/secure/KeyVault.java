package com.keyring.secure;

import java.util.Optional;

/** OS-protected storage for one small secret per name. */
public interface KeyVault {
    /** The stored value, empty when the store answered that there is none. */
    Optional<String> get(String name) throws KeyUnavailableException;

    void put(String name, String value) throws KeyUnavailableException;

    /** Human-readable backend name for status and errors. */
    String describe();
}
