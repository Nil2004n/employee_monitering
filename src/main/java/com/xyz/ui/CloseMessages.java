package com.xyz.ui;

/**
 * Pure close-dialog copy for the three collector-ownership modes.
 * Returns null when no dialog is needed (no active session).
 */
public final class CloseMessages {
    private CloseMessages() {}

    /**
     * @param sessionActive  whether a session is still open (RUNNING or ON_BREAK)
     * @param sessionDesc    short session description for the message
     * @param ownCollecting  true when this window owns the collector lock
     * @param separatePid    pid of a separate live collector, or null
     */
    public static String message(boolean sessionActive, String sessionDesc,
                                 boolean ownCollecting, Long separatePid) {
        if (!sessionActive) {
            return null;
        }
        if (ownCollecting) {
            return "This window's collector stops when it closes.\n"
                    + "Session " + sessionDesc + " stays OPEN (not clocked out).\n"
                    + "Pending local records stay on this machine.\n"
                    + "Clock out first, or close and run xyz collect to resume recording.";
        }
        if (separatePid != null) {
            return "A separate collector (pid " + separatePid
                    + ") keeps recording after this window closes.\n"
                    + "Session " + sessionDesc + " stays open; closing does not clock you out.\n"
                    + "Use Clock out (here or via xyz) to end it, then Upload.";
        }
        return "WARNING: session " + sessionDesc + " is RUNNING but nothing is collecting.\n"
                + "Closing changes nothing; the unrecorded gap keeps growing.\n"
                + "Clock out, or run xyz collect (or reopen this window) to resume recording.";
    }
}
