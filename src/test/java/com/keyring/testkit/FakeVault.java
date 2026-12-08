package com.keyring.testkit;

import com.keyring.secure.KeyUnavailableException;
import com.keyring.secure.KeyVault;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** In-memory stand-in for the OS key store, with a "locked" switch. */
public final class FakeVault implements KeyVault {
    public final Map<String, String> values = new HashMap<>();
    public boolean locked;
    public int calls;

    @Override
    public Optional<String> get(String name) throws KeyUnavailableException {
        check();
        return Optional.ofNullable(values.get(name));
    }

    @Override
    public void put(String name, String value) throws KeyUnavailableException {
        check();
        values.put(name, value);
    }

    @Override
    public void delete(String name) throws KeyUnavailableException {
        check();
        values.remove(name);
    }

    private void check() throws KeyUnavailableException {
        calls++;
        if (locked) {
            throw new KeyUnavailableException("fake keyring is locked. Unlock it and retry.");
        }
    }

    @Override
    public String describe() {
        return "fake keyring";
    }
}
