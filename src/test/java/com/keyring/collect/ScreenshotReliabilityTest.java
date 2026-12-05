package com.keyring.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.agent.AgentService;
import com.keyring.agent.SessionStore;
import com.keyring.sync.Outbox;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Selected-display behaviour, honest capture states, frame validation, consent and redaction. Fake provider. */
class ScreenshotReliabilityTest {
    static final ScreenshotProvider.Display D0 = new ScreenshotProvider.Display("display-0", 0, 800, 600, true, 0, 0);
    static final ScreenshotProvider.Display D1 = new ScreenshotProvider.Display("display-1", 1, 1024, 768, false, 800, 0);

    final AtomicInteger index = new AtomicInteger(0);
    final AtomicBoolean consent = new AtomicBoolean(true);
    SessionStore store;
    CollectorTest.ScriptShots shots;
    EvidenceStore evidence;
    CollectorEngine engine;
    DisplayTarget target;
    long gen;

    void rig(Path dir) throws Exception {
        store = new SessionStore(dir);
        shots = new CollectorTest.ScriptShots();
        evidence = new EvidenceStore(dir);
        target = new DisplayTarget(dir.resolve("collector.properties"), 0);
        CollectorEngine.Options o = new CollectorEngine.Options(3600, 10, index::get, 0.7f, 1 << 30, target, consent::get);
        engine = new CollectorEngine(store, s -> new Outbox.Binding(true, "t-1", "ws-1", "emp-1", null),
                new CollectorTest.ScriptSensor(), shots, evidence, o, () -> "user-1");
        engine.start();
        gen = engine.generation();
    }

    /** Clocks in and lets the engine see the running session once (that first tick only starts the interval). */
    String clockIn() throws Exception {
        String sid = new AgentService(store).clockIn("TEST-WS", "emp-1").sessionId();
        t += 11_000;
        engine.tickOnce(t, gen);
        return sid;
    }

    void probeWith(ScreenshotProvider.Display... ds) {
        shots.probe = new ScreenshotProvider.Probe(ScreenshotProvider.Outcome.OK, List.of(ds), null);
    }

    long t = 1_000;

    void tick() {
        t += 11_000; // past the 10 s interval each time
        engine.tickOnce(t, gen);

    }

    // ---- automatic display detection: exactly ONE display, the primary one, detected at every capture

    private void autoRig(Path dir) throws Exception {
        rig(dir);
        index.set(-1);   // what the target reports for "auto"
    }

    @Test
    void autoCapturesThePrimaryDisplayWithoutAnySelection(@TempDir Path dir) throws Exception {
        autoRig(dir);
        String sid = clockIn();
        probeWith(D0, D1);
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState(), engine.shotDetail());
        assertEquals(1, shots.captures);
        assertEquals("display-0", evidence.allShots(sid).get(0).displayId(), "the primary display");
        assertTrue(engine.shotDetail().contains("automatic"));
        assertNull(target.signature(), "automatic mode pins nothing");
        engine.stop();
    }

    @Test
    void autoFollowsThePrimaryDisplayAndStillCapturesOnlyOne(@TempDir Path dir) throws Exception {
        autoRig(dir);
        String sid = clockIn();
        ScreenshotProvider.Display p0 = new ScreenshotProvider.Display("display-0", 0, 800, 600, false, 0, 0);
        ScreenshotProvider.Display p1 = new ScreenshotProvider.Display("display-1", 1, 1024, 768, true, 800, 0);
        probeWith(p0, p1);                      // the primary is the SECOND device
        tick();
        tick();
        assertEquals(2, shots.captures, "one image per interval, never one per display");
        assertTrue(evidence.allShots(sid).stream().allMatch(x -> x.displayId().equals("display-1")));
        probeWith(D0, D1);                      // the layout changed: display-0 is primary now
        tick();
        assertEquals("display-0", evidence.allShots(sid).get(2).displayId());
        assertEquals(3, shots.captures);
        engine.stop();
    }

    @Test
    void autoWithNoPrimaryFlagUsesTheFirstDisplayAndWithNoDisplayPausesHonestly(@TempDir Path dir) throws Exception {
        autoRig(dir);
        clockIn();
        probeWith(new ScreenshotProvider.Display("display-0", 0, 800, 600, false, 0, 0), new ScreenshotProvider.Display("display-1", 1, 800, 600, false, 800, 0));
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        probeWith();                            // nothing detected
        tick();
        assertEquals(CollectorEngine.ShotState.PAUSED, engine.shotState());
        assertTrue(engine.shotDetail().contains("no display detected"));
        assertEquals(1, shots.captures, "nothing was captured without a display");
        engine.stop();
    }

    @Test
    void anExplicitSelectionStaysStrictAndNowPointsToAutomaticDetection(@TempDir Path dir) throws Exception {
        rig(dir);
        clockIn();
        probeWith(D0);
        index.set(11);                          // the stale selection that used to stop capture for good
        tick();
        assertEquals(CollectorEngine.ShotState.PAUSED, engine.shotState());
        assertTrue(engine.shotDetail().contains("no other display is captured instead") && engine.shotDetail().contains("keyring screenshots display auto"));
        assertEquals(0, shots.captures);
        index.set(-1);                          // switching to automatic fixes it at the next capture
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        assertEquals(1, shots.captures);
        engine.stop();
    }

    @Test
    void theDisplayTargetKnowsAutoAndKeepsExplicitNumbers(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("collector.properties");
        assertTrue(new DisplayTarget(f, -1).isAuto(), "no file and an automatic default: auto");
        assertEquals(0, new DisplayTarget(f, 0).get());
        DisplayTarget t = new DisplayTarget(f, -1);
        t.set(2);
        assertEquals(2, new DisplayTarget(f, -1).get());
        assertFalse(new DisplayTarget(f, -1).isAuto());
        t.setAuto();
        assertTrue(new DisplayTarget(f, 0).isAuto(), "a stored auto beats the default");
        assertNull(t.signature());
        java.nio.file.Files.writeString(f, "screenshot.display=11\n");
        assertEquals(11, new DisplayTarget(f, -1).get());
        java.nio.file.Files.writeString(f, "screenshot.display=garbage\n");
        assertTrue(new DisplayTarget(f, -1).isAuto(), "an unreadable value falls back to the default");
    }

    @Test
    void capturePausesWhenTheSelectedDisplayDisappearsAndNeverUsesAnother(@TempDir Path dir) throws Exception {
        rig(dir);
        String sid = clockIn();
        probeWith(D0, D1);
        index.set(1);
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        assertEquals(1, shots.captures);
        assertEquals(D1.signature(), target.signature(), "the first capture pins the selected display");

        probeWith(D0);                     // display 1 is unplugged: index 1 no longer exists
        tick();
        tick();
        assertEquals(CollectorEngine.ShotState.PAUSED, engine.shotState());
        assertTrue(engine.shotDetail().contains("no other display is captured"));
        assertEquals(1, shots.captures, "display 0 was NOT captured instead");
        assertEquals(1, evidence.allShots(sid).size());

        probeWith(D0, D1);                 // it comes back: capture resumes by itself, on the same display
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        assertEquals(2, shots.captures);
        engine.stop();
    }

    @Test
    void capturePausesWhenTheSelectedIndexNowHoldsADifferentDisplay(@TempDir Path dir) throws Exception {
        rig(dir);
        clockIn();
        probeWith(D0, D1);
        index.set(1);
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        // The layout changed: index 1 now holds a display with another size and origin.
        probeWith(D0, new ScreenshotProvider.Display("display-1", 1, 1920, 1080, false, 800, 0));
        tick();
        assertEquals(CollectorEngine.ShotState.PAUSED, engine.shotState());
        assertTrue(engine.shotDetail().contains("no longer the one you selected"));
        assertEquals(1, shots.captures);
        // An explicit new selection clears the pin and is pinned again at its first capture.
        target.set(1);
        assertNull(target.signature());
        tick();
        assertEquals(CollectorEngine.ShotState.OK, engine.shotState());
        assertEquals("1920x1080@800,0", target.signature());
        engine.stop();
    }

    @Test
    void unsupportedDeniedFailedAndPausedAreDistinct(@TempDir Path dir) throws Exception {
        rig(dir);
        clockIn();
        shots.probe = new ScreenshotProvider.Probe(ScreenshotProvider.Outcome.UNSUPPORTED, List.of(), "Wayland session");
        tick();
        assertEquals(CollectorEngine.ShotState.UNSUPPORTED, engine.shotState());
        shots.probe = new ScreenshotProvider.Probe(ScreenshotProvider.Outcome.DENIED, List.of(), "screen recording not permitted");
        tick();
        assertEquals(CollectorEngine.ShotState.DENIED, engine.shotState());
        probeWith(D0);
        shots.next = new ScreenshotProvider.Capture("c", 1, "display-0", 0, 0, "image/jpeg", null, null,
                ScreenshotProvider.Outcome.FAILED, "boom");
        tick();
        assertEquals(CollectorEngine.ShotState.FAILED, engine.shotState());
        shots.next = new ScreenshotProvider.Capture("c", 1, "display-0", 0, 0, "image/jpeg", null, null,
                ScreenshotProvider.Outcome.DENIED, "permission");
        tick();
        assertEquals(CollectorEngine.ShotState.DENIED, engine.shotState());
        index.set(5);
        shots.next = null;
        tick();
        assertEquals(CollectorEngine.ShotState.PAUSED, engine.shotState());
        engine.stop();
    }

    @Test
    void invalidFramesAreDiscardedAndNeverStored(@TempDir Path dir) throws Exception {
        rig(dir);
        String sid = clockIn();
        probeWith(D0);
        byte[] ok = {(byte) 0xff, (byte) 0xd8, 9, 9};
        for (Object[] c : new Object[][] {
                {new byte[0], "empty image"},
                {new byte[] {1, 2, 3, 4, 5}, "not a JPEG"},
                {ok, "checksum does not match"}}) {
            byte[] bytes = (byte[]) c[0];
            String sha = c[1].equals("checksum does not match") ? "00" : RobotScreenshots.sha256Hex(bytes);
            shots.next = new ScreenshotProvider.Capture(UUID.randomUUID().toString(), 1, "display-0", 800, 600,
                    "image/jpeg", bytes, sha, ScreenshotProvider.Outcome.OK, null);
            tick();
            assertEquals(CollectorEngine.ShotState.FAILED, engine.shotState());
            assertTrue(engine.shotDetail().contains((String) c[1]), engine.shotDetail());
        }
        assertEquals(0, evidence.allShots(sid).size(), "no invalid frame became evidence");
        shots.next = null;                                  // a valid frame afterwards is stored with a matching checksum
        tick();
        EvidenceStore.Shot s = evidence.allShots(sid).get(0);
        assertEquals(RobotScreenshots.sha256Hex(evidence.readShotBytes(sid, s.id())), s.sha256());
        engine.stop();
    }

    @Test
    void screenshotsNeedConsentAndStopWhenItIsWithdrawn(@TempDir Path dir) throws Exception {
        rig(dir);
        String sid = clockIn();
        probeWith(D0);
        consent.set(false);
        tick();
        assertEquals(CollectorEngine.ShotState.OFF, engine.shotState());
        assertEquals(0, shots.captures, "nothing is captured without consent");
        consent.set(true);
        tick();
        assertEquals(1, shots.captures);
        consent.set(false);
        tick();
        assertEquals(1, shots.captures, "withdrawn: nothing further");
        assertEquals(1, evidence.allShots(sid).size());
        engine.stop();
    }

    @Test
    void breaksAndClockOutStopCaptureAndNothingIsBackfilled(@TempDir Path dir) throws Exception {
        rig(dir);
        String sid = clockIn();
        probeWith(D0);
        tick();
        AgentService agent = new AgentService(store);
        agent.startBreak("tea");
        tick();
        tick();
        assertEquals(1, shots.captures, "no capture during a break");
        agent.resume();
        tick();                            // the shot clock restarts at resume: nothing is back-filled
        assertEquals(1, shots.captures);
        tick();
        assertEquals(2, shots.captures);
        agent.clockOut();
        tick();
        assertEquals(2, shots.captures, "no capture after clock-out");
        assertEquals(2, evidence.allShots(sid).size());
        engine.stop();
    }

    @Test
    void pixelationAveragesBlocksBeforeAnythingIsEncoded() {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                img.setRGB(x, y, (x + y) % 2 == 0 ? 0xffffff : 0x000000); // fine "text-like" pattern
            }
        }
        BufferedImage out = Pixelate.apply(img, 4);
        int first = out.getRGB(0, 0);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                assertEquals(first, out.getRGB(x, y), "one colour per block");
            }
        }
        int grey = first & 0xff;
        assertTrue(grey > 100 && grey < 156, "the pattern was averaged to grey, not preserved: " + grey);
        assertThrows(IllegalArgumentException.class, () -> Pixelate.apply(img, 0));
        assertThrows(IllegalArgumentException.class, () -> new RobotScreenshots(0.7f, 65));
        assertFalse(RobotScreenshots.isBlank(img));
        assertTrue(RobotScreenshots.isBlank(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)), "a locked or off screen is one colour");
    }
}
