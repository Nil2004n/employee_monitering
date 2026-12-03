package com.keyring.collect;

import java.util.List;
import java.util.Objects;

/**
 * Screenshot boundary. Phase 2 adds platform adapters without touching
 * session logic; other platforms stay explicitly unsupported until tested.
 */
public interface ScreenshotProvider {
    /** Enumerate displays plus the provider's own availability state. */
    Probe probe();

    /**
     * Capture one display. At most one capture runs at a time per provider
     * instance; a concurrent call fails fast with outcome FAILED
     * ("capture already in progress") instead of queuing.
     */
    Capture capture(Display display);

    /** One physical display. Bounds are in pixels. */
    record Display(String id, int index, int widthPx, int heightPx, boolean primary, int xPx, int yPx) {
        public Display {
            Objects.requireNonNull(id);
        }

        public Display(String id, int index, int widthPx, int heightPx, boolean primary) {
            this(id, index, widthPx, heightPx, primary, 0, 0);
        }

        /**
         * What identifies this display besides its position in a list: size, origin and primary flag. If the
         * display at the selected index no longer has this signature, it is a different display (or the
         * layout changed) and capture pauses instead of silently using it.
         */
        public String signature() {
            return widthPx + "x" + heightPx + "@" + xPx + "," + yPx + (primary ? ":primary" : "");
        }
    }

    enum Outcome { OK, DENIED, UNSUPPORTED, FAILED }

    /** Provider availability + display list (empty when not OK). */
    record Probe(Outcome status, List<Display> displays, String error) {}

    /** One capture result. Bytes/sha are null unless outcome is OK. */
    record Capture(String id, long atEpochMilli, String displayId,
                   int widthPx, int heightPx, String mimeType,
                   byte[] imageBytes, String sha256Hex,
                   Outcome outcome, String error) {}
}
