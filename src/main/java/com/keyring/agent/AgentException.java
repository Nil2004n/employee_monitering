package com.keyring.agent;

/** Checked error for invalid session operations (duplicate start, bad transition, ...). */
public class AgentException extends Exception {
    public AgentException(String message) {
        super(message);
    }
}
