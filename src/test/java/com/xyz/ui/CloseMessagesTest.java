package com.xyz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CloseMessagesTest {

    @Test
    void noDialogWithoutActiveSession() {
        assertNull(CloseMessages.message(false, "x, RUNNING", true, null));
        assertNull(CloseMessages.message(false, "x, RUNNING", false, 123L));
        assertNull(CloseMessages.message(false, "x, RUNNING", false, null));
    }

    @Test
    void ownCollectorExplainsStopAndOpenSession() {
        String msg = CloseMessages.message(true, "abc, RUNNING", true, null);
        assertNotNull(msg);
        assertTrue(msg.contains("stops"));
        assertTrue(msg.contains("OPEN"));
        assertTrue(msg.contains("xyz collect"));
    }

    @Test
    void separateCollectorKeepsRecording() {
        String msg = CloseMessages.message(true, "abc, ON_BREAK", false, 4242L);
        assertNotNull(msg);
        assertTrue(msg.contains("4242"));
        assertTrue(msg.contains("does not clock you out"));
    }

    @Test
    void noCollectorWarnsAboutGap() {
        String msg = CloseMessages.message(true, "abc, RUNNING", false, null);
        assertNotNull(msg);
        assertTrue(msg.contains("WARNING"));
        assertTrue(msg.contains("nothing is collecting"));
    }
}
