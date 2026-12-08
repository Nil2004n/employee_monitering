package com.keyring.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Real Windows: the real wevtutil and the real Application log. Called from the Windows-only test. A pass is a CI-runner result (the runner account can
 * write an event with eventcreate, which a standard user cannot; without that right the write part is skipped, not faked).
 */
public final class WindowsEventLogSourceProbe {
    private WindowsEventLogSourceProbe() {}

    public static void run() throws Exception {
        WindowsEventLogSource s = new WindowsEventLogSource(WindowsEventLogSource.Log.APPLICATION, Set.of());
        SourceHealth h = s.baseline();
        assertEquals(SourceHealth.State.OK, h.state(), "the Application log must be readable by this account: " + h.detail());
        String after = s.position();
        assertNotNull(after);

        // Write one error event (needs the right to write to the Application log; the CI runner account has it).
        Process p = new ProcessBuilder("eventcreate", "/L", "APPLICATION", "/T", "ERROR", "/ID", "777", "/SO", "KeyRingCI",
                "/D", "KEYRING-SECRET-MESSAGE-TEXT").redirectErrorStream(true).start();
        p.getOutputStream().close();
        p.getInputStream().readAllBytes();
        boolean wrote = p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
        org.junit.jupiter.api.Assumptions.assumeTrue(wrote, "this account cannot write an Application event; the read side above still passed");

        LogEvent seen = null;
        for (int i = 0; i < 20 && seen == null; i++) {
            Thread.sleep(500);
            LogSource.Poll poll = s.poll(200);
            assertTrue(poll.health().usable(), poll.health().detail());
            for (LogEvent e : poll.events()) {
                if ("OTHER_ERROR".equals(e.category())) {
                    seen = e;
                }
            }
            s.commit(poll);
        }
        assertNotNull(seen, "the new error event was not seen");
        final LogEvent found = seen;
        assertEquals("windows-application-log", seen.source());
        assertEquals("error", seen.severity());
        assertNull(seen.identifier(), "an unapproved provider is never named");
        assertFalse(seen.toString().contains("KEYRING-SECRET"), "no message text is kept: " + seen);
        assertFalse(seen.toString().contains("KeyRingCI"), "the provider name is not kept when it is not approved: " + seen);
        // and it is not reported twice
        for (int i = 0; i < 3; i++) {
            LogSource.Poll again = s.poll(200);
            assertTrue(again.events().stream().noneMatch(e -> e.dedupId().equals(found.dedupId())), "the same event was reported twice");
            s.commit(again);
        }
    }
}
