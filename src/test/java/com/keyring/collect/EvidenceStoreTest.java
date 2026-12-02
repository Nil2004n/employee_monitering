package com.keyring.collect;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EvidenceStoreTest {

    @Test
    void samplesSurviveRestart(@TempDir Path dir) throws Exception {
        EvidenceStore a = new EvidenceStore(dir);
        TelemetrySample s = new TelemetrySample("id-1", "sid-1", 1_000L, 0.5,
                8_000_000_000L, 6_000_000_000L, 2_000_000_000L, null);
        a.appendSample(s);
        assertEquals(1, a.sampleCount("sid-1"));

        EvidenceStore b = new EvidenceStore(dir); // new instance = restart
        List<TelemetrySample> back = b.pendingSamples("sid-1");
        assertEquals(1, back.size());
        assertEquals(0.5, back.get(0).cpuLoad01());
        assertEquals(50.0, back.get(0).cpuPct());
        assertEquals(2_000_000_000L, back.get(0).memUsedBytes());
        assertTrue(back.get(0).toJsonLine().contains("\"id\":\"id-1\""));
    }

    @Test
    void unavailableSampleRoundTrips(@TempDir Path dir) throws Exception {
        EvidenceStore a = new EvidenceStore(dir);
        a.appendSample(new TelemetrySample("id-9", "sid-9", 2_000L, null, null, null, null,
                "sensor offline"));
        TelemetrySample back = new EvidenceStore(dir).pendingSamples("sid-9").get(0);
        assertNull(back.cpuPct());
        assertNull(back.memUsedBytes());
        assertEquals("sensor offline", back.error());
    }

    @Test
    void shotsRoundTripWithBytesAndIndex(@TempDir Path dir) throws Exception {
        EvidenceStore store = new EvidenceStore(dir);
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3};
        ScreenshotProvider.Capture cap = new ScreenshotProvider.Capture(
                "shot-1", 5_000L, "display-0", 800, 600, RobotScreenshots.MIME_JPEG, jpeg,
                RobotScreenshots.sha256Hex(jpeg), ScreenshotProvider.Outcome.OK, null);
        EvidenceStore.Shot shot = store.storeCapture("sid-1", cap, "user-1/sid-1/shot-1.jpg");
        assertEquals("pending", shot.uploadState());
        assertArrayEquals(jpeg, store.readShotBytes("sid-1", "shot-1"));

        List<EvidenceStore.Shot> pending = new EvidenceStore(dir).pendingShots("sid-1");
        assertEquals(1, pending.size());
        assertEquals(800, pending.get(0).widthPx());

        store.markShot("sid-1", "shot-1", "done", null);
        assertTrue(new EvidenceStore(dir).pendingShots("sid-1").isEmpty());
        assertEquals(1, new EvidenceStore(dir).allShots("sid-1").size());

        EvidenceStore.IndexEntry entry = store.findShot("shot-1");
        assertNotNull(entry);
        assertEquals("sid-1", entry.sessionId());
        assertEquals("user-1/sid-1/shot-1.jpg", entry.objectPath());
        assertNull(store.findShot("nope"));
    }

    @Test
    void deleteSessionClearsEvidence(@TempDir Path dir) throws Exception {
        EvidenceStore store = new EvidenceStore(dir);
        store.appendSample(new TelemetrySample("i", "sid-1", 1L, 0.1, 8L, 6L, 2L, null));
        byte[] jpeg = {1, 2};
        store.storeCapture("sid-1", new ScreenshotProvider.Capture(
                "shot-1", 1L, "display-0", 10, 10, RobotScreenshots.MIME_JPEG, jpeg,
                RobotScreenshots.sha256Hex(jpeg), ScreenshotProvider.Outcome.OK, null),
                "user-1/sid-1/shot-1.jpg");
        assertTrue(store.hasSession("sid-1"));
        assertTrue(store.storageBytes() > 0);
        store.deleteSession("sid-1");
        assertFalse(store.hasSession("sid-1"));
        assertTrue(new EvidenceStore(dir).pendingSamples("sid-1").isEmpty());
    }

    @Test
    void sessionsListed(@TempDir Path dir) throws Exception {
        EvidenceStore store = new EvidenceStore(dir);
        store.appendSample(new TelemetrySample("i", "b-sid", 1L, 0.1, 8L, 6L, 2L, null));
        store.appendSample(new TelemetrySample("j", "a-sid", 1L, 0.1, 8L, 6L, 2L, null));
        assertEquals(List.of("a-sid", "b-sid"), store.sessionsWithEvidence());
    }
}
