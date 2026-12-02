package com.keyring.ui;

/**
 * Close-dialog copy. Closing a window never changes the session or collection:
 * the background agent owns both. Returns null when no dialog is needed.
 */
public final class CloseMessages {
    private CloseMessages() {}

    /**
     * @param sessionActive    whether a session is still open (RUNNING or ON_BREAK)
     * @param sessionDesc      short session description for the message
     * @param agentRunning     true when the background agent is running
     * @param recoveryPending  true when the agent waits for an acknowledgement
     */
    public static String message(boolean sessionActive, String sessionDesc,
                                 boolean agentRunning, boolean recoveryPending) {
        if (!sessionActive) {
            return null;
        }
        if (!agentRunning) {
            return "WARNING: session " + sessionDesc + " is open but the agent is not running, "
                    + "so nothing is collecting.\n"
                    + "Closing changes nothing; the unrecorded gap keeps growing.\n"
                    + "Clock out, or start the agent (keyring agent start).";
        }
        if (recoveryPending) {
            return "Session " + sessionDesc + " was interrupted and collection is PAUSED.\n"
                    + "It stays paused after this window closes until you acknowledge it "
                    + "(here or with keyring recover) or clock out.";
        }
        return "The KeyRing agent keeps running after this window closes.\n"
                + "Session " + sessionDesc + " stays open; closing does not clock you out "
                + "or stop collection.\n"
                + "Use Clock out (here or with keyring clock-out) to end it.";
    }
}
