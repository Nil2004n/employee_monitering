package com.xyz.daemon;

import com.xyz.auth.AuthException;
import com.xyz.auth.AuthState;
import com.xyz.auth.Json;
import com.xyz.util.JsonOut;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * How the CLI and the UI control the running agent. Stateless: one connection
 * per request, so clients can come and go without affecting collection.
 */
public final class AgentClient {
    public static final Duration QUICK = Duration.ofSeconds(10);
    public static final Duration LONG = Duration.ofMinutes(15);
    private static final int MAX_REPLY_BYTES = 1 << 20;

    private static final ScheduledExecutorService TIMEOUTS =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "xyz-ipc-timeout");
                t.setDaemon(true);
                return t;
            });

    private final Path home;

    public AgentClient(Path home) {
        this.home = home;
    }

    /** No agent is listening for this profile. */
    public static final class NotRunning extends IOException {
        public NotRunning(String message) {
            super(message);
        }
    }

    /** The agent's answer: {@code code} mirrors the CLI exit codes. */
    public record Reply(boolean ok, int code, String message, Map<String, Object> data) {}

    public boolean isRunning() {
        try {
            return call("ping", Map.of(), Duration.ofSeconds(3)).ok();
        } catch (IOException e) {
            return false;
        }
    }

    public Reply call(String command) throws IOException {
        return call(command, Map.of(), QUICK);
    }

    public Reply call(String command, Map<String, ?> args) throws IOException {
        return call(command, args, QUICK);
    }

    public Reply call(String command, Map<String, ?> args, Duration timeout) throws IOException {
        Path socket = AgentSocket.path(home);
        if (!Files.exists(socket)) {
            throw new NotRunning("the xyz agent is not running (start it: xyz agent start)");
        }
        Map<String, Object> request = new LinkedHashMap<>(args);
        request.put("cmd", command);
        try (SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            try {
                ch.connect(UnixDomainSocketAddress.of(socket));
            } catch (IOException e) {
                throw new NotRunning("the xyz agent is not responding (stale socket; "
                        + "start it: xyz agent start)");
            }
            ScheduledFuture<?> guard = TIMEOUTS.schedule(() -> {
                try {
                    ch.close();
                } catch (IOException ignored) {
                    // The blocked call fails either way.
                }
            }, timeout.toMillis(), TimeUnit.MILLISECONDS);
            try {
                Wire.writeLine(ch, JsonOut.write(request));
                String line = Wire.readLine(ch, MAX_REPLY_BYTES);
                return parse(line);
            } catch (java.nio.channels.AsynchronousCloseException e) {
                throw new IOException("the agent did not answer '" + command + "' within "
                        + timeout.toSeconds() + "s");
            } finally {
                guard.cancel(false);
            }
        }
    }

    /** Hands a completed browser sign-in to the agent over the private socket. */
    public Reply signIn(AuthState state) throws IOException {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("userId", state.userId());
        args.put("email", state.email());
        args.put("accessToken", state.accessToken());
        args.put("refreshToken", state.refreshToken());
        args.put("expiresAt", state.expiresAt().toEpochMilli());
        return call("auth-set", args, Duration.ofMinutes(2));
    }

    private static Reply parse(String line) throws IOException {
        try {
            Map<String, Object> o = Json.obj(Json.parse(line), "agent reply");
            boolean ok = Boolean.TRUE.equals(o.get("ok"));
            int code = o.get("code") instanceof Number n ? n.intValue() : ok ? 0 : 1;
            Map<String, Object> data = o.get("data") == null
                    ? Map.of() : Json.obj(o.get("data"), "data");
            return new Reply(ok, code, Json.str(o, "message"), data);
        } catch (AuthException e) {
            throw new IOException("unreadable agent reply", e);
        }
    }
}
