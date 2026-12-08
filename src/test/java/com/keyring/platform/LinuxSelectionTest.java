package com.keyring.platform;

import com.keyring.activity.AppSource;
import com.keyring.activity.AppSources;
import com.keyring.activity.IdleSource;
import com.keyring.activity.IdleSources;
import com.keyring.collect.probe.Platform;
import com.keyring.secure.OsKeyVault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterization: pins what the platform factories chose BEFORE the consolidation, so a refactor that
 * changes Linux behaviour fails. Pure selection with strings and fakes.
 */
class LinuxSelectionTest {
    private static final IdleSources.Runner NO_RUN = (c, t) -> new IdleSources.Runner.Output(1, "");

    @Test
    void linuxX11SelectsTheXToolSources() {
        AppSource app = AppSources.detect("Linux", Map.of("DISPLAY", ":0"), NO_RUN);
        assertEquals("xprop (_NET_ACTIVE_WINDOW, WM_CLASS)", app.name());
        IdleSource idle = IdleSources.detect("Linux", Map.of("DISPLAY", ":0"), null, NO_RUN);
        assertEquals("xprintidle", idle.name());
    }

    @Test
    void linuxWaylandAndNoDisplayStayUnsupportedWithAReason() {
        var wl = Map.of("XDG_SESSION_TYPE", "wayland", "DISPLAY", ":0");
        var a = AppSources.detect("Linux", wl, NO_RUN).read();
        assertEquals(IdleSource.State.UNSUPPORTED, a.state());
        assertTrue(a.detail().contains("Wayland"), a.detail());
        var none = IdleSources.detect("Linux", Map.of(), null, NO_RUN).read();
        assertEquals(IdleSource.State.UNSUPPORTED, none.state());
        assertTrue(none.detail().contains("no display"), none.detail());
    }

    @Test
    void otherOperatingSystemsNeverUseALinuxCommand() {
        assertEquals("Windows GetLastInputInfo", IdleSources.detect("Windows 11", Map.of("DISPLAY", ":0"), null, NO_RUN).name());
        assertEquals("Windows foreground process name", AppSources.detect("Windows 11", Map.of("DISPLAY", ":0"), NO_RUN).name());
        for (String os : List.of("Mac OS X")) {
            var calls = new java.util.ArrayList<List<String>>();
            IdleSources.Runner rec = (c, t) -> {
                calls.add(c);
                return new IdleSources.Runner.Output(0, "5");
            };
            assertEquals(IdleSource.State.UNSUPPORTED, AppSources.detect(os, Map.of("DISPLAY", ":0"), rec).read().state());
            assertEquals(IdleSource.State.UNSUPPORTED, IdleSources.detect(os, Map.of("DISPLAY", ":0"), null, rec).read().state());
            assertTrue(calls.isEmpty(), os + " must not run xprop/xprintidle: " + calls);
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void onThisLinuxHostTheFactoriesChooseTheLinuxImplementations(@TempDir Path home) {
        assertEquals(HostOs.LINUX, HostOs.current());
        assertTrue(new OsKeyVault(OsKeyVault.Os.LINUX, home, (c, s) -> null).describe().contains("secret-tool"));
        assertTrue(OsKeyVault.forCurrentOs(home).describe().contains("secret-tool"));
        assertEquals(Platform.Os.LINUX, Platform.current().os());
        assertDoesNotThrow(Autostart::currentOs);
        assertEquals(Autostart.Os.LINUX, assertDoesNotThrow(Autostart::currentOs));
    }

    @Test
    void linuxStartupFilesAreUnchanged(@TempDir Path home) {
        var a = new Autostart(Autostart.Os.LINUX, home, c -> 0, List.of("java"));
        assertEquals(List.of(home.resolve(".config/systemd/user/keyring-agent.service"),
                home.resolve(".config/autostart/keyring-agent.desktop")), a.files());
    }
}
