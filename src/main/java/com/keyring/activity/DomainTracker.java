package com.keyring.activity;

import java.util.Locale;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Holds the most recent report from the browser extension, in memory only. Nothing is persisted or
 * back-filled: a report is used only while it is fresh and only while the agent is already measuring.
 *
 * <p>The extension reduces the active tab to a registrable domain BEFORE sending. This class validates again
 * and refuses anything that is not a bare domain (a URL, path, query, port, credentials, IP address), so even
 * a buggy or spoofed sender cannot put those into storage.
 */
public final class DomainTracker {
    /** A report older than this is stale: the domain is unavailable, never guessed. */
    public static final long FRESH_MS = 15_000;

    private static final Pattern DOMAIN = Pattern.compile(
            "^(?=.{3,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]$");
    private static final Pattern REASON = Pattern.compile("^[a-z-]{1,40}$");

    /** What the browser said about the active tab of its focused window. */
    public record Report(boolean focused, String domain, String reason) {}

    /** The tracker's answer at one instant. */
    public record Reading(State state, String domain, String reason) {
        public enum State { FRESH, STALE, NONE }
    }

    private final LongSupplier monoMs;
    private volatile Report latest;
    private volatile long receivedAt;
    private volatile long accepted;
    private volatile long rejected;

    public DomainTracker(LongSupplier monoMs) {
        this.monoMs = monoMs;
    }

    /** A bare lowercase registrable-looking domain, or null. */
    public static String clean(String raw) {
        if (raw == null) {
            return null;
        }
        String d = raw.trim().toLowerCase(Locale.ROOT);
        return DOMAIN.matcher(d).matches() ? d : null;
    }

    /** Validates and stores a report. Returns null when accepted, otherwise the reason it was refused. */
    public synchronized String accept(boolean focused, String domain, String reason) {
        String r = reason == null ? "ok" : reason;
        if (!REASON.matcher(r).matches()) {
            rejected++;
            return "bad reason";
        }
        String d = null;
        if (domain != null) {
            d = clean(domain);
            if (d == null) {
                rejected++;
                return "not a bare domain";
            }
        }
        latest = new Report(focused, d, r);
        receivedAt = monoMs.getAsLong();
        accepted++;
        return null;
    }

    public Reading read() {
        Report r = latest;
        if (r == null) {
            return new Reading(Reading.State.NONE, null, "no browser extension report yet");
        }
        if (monoMs.getAsLong() - receivedAt > FRESH_MS) {
            return new Reading(Reading.State.STALE, null, "the browser extension stopped reporting");
        }
        return new Reading(Reading.State.FRESH, r.focused() ? r.domain() : null,
                r.focused() ? r.reason() : "browser-not-focused");
    }

    public long accepted() {
        return accepted;
    }

    public long rejected() {
        return rejected;
    }

    /** Forgets everything (consent withdrawn, session ended). */
    public synchronized void clear() {
        latest = null;
    }
}
