package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.platform.HostOs;
import com.keyring.platform.PlatformCapabilities;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Windows collectors with fakes only: no Windows API, PowerShell or registry is touched. Not a Windows result. */
class WindowsPortTest {
    private static WindowsProbe probe(String... answers) {
        Deque<String> q = new ArrayDeque<>(List.of(answers));
        return new WindowsProbe(() -> new WindowsProbe.Exchange() {
            @Override public String ask(long t) throws IOException {
                String a = q.poll();
                if (a == null) throw new IOException("closed");
                if (a.equals("FAIL")) throw new IOException("boom");
                return a;
            }
            @Override public void close() {}
        });
    }

    @Test void parsesIdleAndProcess() throws Exception {
        assertEquals(new WindowsProbe.Sample(1500, "chrome"), WindowsProbe.parse("1500|chrome"));
        assertThrows(IOException.class, () -> WindowsProbe.parse("garbage"));
        assertThrows(IOException.class, () -> WindowsProbe.parse(null));
    }

    @Test void idleAndAppReadFromOneProbe() {
        WindowsProbe p = probe("2500|Code.exe", "100|notepad");
        IdleSource.Reading idle = WindowsProbe.idleSource(p).read();
        assertEquals(IdleSource.State.OK, idle.state());
        assertEquals(2500, idle.idleMs());
        AppSource.Reading app = WindowsProbe.appSource(p).read();
        assertEquals("notepad", app.appId());
    }

    @Test void unknownIdleOrNoWindowIsAGapNotZero() {
        WindowsProbe p = probe("-1|", "5|");
        assertEquals(IdleSource.State.FAILED, WindowsProbe.idleSource(p).read().state());
        assertEquals(IdleSource.State.FAILED, WindowsProbe.appSource(p).read().state());
    }

    @Test void restartsOnceThenReportsFailure() {
        WindowsProbe p = probe("FAIL", "10|x");
        assertEquals(IdleSource.State.OK, WindowsProbe.idleSource(p).read().state());
        assertEquals(IdleSource.State.FAILED, WindowsProbe.idleSource(probe("FAIL", "FAIL")).read().state());
    }

    @Test void theFirstAskAfterAStartWaitsLongerThanLaterOnes() throws Exception {
        java.util.List<Long> waits = new java.util.ArrayList<>();
        WindowsProbe p = new WindowsProbe(() -> new WindowsProbe.Exchange() {
            @Override public String ask(long t) { waits.add(t); return "1|x"; }
            @Override public void close() {}
        });
        p.sample(8000);
        p.sample(8000);
        assertEquals(List.of(WindowsProbe.COLD_START_MS, 8000L), waits);
    }

    @Test void helperNeverAsksForATitleOrCommandLine() {
        String s = WindowsProbe.SCRIPT.toLowerCase();
        assertFalse(s.contains("getwindowtext"));
        assertFalse(s.contains("mainwindowtitle"));
        assertFalse(s.contains("commandline"));
    }

    @Test void windowsCollectorsStayRefusedWithoutTheSwitch() {
        for (String f : List.of("activity", "apps", "domains", "screenshots", "monitor")) {
            assertNotNull(PlatformCapabilities.refusal(HostOs.WINDOWS, f, Map.of()), f);
            assertNull(PlatformCapabilities.refusal(HostOs.WINDOWS, f,
                    Map.of(PlatformCapabilities.EXPERIMENTAL_ENV, "1")), f);
        }
        // live evidence stays refused on Windows, and macOS stays unsupported even with the switch
        assertNotNull(PlatformCapabilities.refusal(HostOs.WINDOWS, "live-evidence", Map.of(PlatformCapabilities.EXPERIMENTAL_ENV, "1")));
        assertNotNull(PlatformCapabilities.refusal(HostOs.MACOS, "apps", Map.of(PlatformCapabilities.EXPERIMENTAL_ENV, "1")));
        assertNull(PlatformCapabilities.refusal(HostOs.LINUX, "apps", Map.of()));
    }

    @Test void consentVersionsAreOnlySuffixedOnWindows() {
        boolean win = HostOs.current() == HostOs.WINDOWS;
        assertEquals(win ? "+windows-1" : "", ActivitySettings.osSuffix());
        assertEquals("app-usage/2:named" + (win ? "+windows-1" : ""), ActivitySettings.appsVersion("named", java.util.Set.of()));
    }

    @Test void registryAndLauncherForWindows() {
        List<String> add = BrowserInstaller.registryAdd("firefox", Path.of("C:/u/m.json"));
        assertEquals("reg.exe", add.get(0));
        assertTrue(add.get(2).startsWith("HKCU\\Software\\Mozilla\\NativeMessagingHosts\\"));
        assertTrue(BrowserInstaller.registryDelete("google-chrome").get(2).startsWith("HKCU\\Software\\Google\\Chrome\\"));
        for (String b : BrowserInstaller.WINDOWS_REGISTRY.keySet()) {
            assertTrue(BrowserInstaller.WINDOWS_REGISTRY.get(b).startsWith("HKCU\\"), "per-user only: " + b);
        }
        String cmd = BrowserInstaller.windowsLauncherText(List.of("C:\\k\\runtime\\bin\\java.exe", "-cp", "a b", "x.Main", "native-host"), "C:\\h");
        assertTrue(cmd.startsWith("@echo off\r\n"));
        assertTrue(cmd.contains("set \"KEYRING_HOME=C:\\h\""));
        assertTrue(cmd.contains("\"a b\""));
        assertFalse(cmd.toLowerCase().contains("javaw"));
    }

    @Test void aConfiguredIdleCommandIsHonouredOnWindowsToo() {
        IdleSources.Runner r = (c, t) -> new IdleSources.Runner.Output(0, "42");
        IdleSource src = IdleSources.detect("Windows 11", Map.of(), "mycmd", r);
        assertEquals("configured idle command", src.name());
        assertEquals(42, src.read().idleMs());
    }
}
