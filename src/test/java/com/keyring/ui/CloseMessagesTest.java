package com.keyring.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2 contract: closing a window never stops the agent's collection. */
class CloseMessagesTest {

    @Test
    void noDialogWithoutActiveSession() {
        assertNull(CloseMessages.message(false, "x, RUNNING", true, false));
        assertNull(CloseMessages.message(false, "x, RUNNING", false, false));
    }

    @Test
    void agentKeepsRecordingAfterClose() {
        String msg = CloseMessages.message(true, "abc, RUNNING", true, false);
        assertTrue(msg.contains("keeps running"));
        assertTrue(msg.contains("does not clock you out"));
    }

    @Test
    void pendingRecoveryStaysPaused() {
        String msg = CloseMessages.message(true, "abc, RUNNING", true, true);
        assertTrue(msg.contains("PAUSED"));
        assertTrue(msg.contains("keyring recover"));
    }

    @Test
    void missingAgentWarnsAboutGap() {
        String msg = CloseMessages.message(true, "abc, RUNNING", false, false);
        assertTrue(msg.contains("WARNING"));
        assertTrue(msg.contains("nothing is collecting"));
    }
}
