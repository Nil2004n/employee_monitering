package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.auth.Json;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Chromium native-messaging framing and the four-field forwarding rule. No browser involved. */
class NativeHostTest {
    static byte[] frame(String json) {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[4 + b.length];
        out[0] = (byte) b.length;
        out[1] = (byte) (b.length >> 8);
        out[2] = (byte) (b.length >> 16);
        out[3] = (byte) (b.length >> 24);
        System.arraycopy(b, 0, out, 4, b.length);
        return out;
    }

    static List<String> replies(byte[] raw) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i + 4 <= raw.length) {
            int n = (raw[i] & 255) | ((raw[i + 1] & 255) << 8) | ((raw[i + 2] & 255) << 16) | ((raw[i + 3] & 255) << 24);
            out.add(new String(raw, i + 4, n, StandardCharsets.UTF_8));
            i += 4 + n;
        }
        return out;
    }

    @Test
    void forwardsOnlyFocusedDomainAndReasonAndRepliesWithTheAgentsAnswer() throws Exception {
        List<Map<String, Object>> seen = new ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String msg = "{\"v\":1,\"type\":\"state\",\"seq\":7,\"focused\":true,\"domain\":\"example.com\",\"reason\":\"ok\","
                + "\"url\":\"https://x.test/secret?q=1\",\"title\":\"Private\",\"history\":[\"a\"]}";
        NativeHost.run(new ByteArrayInputStream(frame(msg)), out, (cmd, req) -> {
            assertEquals("domain-report", cmd);
            seen.add(new LinkedHashMap<>(req));
            return Map.of("ok", true, "accepted", true);
        });
        assertEquals(1, seen.size());
        assertEquals(java.util.Set.of("focused", "domain", "reason"), seen.get(0).keySet(), "nothing else is forwarded");
        assertEquals("example.com", seen.get(0).get("domain"));
        String reply = replies(out.toByteArray()).get(0);
        assertTrue(reply.contains("\"accepted\":true"));
        assertFalse(String.join("", seen.toString()).contains("secret"));
    }

    @Test
    void unknownTypesGarbageAndOversizedFramesAreRefusedWithoutReachingTheAgent() throws Exception {
        List<String> calls = new ArrayList<>();
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        in.write(frame("{\"type\":\"exec\",\"cmd\":\"clock-out\"}"));
        in.write(frame("not json"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NativeHost.run(new ByteArrayInputStream(in.toByteArray()), out, (c, r) -> {
            calls.add(c);
            return Map.of("ok", true);
        });
        assertTrue(calls.isEmpty(), "only 'state' messages are ever forwarded, and only as domain-report");
        List<String> r = replies(out.toByteArray());
        assertEquals(2, r.size());
        assertTrue(r.get(0).contains("unknown message type"));
        assertTrue(r.get(1).contains("unreadable message"));
        byte[] huge = {(byte) 0xff, (byte) 0xff, 0, 0};
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> NativeHost.run(new ByteArrayInputStream(huge), new ByteArrayOutputStream(), (c, x) -> Map.of()));
    }

    @Test
    void anAbsentAgentIsReportedNotHidden() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NativeHost.run(new ByteArrayInputStream(frame("{\"type\":\"state\",\"focused\":true,\"domain\":null,\"reason\":\"ok\"}")),
                out, (c, r) -> Map.of("ok", false, "error", "agent-not-running"));
        assertTrue(replies(out.toByteArray()).get(0).contains("agent-not-running"));
        assertEquals(Map.of("ok", false), Map.of("ok", Json.obj(Json.parse(replies(out.toByteArray()).get(0)), "r").get("ok")));
    }

    @Test
    void whenNoAgentRunsTheReplyNamesThatSoThePopupCanSayIt(@org.junit.jupiter.api.io.TempDir java.nio.file.Path profile) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NativeHost.run(new ByteArrayInputStream(frame("{\"v\":1,\"type\":\"state\",\"seq\":1,\"focused\":true,\"domain\":\"example.com\",\"reason\":\"ok\"}")), out, profile);
        String reply = replies(out.toByteArray()).get(0);
        assertTrue(reply.contains("\"ok\":false"), reply);
        assertTrue(reply.contains("agent-not-running"), reply);
    }
}
