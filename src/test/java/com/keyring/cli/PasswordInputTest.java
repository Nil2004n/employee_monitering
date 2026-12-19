package com.keyring.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** {@code keyring login --password-stdin} must not treat a byte-order mark in front of the piped password as part of it. */
class PasswordInputTest {

    @Test
    void aLeadingByteOrderMarkIsDropped() {
        assertEquals("right-pw", Main.stripByteOrderMark("﻿right-pw"));
    }

    @Test
    void aPasswordWithoutOneIsUntouched() {
        assertEquals("right-pw", Main.stripByteOrderMark("right-pw"));
        assertEquals("a﻿b", Main.stripByteOrderMark("a﻿b"), "only a leading mark is dropped");
        assertEquals("", Main.stripByteOrderMark(""));
    }

    @Test
    void noInputStaysNoInput() {
        assertNull(Main.stripByteOrderMark(null));
    }
}
