package com.keyring.collect;

import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * AWT Robot implementation for the current dev OS (Linux/X11 tested).
 * JPEG encoding with configurable quality; SHA-256 over the encoded bytes.
 * Headless JVMs report UNSUPPORTED; security blocks report DENIED; anything
 * else (bad display index, capture errors) reports FAILED with a message.
 * No blank/error image is ever returned as a valid capture.
 */
public final class RobotScreenshots implements ScreenshotProvider {
    public static final String MIME_JPEG = "image/jpeg";

    private final float quality; // 0-1
    private final int blurPx; // 0 = off; otherwise the pixelation block size, applied BEFORE encoding
    private final AtomicBoolean inFlight = new AtomicBoolean(false);

    public RobotScreenshots(float quality) {
        this(quality, 0);
    }

    public RobotScreenshots(float quality, int blurPx) {
        if (quality <= 0f || quality > 1f) {
            throw new IllegalArgumentException("quality must be in (0,1]");
        }
        if (blurPx < 0 || blurPx > 64) {
            throw new IllegalArgumentException("blur block size must be 0-64");
        }
        this.quality = quality;
        this.blurPx = blurPx;
    }

    @Override
    public Probe probe() {
        try {
            if (GraphicsEnvironment.isHeadless()) {
                return new Probe(Outcome.UNSUPPORTED, List.of(),
                        "headless JVM (no display); screenshots unavailable");
            }
            GraphicsEnvironment.getLocalGraphicsEnvironment();
        } catch (java.awt.AWTError | NoClassDefFoundError e) {
            // DISPLAY names a server that cannot be reached; status must still work.
            return new Probe(Outcome.UNSUPPORTED, List.of(),
                    "the display cannot be reached; screenshots unavailable");
        }
        String unsupported = sessionProblem(System.getenv(),
                System.getProperty("os.name", ""));
        if (unsupported != null) {
            return new Probe(Outcome.UNSUPPORTED, List.of(), unsupported);
        }
        try {
            return new Probe(Outcome.OK, displays(), null);
        } catch (SecurityException e) {
            return new Probe(Outcome.DENIED, List.of(),
                    "screenshot permission denied: " + e.getMessage());
        } catch (Exception e) {
            return new Probe(Outcome.FAILED, List.of(),
                    "display enumeration failed: " + e.getMessage());
        }
    }

    /** Why this desktop session cannot be captured faithfully, or null. */
    static String sessionProblem(java.util.Map<String, String> env, String osName) {
        if (osName.toLowerCase().startsWith("linux")
                && ("wayland".equalsIgnoreCase(env.get("XDG_SESSION_TYPE"))
                || env.get("WAYLAND_DISPLAY") != null)) {
            return "Wayland session: capture is not supported (X11 capture would miss "
                    + "the real desktop); use an Xorg session";
        }
        return null;
    }

    /** True when every sampled pixel is identical: not evidence of a desktop. */
    static boolean isBlank(BufferedImage img) {
        int first = img.getRGB(0, 0);
        int stepX = Math.max(1, img.getWidth() / 97);
        int stepY = Math.max(1, img.getHeight() / 97);
        for (int y = 0; y < img.getHeight(); y += stepY) {
            for (int x = 0; x < img.getWidth(); x += stepX) {
                if (img.getRGB(x, y) != first) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public Capture capture(Display display) {
        if (display == null) {
            return failed(null, "no display selected");
        }
        if (!inFlight.compareAndSet(false, true)) {
            return failed(display, "capture already in progress");
        }
        try {
            if (GraphicsEnvironment.isHeadless()) {
                return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                        display.id(), 0, 0, MIME_JPEG, null, null,
                        Outcome.UNSUPPORTED, "headless JVM");
            }
            String unsupported = sessionProblem(System.getenv(),
                    System.getProperty("os.name", ""));
            if (unsupported != null) {
                return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                        display.id(), 0, 0, MIME_JPEG, null, null,
                        Outcome.UNSUPPORTED, unsupported);
            }
            GraphicsDevice[] devices;
            try {
                devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            } catch (SecurityException e) {
                return denied(display, "screenshot permission denied: " + e.getMessage());
            }
            if (display.index() < 0 || display.index() >= devices.length) {
                return failed(display, "display " + display.index() + " out of range (have "
                        + devices.length + ")");
            }
            Rectangle bounds;
            try {
                bounds = devices[display.index()].getDefaultConfiguration().getBounds();
            } catch (Exception e) {
                return failed(display, "cannot read display bounds: " + e.getMessage());
            }
            if (bounds.width <= 0 || bounds.height <= 0) {
                return failed(display, "display has empty bounds");
            }
            BufferedImage img;
            try {
                img = new Robot(devices[display.index()]).createScreenCapture(bounds);
            } catch (SecurityException e) {
                return denied(display, "screenshot permission denied: " + e.getMessage());
            } catch (Exception e) {
                return failed(display, "capture failed: " + e.getMessage());
            }
            if (isBlank(img)) {
                return failed(display, "capture is a single colour (screen locked or off, "
                        + "or screen-recording permission missing)");
            }
            byte[] jpeg;
            try {
                // Redaction happens in memory, before any encoding or write. If it fails there is NO capture:
                // an unredacted image is never kept as a fallback.
                BufferedImage shown = blurPx > 0 ? Pixelate.apply(img, blurPx) : img;
                jpeg = encodeJpeg(shown);
            } catch (Exception e) {
                return failed(display, (blurPx > 0 ? "redaction or " : "") + "encoding failed: " + e.getMessage());
            }
            if (jpeg == null || jpeg.length == 0) {
                return failed(display, "encoder produced no bytes");
            }
            return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                    display.id(), img.getWidth(), img.getHeight(), MIME_JPEG,
                    jpeg, sha256Hex(jpeg), Outcome.OK, null);
        } finally {
            inFlight.set(false);
        }
    }

    private static List<Display> displays() {
        GraphicsDevice[] devices =
                GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
        GraphicsDevice primary;
        try {
            primary = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        } catch (Exception e) {
            primary = null;
        }
        List<Display> out = new ArrayList<>();
        for (int i = 0; i < devices.length; i++) {
            Rectangle b = devices[i].getDefaultConfiguration().getBounds();
            out.add(new Display("display-" + i, i, b.width, b.height, devices[i].equals(primary), b.x, b.y));
        }
        return out;
    }

    private byte[] encodeJpeg(BufferedImage img) throws Exception {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("no JPEG writer available");
        }
        ImageWriter writer = writers.next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
            writer.setOutput(new MemoryCacheImageOutputStream(bos));
            writer.write(null, new javax.imageio.IIOImage(img, null, null), param);
            writer.dispose();
            return bos.toByteArray();
        } finally {
            try {
                writer.dispose();
            } catch (Exception ignored) {
                // Already handled or harmless.
            }
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] d = sha.digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Capture failed(Display display, String error) {
        return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                display == null ? null : display.id(), 0, 0, MIME_JPEG, null, null,
                Outcome.FAILED, error);
    }

    private static Capture denied(Display display, String error) {
        return new Capture(UUID.randomUUID().toString(), System.currentTimeMillis(),
                display == null ? null : display.id(), 0, 0, MIME_JPEG, null, null,
                Outcome.DENIED, error);
    }
}
