package com.keyring.collect;

/** The collector lock is held by another process. Not an error in observers. */
public class CollectorBusyException extends Exception {
    private final long pid;

    public CollectorBusyException(String message, long pid) {
        super(message);
        this.pid = pid;
    }

    public long pid() { return pid; }

    static CollectorBusyException alreadyRunning(java.nio.file.Path homeDir) {
        long pid = CollectorEngine.readHeartbeat(homeDir)
                .map(CollectorEngine.Heartbeat::pid).orElse(-1L);
        return new CollectorBusyException("a collector is already running"
                + (pid > 0 ? " (pid " + pid + ")" : "")
                + "; status and upload still work, but only one collector collects.", pid);
    }
}
