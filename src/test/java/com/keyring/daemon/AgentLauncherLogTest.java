package com.keyring.daemon;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Assumptions;

/** B12: the profile and the log are protected before the launcher opens the log (POSIX; the Windows ACL path needs a native machine). */
class AgentLauncherLogTest {
    private static void posixOnly() {
        Assumptions.assumeTrue(java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }

    private static boolean ownerOnly(Path p) throws IOException {
        return Files.getPosixFilePermissions(p).stream().noneMatch(x -> x.name().startsWith("GROUP_") || x.name().startsWith("OTHERS_"));
    }

    @Test
    void aFreshProfileAndItsLogAreOwnerOnlyBeforeAnythingIsWritten(@TempDir Path base) throws Exception {
        posixOnly();
        Path home = base.resolve("fresh-profile");
        Path log = AgentLauncher.prepareLog(home);
        assertTrue(ownerOnly(home), "profile folder");
        assertTrue(Files.isRegularFile(log));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(log), "log created 0600");
        assertEquals(0, Files.size(log));
    }

    @Test
    void anExistingPermissiveLogIsTightenedBeforeUse(@TempDir Path base) throws Exception {
        posixOnly();
        Path home = Files.createDirectories(base.resolve("p"));
        Path log = Files.writeString(home.resolve("agent.log"), "old output\n");
        Files.setPosixFilePermissions(log, PosixFilePermissions.fromString("rw-r--r--"));
        AgentLauncher.prepareLog(home);
        assertTrue(ownerOnly(log), "an existing 0644 log is tightened");
        assertEquals("old output\n", Files.readString(log), "nothing is lost");
    }

    @Test
    void aRotatedLogStartsFreshAndProtected(@TempDir Path base) throws Exception {
        posixOnly();
        Path home = Files.createDirectories(base.resolve("p"));
        Files.write(home.resolve("agent.log"), new byte[1_100_000]);
        Path log = AgentLauncher.prepareLog(home);
        assertTrue(Files.isRegularFile(home.resolve("agent.log.1")), "the big log was rotated");
        assertEquals(0, Files.size(log));
        assertTrue(ownerOnly(log));
    }

    @Test
    void whenProtectionCannotBeEstablishedNoLogIsOpened(@TempDir Path base) throws Exception {
        posixOnly();
        Path notADirectory = Files.writeString(base.resolve("file"), "x");
        assertThrows(IOException.class, () -> AgentLauncher.prepareLog(notADirectory.resolve("profile")));
        assertFalse(Files.exists(notADirectory.resolve("profile").resolve("agent.log")));
    }
}
