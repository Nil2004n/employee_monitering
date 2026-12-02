package com.keyring.analysis;

import java.io.IOException;
import java.util.List;

/**
 * Durable, encrypted storage for derived results (implemented by the existing
 * evidence store). Raw log content is never passed to it.
 */
public interface AnalysisStore {
    /** Appends a finalized window. Flushed to disk before returning. */
    void appendAnalysisWindow(String sessionId, String json) throws IOException;

    /** Readable finalized windows, oldest first. Damaged lines are skipped and kept. */
    List<String> analysisWindows(String sessionId) throws IOException;

    /** Replaces the single in-progress snapshot of the window being built. */
    void writeAnalysisOpen(String sessionId, String json) throws IOException;

    /** The in-progress snapshot, or null. */
    String readAnalysisOpen(String sessionId) throws IOException;

    void clearAnalysisOpen(String sessionId) throws IOException;

    /** Sessions that still have an in-progress snapshot (left by an interruption). */
    List<String> sessionsWithAnalysisOpen() throws IOException;

    /** Total evidence bytes, for the bounded-storage check. */
    long storageBytes() throws IOException;

    /** Throws an actionable error when results could not be protected. */
    void ensureWritable() throws IOException;
}
