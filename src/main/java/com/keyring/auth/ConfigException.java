package com.keyring.auth;

/** Configuration is missing or invalid. Message names what to set, never secret values. */
public class ConfigException extends Exception {
    public ConfigException(String message) {
        super(message);
    }
}
