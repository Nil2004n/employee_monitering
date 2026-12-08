package com.keyring.platform;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Selection logic only. It does not show how the installed agent behaves on Windows or macOS. */
class PlatformCapabilitiesTest {
    @Test
    void linuxIsNeverRefused() {
        for (String f : PlatformCapabilities.OPTIONAL) {
            assertNull(PlatformCapabilities.refusal(HostOs.LINUX, f), f);
            assertNull(PlatformCapabilities.state(HostOs.LINUX, f), f);
        }
    }

    @Test
    void windowsAndMacOfferNoOptionalCollectorInTheCoreProfile() {
        for (HostOs os : new HostOs[] {HostOs.WINDOWS, HostOs.MACOS}) {
            for (String f : PlatformCapabilities.OPTIONAL) {
                String r = PlatformCapabilities.refusal(os, f);
                assertNotNull(r, os + " " + f);
                assertTrue(r.contains("not available"), r);
                assertEquals(CollectorState.UNSUPPORTED, PlatformCapabilities.state(os, f));
            }
        }
    }

    @Test
    void liveLifecycleUpdatesAreSharedSyncLogicNotACollector() {
        assertNull(PlatformCapabilities.refusal(HostOs.WINDOWS, "live"));
        assertNull(PlatformCapabilities.refusal(HostOs.MACOS, "live"));
    }

    @Test
    void anUnknownOperatingSystemOffersNothing() {
        assertNotNull(PlatformCapabilities.refusal(HostOs.OTHER, "apps"));
    }

    @Test
    void stateVocabularyKeepsGapsApartFromZero() {
        assertTrue(CollectorState.UNSUPPORTED.isGap());
        assertTrue(CollectorState.PERMISSION_DENIED.isGap());
        assertTrue(CollectorState.PERMISSION_WITHDRAWN.isGap());
        assertTrue(CollectorState.NOT_MEASURED.isGap());
        assertFalse(CollectorState.ACTIVE.isGap());
        assertFalse(CollectorState.OFF.isGap());
        assertEquals(CollectorState.PERMISSION_DENIED,
                CollectorState.fromIdle(com.keyring.activity.IdleSource.State.DENIED));
        assertEquals(CollectorState.NOT_MEASURED,
                CollectorState.fromScreenshot(com.keyring.collect.ScreenshotProvider.Outcome.FAILED));
        assertEquals(CollectorState.UNSUPPORTED,
                CollectorState.fromHealth(com.keyring.analysis.SourceHealth.State.UNAVAILABLE));
        assertEquals(CollectorState.NOT_MEASURED,
                CollectorState.fromHealth(com.keyring.analysis.SourceHealth.State.DEGRADED));
    }
}
