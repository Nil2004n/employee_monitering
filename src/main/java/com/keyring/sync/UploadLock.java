package com.keyring.sync;

import com.keyring.agent.SessionStore;
import com.keyring.util.ProcessLock;

import java.io.IOException;

/**
 * Serializes upload runs across processes. The lock is held for the whole
 * {@code upload()} call; a second uploader gets {@link UploadBusyException}
 * instead of interleaving markShot/markUploaded/evidence-delete steps.
 * A crashed holder releases the OS lock automatically — no stale state.
 */
public final class UploadLock implements AutoCloseable {
    private final ProcessLock lock;

    private UploadLock(ProcessLock lock) {
        this.lock = lock;
    }

    public static UploadLock acquire(SessionStore store) throws UploadBusyException, IOException {
        ProcessLock lock = ProcessLock.tryAcquire(store.dir().resolve("upload.lock"));
        if (lock == null) {
            throw new UploadBusyException(
                    "an upload is already running (same or another process); "
                            + "wait for it to finish, then retry keyring upload.");
        }
        return new UploadLock(lock);
    }

    /** True when any holder (this process or another) currently holds the lock. */
    public static boolean isHeld(SessionStore store) {
        return ProcessLock.isHeld(store.dir().resolve("upload.lock"));
    }

    @Override
    public void close() {
        lock.close();
    }
}
