package com.keyring.activity;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Windows idle time and foreground application, from ONE long-lived PowerShell helper (compiling the Win32 binding once;
 * one process per sample would cost about a second each). EXPERIMENTAL: written on Linux, never run on Windows.
 *
 * <p>The helper reads a line, and answers {@code idleMs|processName}. Only a number and the foreground process's executable
 * name are read: never a window title, command line, file name or content. A blocked helper is killed and restarted.
 */
public final class WindowsProbe {
    /** One request/response exchange with the helper (replaced by a fake in tests). */
    public interface Exchange extends AutoCloseable {
        String ask(long timeoutMs) throws IOException;

        @Override
        void close();
    }

    /** The helper program. No window title is requested; the process name comes from the process id only. */
    static final String SCRIPT = String.join("\n",
            "$ErrorActionPreference='Stop'",
            "Add-Type -Namespace K -Name W -MemberDefinition @'",
            "[StructLayout(LayoutKind.Sequential)] public struct LII { public uint cbSize; public uint dwTime; }",
            "[DllImport(\"user32.dll\")] public static extern bool GetLastInputInfo(ref LII p);",
            "[DllImport(\"user32.dll\")] public static extern IntPtr GetForegroundWindow();",
            "[DllImport(\"user32.dll\")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);",
            "'@",
            "while ($true) {",
            "  $line = [Console]::In.ReadLine(); if ($null -eq $line) { break }",
            "  $lii = New-Object K.W+LII; $lii.cbSize = 8",
            "  $idle = -1; if ([K.W]::GetLastInputInfo([ref]$lii)) {",
            "    $t = [int64][Environment]::TickCount; if ($t -lt 0) { $t += 4294967296 }",
            "    $idle = $t - [int64]$lii.dwTime; if ($idle -lt 0) { $idle += 4294967296 } }",
            "  $name = ''; $h = [K.W]::GetForegroundWindow()",
            "  if ($h -ne [IntPtr]::Zero) { $p = [uint32]0; [void][K.W]::GetWindowThreadProcessId($h, [ref]$p)",
            "    try { $name = (Get-Process -Id $p -ErrorAction Stop).ProcessName } catch { $name = '' } }",
            "  [Console]::Out.WriteLine(\"$idle|$name\"); [Console]::Out.Flush()",
            "}");

    /** One parsed answer. {@code idleMs} is -1 and {@code process} empty when unknown (for example a locked desktop). */
    public record Sample(long idleMs, String process) {}

    static final long COLD_START_MS = 30_000;

    private final java.util.function.Supplier<Exchange> factory;
    private Exchange exchange;

    public WindowsProbe(java.util.function.Supplier<Exchange> factory) {
        this.factory = factory;
    }

    private static WindowsProbe shared;

    /** One helper process per agent, shared by the idle and foreground-application sources. */
    public static synchronized WindowsProbe shared() {
        if (shared == null) {
            shared = real();
        }
        return shared;
    }

    public static WindowsProbe real() {
        WindowsProbe p = new WindowsProbe(PowerShellExchange::new);
        Runtime.getRuntime().addShutdownHook(new Thread(p::close));
        return p;
    }

    /** One reading; restarts the helper once after a failure. */
    public synchronized Sample sample(long timeoutMs) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                boolean fresh = exchange == null;
                if (fresh) {
                    exchange = factory.get();
                }
                // The first answer waits for PowerShell to start and compile the Win32 binding (slow under Defender); a short
                // timeout would kill the helper again and again so that it never produced a reading.
                return parse(exchange.ask(fresh ? Math.max(timeoutMs, COLD_START_MS) : timeoutMs));
            } catch (IOException e) {
                last = e;
                close();
            }
        }
        throw last;
    }

    public synchronized void close() {
        if (exchange != null) {
            exchange.close();
            exchange = null;
        }
    }

    static Sample parse(String line) throws IOException {
        if (line == null) {
            throw new IOException("helper closed");
        }
        int bar = line.indexOf('|');
        if (bar < 0) {
            throw new IOException("unexpected helper output");
        }
        try {
            long idle = Long.parseLong(line.substring(0, bar).trim());
            return new Sample(idle, line.substring(bar + 1).trim());
        } catch (NumberFormatException e) {
            throw new IOException("unexpected helper output");
        }
    }

    /** The real helper: {@code powershell -File} on a temp script, then one line per request. */
    static final class PowerShellExchange implements Exchange {
        private final Process process;
        private final java.nio.file.Path script;
        private final Writer in;
        private final BufferedReader out;
        private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "keyring-windows-probe");
            t.setDaemon(true);
            return t;
        });

        PowerShellExchange() {
            try {
                // The script goes in a per-user temp file (run with -File) so that stdin belongs to the request loop alone.
                script = java.nio.file.Files.createTempFile("keyring-probe", ".ps1");
                java.nio.file.Files.writeString(script, SCRIPT + "\n", StandardCharsets.UTF_8);
                process = new ProcessBuilder(List.of("powershell.exe", "-NoProfile", "-NonInteractive",
                        "-ExecutionPolicy", "Bypass", "-File", script.toString()))
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                in = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
                out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException("powershell.exe could not be started", e);
            }
        }

        @Override
        public String ask(long timeoutMs) throws IOException {
            in.write("\n");
            in.flush();
            Future<String> f = reader.submit(out::readLine);
            try {
                return f.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                f.cancel(true);
                throw new IOException("helper did not answer");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException("helper failed");
            }
        }

        @Override
        public void close() {
            process.destroyForcibly();
            reader.shutdownNow();
            try {
                java.nio.file.Files.deleteIfExists(script);
            } catch (IOException ignored) {
                // a temp file; harmless if it stays
            }
        }
    }

    /** Idle time from the shared helper. */
    public static IdleSource idleSource(WindowsProbe probe) {
        return new IdleSource() {
            @Override
            public String name() {
                return "Windows GetLastInputInfo";
            }

            @Override
            public Reading read() {
                try {
                    Sample s = probe.sample(8000);
                    return s.idleMs() < 0 ? Reading.of(State.FAILED, "Windows did not report input time")
                            : Reading.ok(s.idleMs());
                } catch (IOException | IllegalStateException e) {
                    return Reading.of(State.FAILED, "the Windows helper could not be read");
                }
            }
        };
    }

    /** Foreground application (executable name only) from the shared helper. */
    public static AppSource appSource(WindowsProbe probe) {
        return new AppSource() {
            @Override
            public String name() {
                return "Windows foreground process name";
            }

            @Override
            public Reading read() {
                try {
                    String id = AppSources.normalize(probe.sample(8000).process());
                    return id == null ? Reading.of(IdleSource.State.FAILED,
                            "no foreground application (locked, secure desktop, or protected process)") : Reading.ok(id);
                } catch (IOException | IllegalStateException e) {
                    return Reading.of(IdleSource.State.FAILED, "the Windows helper could not be read");
                }
            }
        };
    }
}
