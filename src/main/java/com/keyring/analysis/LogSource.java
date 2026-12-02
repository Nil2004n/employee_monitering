package com.keyring.analysis;

import java.util.List;

/**
 * A readable log source. Implementations are confined to the analysis thread.
 * The caller commits a batch only after the derived state that includes it is
 * durably recorded, so a failed save re-reads the same events instead of
 * losing them.
 */
public interface LogSource {
    /** Stable source id, for example {@code user-journal}. */
    String id();

    /**
     * Positions the source at "now". Nothing older is ever read: this is what
     * prevents backfill after enablement, resume and recovery.
     */
    SourceHealth baseline();

    /** Reads at most {@code maxEntries} new entries after the committed position. */
    Poll poll(int maxEntries);

    /** Moves the committed position past a polled batch. */
    void commit(Poll poll);

    /** The committed position, so a failed save can put it back. */
    String position();

    void restore(String position);

    /** Abandons everything unread (event storm); the next poll starts at "now". */
    SourceHealth skipToTail();

    /**
     * @param events      approved events, oldest first
     * @param next        position after this batch (opaque)
     * @param filtered    entries that matched the query but are not approved events
     * @param malformed   entries that could not be read
     * @param oversize    entries over the size limit (skipped)
     * @param stale       entries older than the baseline (replay protection)
     * @param capped      the batch was cut at {@code maxEntries}: more are waiting
     * @param cursorReset the position was invalid and was reset to "now"
     */
    record Poll(List<LogEvent> events, String next, int filtered, int malformed, int oversize,
                int stale, boolean capped, boolean cursorReset, SourceHealth health) {
        public static Poll empty(SourceHealth health) {
            return new Poll(List.of(), null, 0, 0, 0, 0, false, false, health);
        }
    }
}
