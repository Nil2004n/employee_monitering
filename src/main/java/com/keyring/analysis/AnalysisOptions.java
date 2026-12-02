package com.keyring.analysis;

/** Tunables for the local analysis. Defaults follow the milestone: 5 s refresh, 60 s windows. */
public record AnalysisOptions(long windowMs, long refreshMs, long pollMs, int maxEntriesPerPoll,
                              int maxBacklogPolls, double memPressurePct, int memPressureSamples,
                              long recentMs, int maxIdentifiers, int dedupSize, int maxEventsPerWindow) {

    public static AnalysisOptions defaults() {
        return new AnalysisOptions(60_000, 5_000, 5_000, 500, 5, 90.0, 3, 600_000, 32, 4096, 5_000);
    }

    public AnalysisOptions withTiming(long windowMs, long refreshMs, long pollMs) {
        return new AnalysisOptions(windowMs, refreshMs, pollMs, maxEntriesPerPoll, maxBacklogPolls,
                memPressurePct, memPressureSamples, recentMs, maxIdentifiers, dedupSize, maxEventsPerWindow);
    }
}
