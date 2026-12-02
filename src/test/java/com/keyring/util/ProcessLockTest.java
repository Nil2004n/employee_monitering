package com.keyring.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ProcessLockTest {

    /** Separate JVM: exit 0 when it could take the lock, 7 when it is held. */
    public static final class Prober {
        public static void main(String[] args) throws Exception {
            try (ProcessLock lock = ProcessLock.tryAcquire(Paths.get(args[0]))) {
                System.exit(lock == null ? 7 : 0);
            }
        }
    }

    private static int probeFromAnotherProcess(Path file) throws Exception {
        Process p = new ProcessBuilder(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                Prober.class.getName(), file.toString()).inheritIO().start();
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        return p.exitValue();
    }

    @Test
    void probingFromTheHolderDoesNotReleaseTheLock(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("x.lock");
        try (ProcessLock held = ProcessLock.tryAcquire(file)) {
            assertNotNull(held);
            assertNull(ProcessLock.tryAcquire(file), "no second holder in this JVM");
            assertTrue(ProcessLock.isHeld(file));
            // The refused attempts above must not have dropped the OS lock.
            assertEquals(7, probeFromAnotherProcess(file));
        }
        assertFalse(ProcessLock.isHeld(file));
        assertEquals(0, probeFromAnotherProcess(file));
    }
}
