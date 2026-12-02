package com.keyring.collect;

import com.keyring.agent.SessionStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Selected display index, persisted in the user-private home dir
 * ({@code collector.properties}, 0600) so the UI selection and the
 * {@code keyring collect} daemon agree. CLI flags override for one run only.
 */
public final class DisplayTarget {
    private final Path file;
    private volatile int index;

    public DisplayTarget(SessionStore store, int def) throws IOException {
        this(store.dir().resolve("collector.properties"), def);
    }

    DisplayTarget(Path file, int def) throws IOException {
        this.file = file;
        this.index = read(file, def);
    }

    /** Re-read each time so a running collector sees a changed selection. */
    public int get() {
        index = read(file, index);
        return index;
    }

    public void set(int index) throws IOException {
        if (index < 0 || index > 32) {
            throw new IOException("display index out of range: " + index);
        }
        Properties props = new Properties();
        if (Files.isRegularFile(file)) {
            try (var in = Files.newInputStream(file)) {
                props.load(in);
            }
        }
        props.setProperty("screenshot.display", String.valueOf(index));
        var out = new java.io.ByteArrayOutputStream();
        props.store(out, "keyring collector target (owner-only)");
        com.keyring.util.Durable.write(file, out.toByteArray());
        this.index = index;
    }

    private static int read(Path file, int def) {
        try {
            if (!Files.isRegularFile(file)) {
                return Math.max(0, def);
            }
            Properties props = new Properties();
            try (var in = Files.newInputStream(file)) {
                props.load(in);
            }
            return Math.max(0, Integer.parseInt(
                    props.getProperty("screenshot.display", String.valueOf(def)).trim()));
        } catch (Exception e) {
            return Math.max(0, def);
        }
    }
}
