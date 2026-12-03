package com.keyring.collect;

import java.awt.image.BufferedImage;

/**
 * Optional redaction: replaces every {@code block x block} square by its average colour. It is applied to the
 * in-memory capture before it is encoded or written, so the original pixels never reach storage. This lowers the
 * legibility of text; it does NOT promise that sensitive content (large type, logos, colours, layout) is removed.
 */
public final class Pixelate {
    private Pixelate() {}

    public static BufferedImage apply(BufferedImage src, int block) {
        if (block < 1) {
            throw new IllegalArgumentException("block must be >= 1");
        }
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y += block) {
            for (int x = 0; x < w; x += block) {
                int bw = Math.min(block, w - x);
                int bh = Math.min(block, h - y);
                long r = 0;
                long g = 0;
                long b = 0;
                for (int j = 0; j < bh; j++) {
                    for (int i = 0; i < bw; i++) {
                        int p = src.getRGB(x + i, y + j);
                        r += (p >> 16) & 255;
                        g += (p >> 8) & 255;
                        b += p & 255;
                    }
                }
                long n = (long) bw * bh;
                int avg = (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
                for (int j = 0; j < bh; j++) {
                    for (int i = 0; i < bw; i++) {
                        out.setRGB(x + i, y + j, avg);
                    }
                }
            }
        }
        return out;
    }
}
