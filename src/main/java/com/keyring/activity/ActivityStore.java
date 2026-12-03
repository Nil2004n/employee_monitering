package com.keyring.activity;

import java.io.IOException;
import java.util.List;

/** Durable, encrypted storage of finalized activity windows (implemented by the evidence store). */
public interface ActivityStore {
    void appendActivityWindow(String sessionId, String json) throws IOException;

    /** Readable windows, oldest first; damaged lines are skipped and kept. */
    List<String> activityWindows(String sessionId) throws IOException;

    long storageBytes() throws IOException;

    void ensureWritable() throws IOException;
}
