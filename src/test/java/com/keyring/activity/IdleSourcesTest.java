package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Source selection and parsing with fake command runners. No real display is touched. */
class IdleSourcesTest {
    static IdleSources.Runner printing(int exit, String out) {
        return (cmd, t) -> new IdleSources.Runner.Output(exit, out);
    }

    static final IdleSources.Runner MISSING = (cmd, t) -> {
        throw new IOException("Cannot run program \"xprintidle\": error=2, No such file or directory");
    };

    @Test
    void x11UsesXprintidleAndParsesMilliseconds() {
        IdleSource s = IdleSources.detect("Linux", Map.of("DISPLAY", ":0"), null, printing(0, "1234\n"));
        assertEquals("xprintidle", s.name());
        IdleSource.Reading r = s.read();
        assertEquals(IdleSource.State.OK, r.state());
        assertEquals(1234, r.idleMs());
    }

    @Test
    void aMissingToolIsUnsupportedNotZeroIdle() {
        IdleSource.Reading r = IdleSources.detect("Linux", Map.of("DISPLAY", ":0"), null, MISSING).read();
        assertEquals(IdleSource.State.UNSUPPORTED, r.state());
        assertTrue(r.detail().contains("not installed"));
    }

    @Test
    void garbageOrAFailingToolIsFailed() {
        assertEquals(IdleSource.State.FAILED,
                IdleSources.detect("Linux", Map.of("DISPLAY", ":0"), null, printing(0, "no display")).read().state());
        assertEquals(IdleSource.State.FAILED,
                IdleSources.detect("Linux", Map.of("DISPLAY", ":0"), null, printing(1, "")).read().state());
    }

    @Test
    void waylandWithoutGnomeIsUnsupportedAndGnomeUsesTheIdleMonitor() {
        Map<String, String> sway = Map.of("XDG_SESSION_TYPE", "wayland", "XDG_CURRENT_DESKTOP", "sway", "DISPLAY", ":0");
        IdleSource s = IdleSources.detect("Linux", sway, null, printing(0, "1"));
        assertEquals(IdleSource.State.UNSUPPORTED, s.read().state());
        assertTrue(s.read().detail().contains("Wayland"));

        Map<String, String> gnome = Map.of("XDG_SESSION_TYPE", "wayland", "XDG_CURRENT_DESKTOP", "ubuntu:GNOME");
        IdleSource g = IdleSources.detect("Linux", gnome, null, printing(0, "(uint64 4200,)\n"));
        assertEquals("GNOME IdleMonitor", g.name());
        assertEquals(4200, g.read().idleMs());
    }

    @Test
    void noDisplayAndOtherSystemsAreUnsupported() {
        assertEquals(IdleSource.State.UNSUPPORTED,
                IdleSources.detect("Linux", Map.of(), null, printing(0, "1")).read().state());
        assertEquals(IdleSource.State.UNSUPPORTED,
                IdleSources.detect("Windows 11", Map.of(), null, printing(0, "1")).read().state());
        assertEquals(IdleSource.State.UNSUPPORTED,
                IdleSources.detect("Mac OS X", Map.of(), null, printing(0, "1")).read().state());
    }

    @Test
    void aConfiguredCommandReplacesAutoDetection() {
        List<List<String>> seen = new java.util.ArrayList<>();
        IdleSource s = IdleSources.detect("Linux", Map.of(), "/opt/idle", (cmd, t) -> {
            seen.add(cmd);
            return new IdleSources.Runner.Output(0, "77");
        });
        assertEquals(77, s.read().idleMs());
        assertEquals(List.of(List.of("/opt/idle")), seen);
    }
}
