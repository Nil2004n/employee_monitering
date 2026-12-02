package com.keyring.util;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exclusive file lock that is safe both across processes and inside one JVM.
 *
 * <p>POSIX record locks are dropped when <em>any</em> channel to the file is
 * closed by the same process. A long-running agent that merely probed its own
 * lock file would therefore release it. Every lock goes through the in-JVM
 * registry here, and a held file is never opened a second time.
 */
public final class ProcessLock implements AutoCloseable {
    private static final Map<Path, ProcessLock> HELD = new ConcurrentHashMap<>();

    private final Path key;
    private FileChannel channel;
    private FileLock lock;

    private ProcessLock(Path key) {
        this.key = key;
    }

    /** Returns the held lock, or null when this or another process holds it. */
    public static ProcessLock tryAcquire(Path file) throws IOException {
        Path key = file.toAbsolutePath().normalize();
        ProcessLock candidate = new ProcessLock(key);
        synchronized (HELD) {
            if (HELD.containsKey(key)) {
                return null;
            }
            if (key.getParent() != null) {
                Files.createDirectories(key.getParent());
            }
            candidate.channel = FileChannel.open(key, StandardOpenOption.CREATE,
                    StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                Files.setPosixFilePermissions(key, EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (IOException | UnsupportedOperationException ignored) {
                // Non-POSIX filesystem: the home directory ACL applies.
            }
            try {
                candidate.lock = candidate.channel.tryLock();
            } catch (OverlappingFileLockException e) {
                candidate.lock = null;
            } catch (IOException e) {
                candidate.channel.close();
                throw e;
            }
            if (candidate.lock == null) {
                candidate.channel.close();
                return null;
            }
            HELD.put(key, candidate);
            return candidate;
        }
    }

    /** Waits up to {@code timeoutMillis} for the lock; throws when it stays busy. */
    public static ProcessLock acquire(Path file, long timeoutMillis) throws IOException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (true) {
            ProcessLock held = tryAcquire(file);
            if (held != null) {
                return held;
            }
            if (System.nanoTime() >= deadline) {
                throw new IOException("timed out waiting for " + file.getFileName()
                        + " (another KeyRing process is holding it)");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while waiting for " + file.getFileName(), e);
            }
        }
    }

    /** True when any process, including this one, holds the lock. */
    public static boolean isHeld(Path file) {
        if (!Files.exists(file)) {
            return false;
        }
        try {
            ProcessLock probe = tryAcquire(file);
            if (probe == null) {
                return true;
            }
            probe.close();
            return false;
        } catch (IOException e) {
            return false; // unreadable lock file: report free, errors surface on acquire
        }
    }

    @Override
    public void close() {
        synchronized (HELD) {
            if (!HELD.remove(key, this)) {
                return; // already closed
            }
            try {
                lock.release();
            } catch (IOException ignored) {
                // Closing the channel releases it anyway.
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // Best effort.
            }
        }
    }
}
