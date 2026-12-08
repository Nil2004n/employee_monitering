package com.keyring.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The bounded Windows retry, with a fake mover. Whether real antivirus locks look like this is open (check F2). */
class DurableRetryTest {
    private static final Path A = Path.of("a"), B = Path.of("b");

    private static IOException sharing() {
        return new FileSystemException("a", "b", "The process cannot access the file because it is being used by another process");
    }

    @Test
    void windowsRetriesATransientSharingViolationThenSucceeds() throws Exception {
        int[] calls = {0};
        List<Long> sleeps = new ArrayList<>();
        Durable.replace(A, B, (x, y) -> { if (calls[0]++ < 2) throw sharing(); }, true, sleeps::add);
        assertEquals(3, calls[0]);
        assertEquals(List.of(20L, 40L), sleeps);
    }

    @Test
    void aPersistentSharingViolationIsThrownAfterTheBoundNotMasked() {
        int[] calls = {0};
        IOException e = assertThrows(IOException.class,
                () -> Durable.replace(A, B, (x, y) -> { calls[0]++; throw sharing(); }, true, ms -> { }));
        assertEquals(1 + Durable.WINDOWS_RETRIES, calls[0]);
        assertTrue(e.getMessage().contains("being used by another process") || e instanceof FileSystemException);
    }

    @Test
    void permissionErrorsAndOtherFailuresAreNeverRetried() {
        int[] calls = {0};
        assertThrows(AccessDeniedException.class, () -> Durable.replace(A, B,
                (x, y) -> { calls[0]++; throw new AccessDeniedException("b"); }, true, ms -> { }));
        assertEquals(1, calls[0]);
        calls[0] = 0;
        assertThrows(IOException.class, () -> Durable.replace(A, B,
                (x, y) -> { calls[0]++; throw new IOException("disk full"); }, true, ms -> { }));
        assertEquals(1, calls[0]);
    }

    @Test
    void otherOperatingSystemsDoNotRetryAtAll() {
        int[] calls = {0};
        assertThrows(IOException.class, () -> Durable.replace(A, B,
                (x, y) -> { calls[0]++; throw sharing(); }, false, ms -> { }));
        assertEquals(1, calls[0]);
    }
}
