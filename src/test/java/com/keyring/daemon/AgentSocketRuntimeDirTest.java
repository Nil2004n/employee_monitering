package com.keyring.daemon;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.platform.HostOs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentSocketRuntimeDirTest {
    @Test
    void linuxUsesTheRuntimeDirAndWindowsAPerUserFolder(@TempDir Path tmp) throws Exception {
        assertEquals("/run/user/1", AgentSocket.runtimeDir(Map.of("XDG_RUNTIME_DIR", "/run/user/1"), HostOs.LINUX));
        assertNull(AgentSocket.runtimeDir(Map.of(), HostOs.WINDOWS), "no LOCALAPPDATA: no fallback, the long-path error stays");
        String dir = AgentSocket.runtimeDir(Map.of("LOCALAPPDATA", tmp.toString()), HostOs.WINDOWS);
        assertEquals(tmp.resolve("keyring-run").toString(), dir);
        assertTrue(Files.isDirectory(Path.of(dir)));
    }

    @Test
    void aLongProfilePathFallsBackWhenARuntimeDirExists(@TempDir Path tmp) throws Exception {
        Path longHome = tmp.resolve("x".repeat(120));
        Files.createDirectories(longHome);
        Path run = Files.createDirectories(tmp.resolve("r"));
        Path sock = AgentSocket.path(longHome, run.toString());
        assertTrue(sock.startsWith(run));
        assertThrows(java.io.IOException.class, () -> AgentSocket.path(longHome, null));
    }
}
