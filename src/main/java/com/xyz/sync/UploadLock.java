package com.xyz.sync;

import com.xyz.agent.SessionStore;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Serializes upload runs across processes. The lock is held for the whole
 * {@code upload()} call; a second uploader gets {@link UploadBusyException}
 * instead of interleaving markShot/markUploaded/evidence-delete steps.
 * A crashed holder releases the OS lock automatically — no stale state.
 */
public final class UploadLock implements AutoCloseable {
    private final RandomAccessFile raf;
    private final FileChannel channel;
    private final FileLock lock;

    private UploadLock(RandomAccessFile raf, FileChannel channel, FileLock lock) {
        this.raf = raf;
        this.channel = channel;
        this.lock = lock;
    }

    public static UploadLock acquire(SessionStore store) throws UploadBusyException, IOException {
        Path home = store.dir();
        Files.createDirectories(home);
        Path file = home.resolve("upload.lock");
        if (!Files.exists(file)) {
            Files.createFile(file);
        }
        RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw");
        FileChannel channel = raf.getChannel();
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                closeQuietly(raf, channel, null);
                throw new UploadBusyException(
                        "an upload is already running (same or another process); "
                                + "wait for it to finish, then retry xyz upload.");
            }
            return new UploadLock(raf, channel, lock);
        } catch (java.nio.channels.OverlappingFileLockException e) {
            closeQuietly(raf, channel, null);
            throw new UploadBusyException(
                    "an upload is already running (same or another process); "
                            + "wait for it to finish, then retry xyz upload.");
        } catch (IOException e) {
            closeQuietly(raf, channel, null);
            throw e;
        }
    }

    /** True when another holder (process or thread) currently holds the lock. */
    public static boolean isHeld(SessionStore store) {
        Path file = store.dir().resolve("upload.lock");
        if (!Files.exists(file)) {
            return false;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw");
             FileChannel channel = raf.getChannel();
             FileLock lock = channel.tryLock()) {
            return lock == null;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return true; // same JVM already holds it
        } catch (Exception e) {
            return false; // unreadable lock file: report idle, surface errors elsewhere
        }
    }

    @Override
    public void close() {
        closeQuietly(raf, channel, lock);
    }

    private static void closeQuietly(RandomAccessFile raf, FileChannel channel, FileLock lock) {
        try {
            if (lock != null) {
                lock.release();
            }
        } catch (IOException ignored) {
            // Best effort.
        }
        try {
            if (channel != null) {
                channel.close();
            }
        } catch (IOException ignored) {
            // Best effort.
        }
        try {
            if (raf != null) {
                raf.close();
            }
        } catch (IOException ignored) {
            // Best effort.
        }
    }
}
