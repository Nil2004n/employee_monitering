package com.keyring.daemon;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;

/** One newline-terminated JSON message each way, size-bounded. */
final class Wire {
    private Wire() {}

    static void writeLine(SocketChannel ch, String json) throws IOException {
        ByteBuffer out = ByteBuffer.wrap((json + "\n").getBytes(StandardCharsets.UTF_8));
        while (out.hasRemaining()) {
            ch.write(out);
        }
    }

    static String readLine(SocketChannel ch, int maxBytes) throws IOException {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        ByteBuffer buf = ByteBuffer.allocate(8192);
        while (true) {
            buf.clear();
            int n = ch.read(buf);
            if (n < 0) {
                throw new IOException("connection closed before a full message arrived");
            }
            for (int i = 0; i < n; i++) {
                byte b = buf.get(i);
                if (b == '\n') {
                    return collected.toString(StandardCharsets.UTF_8);
                }
                collected.write(b);
                if (collected.size() > maxBytes) {
                    throw new IOException("message too large");
                }
            }
        }
    }
}
