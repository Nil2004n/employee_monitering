package com.keyring.analysis;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs one bounded {@code journalctl} command. Arguments are a list (never a
 * shell string), output is read with hard limits on lines, bytes per line and
 * time, and error output is reduced to a fixed classification: its text is
 * never kept, because it can contain log content.
 */
interface JournalRunner {
    /** One output line. Oversized lines carry no text, only a cursor when one could be found. */
    record Line(String text, boolean oversize, String cursor) {}

    /** Why a run failed, in fixed words. */
    enum Problem { NONE, SEEK_FAILED, PERMISSION, TIMEOUT, OTHER }

    record Output(int exit, List<Line> lines, boolean truncated, Problem problem) {}

    Output run(List<String> command, int maxLines, int maxLineBytes, long timeoutMs) throws IOException;

    /** The real implementation. */
    static JournalRunner process() {
        return (command, maxLines, maxLineBytes, timeoutMs) -> {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.environment().put("LC_ALL", "C");
            Process p = pb.start();
            p.getOutputStream().close();
            CompletableFuture<Problem> stderr = CompletableFuture.supplyAsync(() -> classify(p.getErrorStream()));
            Thread watchdog = Thread.ofVirtual().unstarted(() -> {
                try {
                    if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                        p.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    p.destroyForcibly();
                }
            });
            watchdog.start();
            List<Line> lines = new ArrayList<>();
            boolean truncated = false;
            try (InputStream in = p.getInputStream()) {
                truncated = readLines(in, lines, maxLines, maxLineBytes);
            } catch (IOException ignored) {
                // The process was killed (timeout) or closed early; handled below.
            }
            if (truncated) {
                p.destroyForcibly();
            }
            boolean timedOut;
            try {
                timedOut = !truncated && !p.waitFor(1, TimeUnit.SECONDS);
                if (timedOut) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } finally {
                watchdog.interrupt();
            }
            Problem problem = stderr.getNow(Problem.NONE);
            try {
                problem = stderr.get(1, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Keep what was classified so far.
            }
            int exit = p.isAlive() ? -1 : p.exitValue();
            if (!truncated && exit != 0 && problem == Problem.NONE) {
                problem = exit == 137 || exit == 143 ? Problem.TIMEOUT : Problem.OTHER;
            }
            return new Output(exit, lines, truncated, truncated ? Problem.NONE : problem);
        };
    }

    Pattern CURSOR = Pattern.compile("\"__CURSOR\"\\s*:\\s*\"([A-Za-z0-9=;_\\-]{1,200})\"");

    /** @return true when the line limit was reached before the stream ended */
    static boolean readLines(InputStream in, List<Line> out, int maxLines, int maxLineBytes)
            throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        boolean over = false;
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            for (int i = 0; i < n; i++) {
                byte b = buf[i];
                if (b == '\n') {
                    out.add(finish(head, over));
                    head.reset();
                    over = false;
                    if (out.size() >= maxLines) {
                        return true;
                    }
                } else if (head.size() < maxLineBytes) {
                    head.write(b);
                } else {
                    over = true; // keep reading to the end of the line, retain nothing more
                }
            }
        }
        if (head.size() > 0 || over) {
            out.add(finish(head, over));
        }
        return false;
    }

    private static Line finish(ByteArrayOutputStream head, boolean over) {
        String s = head.toString(StandardCharsets.UTF_8);
        if (!over) {
            return new Line(s, false, null);
        }
        Matcher m = CURSOR.matcher(s);
        return new Line(null, true, m.find() ? m.group(1) : null);
    }

    /** Reduces stderr to a fixed classification and discards the text. */
    private static Problem classify(InputStream err) {
        try (err) {
            byte[] raw = err.readNBytes(8192);
            String s = new String(raw, StandardCharsets.UTF_8);
            while (err.read() >= 0) {
                // drain
            }
            if (s.contains("Failed to seek to cursor")) {
                return Problem.SEEK_FAILED;
            }
            if (s.contains("insufficient permissions") || s.contains("Permission denied")) {
                return Problem.PERMISSION;
            }
            return Problem.NONE;
        } catch (IOException e) {
            return Problem.NONE;
        }
    }
}
