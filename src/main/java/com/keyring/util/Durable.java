package com.keyring.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

/**
 * Crash-consistent file writes for the owner-only profile. A replaced file is
 * always either the old or the new content, and both content and rename are
 * flushed to the device where the platform allows it.
 */
public final class Durable {
    private Durable() {}

    public static void write(Path file, String content) throws IOException {
        write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    /** Temp file, fsync, atomic rename, directory fsync. */
    public static void write(Path file, byte[] content) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, "." + file.getFileName(), ".tmp");
        try {
            restrict(tmp);
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                writeFully(ch, content);
                ch.force(true);
            }
            replace(tmp, file, Durable::moveAtomically,
                    com.keyring.platform.HostOs.current() == com.keyring.platform.HostOs.WINDOWS,
                    Thread::sleep);
            syncDirectory(parent);
        } finally {
            Files.deleteIfExists(tmp); // only present when the write failed
        }
    }

    /** One atomic replace, with the non-atomic fallback this class always had. */
    private static void moveAtomically(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** Windows: at most this many extra attempts, 20+40+80+160+320 ms in total (about 0.6 s). */
    static final int WINDOWS_RETRIES = 5;

    /**
     * Replaces {@code file} with {@code tmp}. On Windows ONLY, a file-sharing violation (another process,
     * typically a scanner or a reader, briefly holds the target) is retried a bounded number of times.
     * Everything else (access denied, a missing directory, a full disk) is thrown at once, and a sharing
     * violation that persists is thrown after the last attempt: a permanent failure is never masked and the
     * replace is never made non-atomic by retrying.
     * STATUS: unit-tested with a fake mover; whether real antivirus interference surfaces as a sharing
     * violation or as access-denied is open until check F2.
     */
    static void replace(Path tmp, Path file, Mover mover, boolean windows, Sleeper sleeper) throws IOException {
        long delay = 20;
        for (int attempt = 0; ; attempt++) {
            try {
                mover.move(tmp, file);
                return;
            } catch (IOException e) {
                if (!windows || attempt >= WINDOWS_RETRIES || !isSharingViolation(e)) {
                    throw e;
                }
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                delay *= 2;
            }
        }
    }

    /** Windows ERROR_SHARING_VIOLATION / ERROR_LOCK_VIOLATION, as the JDK words them. */
    static boolean isSharingViolation(IOException e) {
        if (e instanceof java.nio.file.AccessDeniedException) {
            return false; // permission problems are permanent
        }
        String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return e instanceof java.nio.file.FileSystemException
                && (m.contains("being used by another process") || m.contains("locked a portion"));
    }

    /**
     * Appends one line and flushes it. If a previous crash left a partial last
     * line, it is terminated first so it cannot swallow this one.
     */
    public static void appendLine(Path file, String line) throws IOException {
        boolean created = !Files.exists(file);
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            if (created) {
                restrict(file);
            }
            long size = ch.size();
            boolean torn = false;
            if (size > 0) {
                ByteBuffer last = ByteBuffer.allocate(1);
                ch.read(last, size - 1);
                torn = last.get(0) != '\n';
            }
            ch.position(size);
            writeFully(ch, ((torn ? "\n" : "") + line + "\n").getBytes(StandardCharsets.UTF_8));
            ch.force(false);
        }
        if (created) {
            syncDirectory(file.toAbsolutePath().getParent());
        }
    }

    public static void restrict(Path p) {
        try {
            Files.setPosixFilePermissions(p, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Non-POSIX filesystem: the profile directory ACL applies.
        }
    }

    public static void syncDirectory(Path dir) {
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException ignored) {
            // Not supported on Windows; NTFS journals the rename.
        }
    }

    private static void writeFully(FileChannel ch, byte[] content) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(content);
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }
}
