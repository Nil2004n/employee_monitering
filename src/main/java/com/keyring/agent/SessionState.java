package com.keyring.agent;

/** Authoritative session states. Single-writer: only AgentService mutates. */
public enum SessionState {
    /** No active local session. */
    CLOCKED_OUT,
    /** Clocked in; work collection allowed. */
    RUNNING,
    /** Clocked in but paused; collection must be stopped. */
    ON_BREAK
}
