package com.keyring.activity;

import com.keyring.daemon.AgentClient;
import com.keyring.util.JsonOut;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The browser's native-messaging host: the process Chromium starts for the registered extension. It speaks
 * Chromium's framing (a 4-byte little-endian length, then UTF-8 JSON) on stdin/stdout and forwards each
 * report to the already-running KeyRing agent over the agent's private local socket. It opens no port of its
 * own and keeps nothing. It never forwards anything but the four known fields.
 */
public final class NativeHost {
    private NativeHost() {}

    static final int MAX_MESSAGE = 4096;

    /** Sends one command to the agent; replaced in tests. */
    public interface Agent {
        Map<String, Object> call(String cmd, Map<String, Object> request) throws IOException;
    }

    public static int run(InputStream in, OutputStream out, Path profile) throws IOException {
        AgentClient client = new AgentClient(profile);
        return run(in, out, (cmd, req) -> {
            try {
                AgentClient.Reply r = client.call(cmd, req);
                Map<String, Object> m = new LinkedHashMap<>(r.data());
                m.put("ok", r.ok());
                m.put("message", r.message());   // the agent's own fixed wording ("accepted", "ignored: ... is off"); shown by the toolbar popup
                return m;
            } catch (AgentClient.NotRunning e) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", false);
                m.put("error", "agent-not-running");
                return m;
            }
        });
    }

    public static int run(InputStream in, OutputStream out, Agent agent) throws IOException {
        DataInputStream data = new DataInputStream(in);
        while (true) {
            byte[] msg;
            try {
                msg = readFrame(data);
            } catch (EOFException browserClosed) {
                return 0;
            }
            Map<String, Object> reply = new LinkedHashMap<>();
            try {
                Map<String, Object> req = com.keyring.auth.Json.obj(com.keyring.auth.Json.parse(
                        new String(msg, StandardCharsets.UTF_8)), "message");
                if (!"state".equals(req.get("type"))) {
                    reply.put("ok", false);
                    reply.put("error", "unknown message type");
                } else {
                    Map<String, Object> forward = new LinkedHashMap<>();
                    forward.put("focused", Boolean.TRUE.equals(req.get("focused")));
                    forward.put("domain", req.get("domain") instanceof String s ? s : null);
                    forward.put("reason", req.get("reason") instanceof String s ? s : null);
                    reply.putAll(agent.call("domain-report", forward));
                }
            } catch (Exception e) {
                reply.put("ok", false);
                reply.put("error", "unreadable message");
            }
            writeFrame(out, JsonOut.write(reply).getBytes(StandardCharsets.UTF_8));
        }
    }

    static byte[] readFrame(DataInputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0) {
            throw new EOFException();
        }
        int len = b0 | (in.readUnsignedByte() << 8) | (in.readUnsignedByte() << 16) | (in.readUnsignedByte() << 24);
        if (len < 0 || len > MAX_MESSAGE) {
            throw new IOException("message too large");
        }
        byte[] buf = new byte[len];
        in.readFully(buf);
        return buf;
    }

    static void writeFrame(OutputStream out, byte[] body) throws IOException {
        int n = body.length;
        out.write(new byte[] {(byte) n, (byte) (n >> 8), (byte) (n >> 16), (byte) (n >> 24)});
        out.write(body);
        out.flush();
    }
}
