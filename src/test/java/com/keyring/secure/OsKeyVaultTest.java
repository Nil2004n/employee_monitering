package com.keyring.secure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Tool invocation and result handling only; real OS behaviour is checked separately. */
class OsKeyVaultTest {
    private final List<List<String>> commands = new ArrayList<>();

    private OsKeyVault vault(OsKeyVault.Os os, Path dir, OsKeyVault.Output result) {
        return new OsKeyVault(os, dir, (command, stdin) -> {
            commands.add(command);
            return result;
        });
    }

    private static OsKeyVault.Output out(int exit, String stdout, String stderr) {
        return new OsKeyVault.Output(exit, stdout, stderr, false);
    }

    @Test
    void linuxDistinguishesMissingFromBroken(@TempDir Path dir) throws Exception {
        assertTrue(vault(OsKeyVault.Os.LINUX, dir, out(1, "", "")).get("k").isEmpty());
        assertThrows(KeyUnavailableException.class, () -> vault(OsKeyVault.Os.LINUX, dir,
                out(1, "", "Cannot autolaunch D-Bus")).get("k"));
        KeyUnavailableException locked = assertThrows(KeyUnavailableException.class,
                () -> vault(OsKeyVault.Os.LINUX, dir,
                        new OsKeyVault.Output(-1, "", "", true)).get("k"));
        assertTrue(locked.getMessage().contains("locked"));
        KeyUnavailableException absent = assertThrows(KeyUnavailableException.class,
                () -> new OsKeyVault(OsKeyVault.Os.LINUX, dir, (c, s) -> {
                    throw new IOException("No such file or directory");
                }).get("k"));
        assertTrue(absent.getMessage().contains("libsecret-tools"));
    }

    @Test
    void secretsNeverAppearOnACommandLine(@TempDir Path dir) throws Exception {
        for (OsKeyVault.Os os : OsKeyVault.Os.values()) {
            try {
                vault(os, dir, out(0, "U0VDUkVU", "")).put("k", "SECRET");
            } catch (KeyUnavailableException expectedForMacReadBack) {
                assertEquals(OsKeyVault.Os.MACOS, os);
            }
        }
        assertTrue(commands.stream().flatMap(List::stream)
                .noneMatch(a -> a.contains("SECRET") || a.contains("U0VDUkVU")));
        assertTrue(Files.exists(dir.resolve("keys/k.dpapi")));
    }

    @Test
    void unsafeNamesAreRefused(@TempDir Path dir) {
        assertThrows(KeyUnavailableException.class,
                () -> vault(OsKeyVault.Os.MACOS, dir, out(0, "", "")).put("k", "a b\nrm"));
        assertTrue(commands.isEmpty());
    }

    @Test
    void macReportsMissingItem(@TempDir Path dir) throws Exception {
        assertTrue(vault(OsKeyVault.Os.MACOS, dir, out(44, "", "not found")).get("k").isEmpty());
        assertThrows(KeyUnavailableException.class,
                () -> vault(OsKeyVault.Os.MACOS, dir, out(36, "", "denied")).get("k"));
    }
}
