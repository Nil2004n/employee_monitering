package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The agent re-validates what the extension sends: only a bare domain can ever be kept. */
class DomainTrackerTest {
    final AtomicLong now = new AtomicLong(1_000);
    final DomainTracker t = new DomainTracker(now::get);

    @Test
    void aBareDomainIsAcceptedAndStaysFreshOnlyBriefly() {
        assertNull(t.accept(true, "Example.COM", "ok"));
        assertEquals("example.com", t.read().domain());
        now.addAndGet(DomainTracker.FRESH_MS);
        assertEquals(DomainTracker.Reading.State.FRESH, t.read().state());
        now.addAndGet(1);
        assertEquals(DomainTracker.Reading.State.STALE, t.read().state());
        assertNull(t.read().domain(), "stale means unavailable, never the last value");
    }

    @Test
    void nothingYetMeansNone() {
        assertEquals(DomainTracker.Reading.State.NONE, t.read().state());
    }

    @Test
    void anythingThatIsNotABareDomainIsRefusedAndNeverStored() {
        for (String bad : new String[] {"https://bank.example.com/accounts?id=1", "example.com/path", "example.com:8443",
                "user@example.com", "example.com?q=1", "example.com#x", "192.168.0.1", "localhost", "a b.example.com",
                "example", ".example.com", "-x.example.com", "x".repeat(300) + ".com", "ex\nample.com", ""}) {
            assertNotNull(t.accept(true, bad, "ok"), bad);
            assertEquals(DomainTracker.Reading.State.NONE, t.read().state(), "refused input leaves no state: " + bad);
        }
        assertEquals(15, t.rejected());
        assertEquals(0, t.accepted());
    }

    @Test
    void reasonsAreFixedWordsAndAnUnfocusedBrowserHidesTheDomain() {
        assertNotNull(t.accept(true, null, "https://x.test/secret"));
        assertNull(t.accept(false, "example.com", "browser-not-focused"));
        DomainTracker.Reading r = t.read();
        assertNull(r.domain(), "an unfocused browser contributes no domain");
        assertEquals("browser-not-focused", r.reason());
        assertNull(t.accept(true, null, "private"));
        assertNull(t.read().domain());
    }

    @Test
    void clearForgetsEverything() {
        t.accept(true, "example.com", "ok");
        t.clear();
        assertEquals(DomainTracker.Reading.State.NONE, t.read().state());
    }
}
