package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Foreground-app source and normalization with a fake xprop. No real display is touched. */
class AppSourcesTest {
    static IdleSources.Runner xprop(List<List<String>> seen, String active, String cls) {
        return (cmd, t) -> {
            seen.add(cmd);
            return cmd.contains("-root") ? new IdleSources.Runner.Output(0, active) : new IdleSources.Runner.Output(0, cls);
        };
    }

    static final Map<String, String> X11 = Map.of("DISPLAY", ":0");

    @Test
    void readsOnlyTheWindowClassNeverTheTitle() {
        List<List<String>> seen = new ArrayList<>();
        AppSource s = AppSources.detect("Linux", X11, xprop(seen, "_NET_ACTIVE_WINDOW(WINDOW): window id # 0x3a00007\n",
                "WM_CLASS(STRING) = \"Navigator\", \"Firefox\"\nWM_NAME(STRING) = \"secret bank statement\"\n"));
        AppSource.Reading r = s.read();
        assertEquals(IdleSource.State.OK, r.state());
        assertEquals("firefox", r.appId());
        assertFalse(r.toString().contains("secret"));
        assertEquals(List.of("xprop", "-root", "_NET_ACTIVE_WINDOW"), seen.get(0));
        assertEquals(List.of("xprop", "-id", "0x3a00007", "WM_CLASS"), seen.get(1));
        for (List<String> c : seen) {
            assertFalse(String.join(" ", c).contains("NAME"), "the title property is never requested");
        }
    }

    @Test
    void noActiveWindowSupportMissingToolAndDeadWindowAreReportedNotGuessed() {
        assertEquals(IdleSource.State.UNSUPPORTED, AppSources.detect("Linux", X11,
                xprop(new ArrayList<>(), "_NET_ACTIVE_WINDOW: not found.\n", "")).read().state());
        assertEquals(IdleSource.State.FAILED, AppSources.detect("Linux", X11,
                xprop(new ArrayList<>(), "_NET_ACTIVE_WINDOW(WINDOW): window id # 0x0\n", "")).read().state());
        IdleSources.Runner missing = (c, t) -> {
            throw new IOException("Cannot run program \"xprop\": error=2, No such file or directory");
        };
        AppSource.Reading m = AppSources.detect("Linux", X11, missing).read();
        assertEquals(IdleSource.State.UNSUPPORTED, m.state());
        assertTrue(m.detail().contains("not installed"));
        IdleSources.Runner dead = (c, t) -> new IdleSources.Runner.Output(c.contains("-root") ? 0 : 1,
                c.contains("-root") ? "# 0x5" : "");
        assertEquals(IdleSource.State.FAILED, AppSources.detect("Linux", X11, dead).read().state());
    }

    @Test
    void waylandNoDisplayAndOtherSystemsAreUnsupported() {
        IdleSources.Runner never = (c, t) -> {
            throw new AssertionError("must not run a tool");
        };
        assertEquals(IdleSource.State.UNSUPPORTED, AppSources.detect("Linux",
                Map.of("XDG_SESSION_TYPE", "wayland", "DISPLAY", ":0"), never).read().state());
        assertEquals(IdleSource.State.UNSUPPORTED, AppSources.detect("Linux", Map.of(), never).read().state());
        assertEquals("Windows foreground process name", AppSources.detect("Windows 11", X11, never).name()); // own source, no Linux tool
        assertEquals(IdleSource.State.UNSUPPORTED, AppSources.detect("Mac OS X", X11, never).read().state());
    }

    @Test
    void normalizationKeepsAnIdNotAPathOrAName() {
        assertEquals("firefox", AppSources.normalize("Firefox"));
        assertEquals("google-chrome", AppSources.normalize("Google-chrome"));
        assertEquals("code", AppSources.normalize("/usr/share/code/Code.exe".replace("Code.exe", "code")));
        assertEquals("notepad", AppSources.normalize("C:\\Windows\\Notepad.exe"));
        assertNull(AppSources.normalize("  "));
        assertNull(AppSources.normalize("///"));
        assertEquals(64, AppSources.normalize("a".repeat(200)).length());
        assertEquals("my-app-1", AppSources.normalize("My App (1)"));
    }

    @Test
    void theNamingModeDecidesWhatMayBeNamed() {
        assertEquals("firefox", AppSources.apply("firefox", "named", Set.of()));
        assertEquals("OTHER", AppSources.apply("firefox", "allowlist", Set.of("code")));
        assertEquals("code", AppSources.apply("code", "allowlist", Set.of("code")));
        assertEquals("OTHER", AppSources.apply(null, "named", Set.of()));
    }
}
