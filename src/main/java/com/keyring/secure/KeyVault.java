package com.keyring.secure;

import java.util.Optional;

/** OS-protected storage for one small secret per name. */
public interface KeyVault {
    /** The stored value, empty when the store answered that there is none. */
    Optional<String> get(String name) throws KeyUnavailableException;

    void put(String name, String value) throws KeyUnavailableException;

    /** Removes the entry (no error when there is none). Used only by the explicit local-data deletion. */
    default void delete(String name) throws KeyUnavailableException {
        throw new KeyUnavailableException(describe() + " cannot remove entries");
    }

    /** Human-readable backend name for status and errors. */
    String describe();
}
