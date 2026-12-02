package com.keyring.collect;

import com.keyring.collect.probe.Probe;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the optional probes one at a time, off the sampling thread, so a slow
 * one never delays CPU samples or screenshots and none ever overlap.
 */
final class ProbeRunner {
    /** Persists a reading if the session interval it started in is still current. */
    interface Sink {
        void store(Observation observation) throws Exception;
    }

    private final List<Probe> probes;
    private final Executor executor;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Map<String, Long> lastRun = new HashMap<>();
    private final Map<String, String> lastUnavailable = new HashMap<>();
    private final Map<String, String> states = new LinkedHashMap<>();

    ProbeRunner(List<Probe> probes, Executor executor) {
        this.probes = List.copyOf(probes);
        this.executor = executor;
    }

    /** Starts the due probes unless the previous batch is still running. */
    void runDue(String sessionId, long now, Sink sink) {
        List<Probe> due;
        synchronized (this) {
            due = probes.stream().filter(p -> {
                Long last = lastRun.get(p.kind());
                return last == null || now < last
                        || now - last >= p.intervalSec() * 1000L;
            }).toList();
        }
        if (due.isEmpty() || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    for (Probe probe : due) {
                        if (Thread.currentThread().isInterrupted()) {
                            return;
                        }
                        runOne(probe, sessionId, now, sink);
                    }
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException stopping) {
            busy.set(false);
        }
    }

    private void runOne(Probe probe, String sessionId, long now, Sink sink) {
        Probe.Result result;
        try {
            result = probe.read();
        } catch (RuntimeException e) {
            result = Probe.Result.failed(null, "probe threw: " + e.getMessage());
        }
        synchronized (this) {
            lastRun.put(probe.kind(), now);
            states.put(probe.kind(), result.status().name()
                    + (result.detail() == null ? "" : " (" + result.detail() + ")"));
            // An unchanged "not available" is recorded once per session, not forever.
            if (result.status() != Probe.Status.OK) {
                String key = sessionId + "/" + result.status() + "/" + result.detail();
                if (key.equals(lastUnavailable.get(probe.kind()))) {
                    return;
                }
                lastUnavailable.put(probe.kind(), key);
            } else {
                lastUnavailable.remove(probe.kind());
            }
        }
        try {
            sink.store(Observation.of(sessionId, now, probe.kind(), result));
        } catch (Exception e) {
            synchronized (this) {
                states.put(probe.kind(), "FAILED (cannot store: " + e.getMessage() + ")");
            }
        }
    }

    /** Latest status text per probe kind. */
    synchronized Map<String, String> states() {
        return new LinkedHashMap<>(states);
    }
}
