package com.keyring.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One local work session. Mutable only inside {@link AgentService};
 * UI and CLI receive snapshots and must never keep authoritative copies.
 */
public final class Session {
    private final String sessionId;
    private final String workspaceCode;
    private final String employeeId;
    private final long clockInEpochMilli;
    private final Long clockOutEpochMilli; // null = not clocked out
    private final SessionState state;
    private final String breakReason; // null unless ON_BREAK
    private final Long breakStartEpochMilli; // null unless ON_BREAK
    private final List<SessionEvent> events; // lifecycle log, oldest first

    public Session(String sessionId, String workspaceCode, String employeeId,
                   long clockInEpochMilli, Long clockOutEpochMilli,
                   SessionState state, String breakReason,
                   Long breakStartEpochMilli) {
        this(sessionId, workspaceCode, employeeId, clockInEpochMilli,
                clockOutEpochMilli, state, breakReason, breakStartEpochMilli, List.of());
    }

    public Session(String sessionId, String workspaceCode, String employeeId,
                   long clockInEpochMilli, Long clockOutEpochMilli,
                   SessionState state, String breakReason,
                   Long breakStartEpochMilli, List<SessionEvent> events) {
        this.sessionId = Objects.requireNonNull(sessionId);
        this.workspaceCode = Objects.requireNonNull(workspaceCode);
        this.employeeId = employeeId; // nullable in Phase 1 local mode
        this.clockInEpochMilli = clockInEpochMilli;
        this.clockOutEpochMilli = clockOutEpochMilli;
        this.state = Objects.requireNonNull(state);
        this.breakReason = breakReason;
        this.breakStartEpochMilli = breakStartEpochMilli;
        this.events = Collections.unmodifiableList(new ArrayList<>(events));
    }

    /** Idle snapshot: no active session. */
    public static Session idle() {
        return new Session("none", "none", null, 0L, null, SessionState.CLOCKED_OUT, null, null);
    }

    public boolean isActive() {
        return state == SessionState.RUNNING || state == SessionState.ON_BREAK;
    }

    /** True when work collection must be stopped (break or clocked out). */
    public boolean isCollectionPaused() {
        return state != SessionState.RUNNING;
    }

    public String sessionId() { return sessionId; }
    public String workspaceCode() { return workspaceCode; }
    public String employeeId() { return employeeId; }
    public long clockInEpochMilli() { return clockInEpochMilli; }
    public Long clockOutEpochMilli() { return clockOutEpochMilli; }
    public SessionState state() { return state; }
    public String breakReason() { return breakReason; }
    public Long breakStartEpochMilli() { return breakStartEpochMilli; }
    /** Lifecycle events, oldest first. Empty for sessions from older builds. */
    public List<SessionEvent> events() { return events; }

    public Instant clockInTime() {
        return clockInEpochMilli == 0L ? null : Instant.ofEpochMilli(clockInEpochMilli);
    }

    @Override
    public String toString() {
        return "Session{id=" + sessionId + ", ws=" + workspaceCode
                + ", state=" + state + ", in=" + clockInEpochMilli
                + ", out=" + clockOutEpochMilli + "}";
    }
}
