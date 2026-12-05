package com.keyring.testkit;

import com.sun.net.httpserver.HttpServer;
import com.keyring.auth.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * In-process fake of the Supabase Auth + PostgREST surface the app uses.
 * Label: MOCKED — these tests prove client behavior, not server behavior.
 */
public final class FakeSupabase implements AutoCloseable {
    public boolean tokenExchangeFails = false;
    public boolean failWrites = false; // HTTP 500 on upserts
    public boolean denyWrites = false; // HTTP 403 on upserts
    public boolean failObjects = false; // HTTP 500 on object upload
    public boolean denyObjects = false; // HTTP 403 on object upload/download
    /** Exact REST paths that fail with HTTP 500 (partial-failure tests). */
    public final java.util.Set<String> failPaths = new java.util.HashSet<>();
    public String expectedBearer = "tok";
    public String password = "pa\"ss \\ word";
    public String tokenUserId = "user-1";
    public String tokenEmail = "tester@example.com";

    public final Map<String, Map<String, String>> employees = new LinkedHashMap<>();
    public final Map<String, List<Map<String, String>>> memberships = new LinkedHashMap<>();
    public final Map<String, Map<String, String>> devices = new LinkedHashMap<>();
    public final Map<String, String> sessions = new LinkedHashMap<>();
    public final Map<String, String> events = new LinkedHashMap<>();
    public final Map<String, String> telemetry = new LinkedHashMap<>();
    public final Map<String, String> observations = new LinkedHashMap<>();
    public final Map<String, String> analysisWindows = new LinkedHashMap<>();
    public final Map<String, String> analysisFindings = new LinkedHashMap<>();
    public final Map<String, String> activityWindows = new LinkedHashMap<>();
    public final Map<String, String> activityRatings = new LinkedHashMap<>();
    public final Map<String, String> shotMeta = new LinkedHashMap<>();
    public final Map<String, String> batches = new LinkedHashMap<>();
    /** Simulates a schema without migration 20261214: the probe function is missing (HTTP 404). */
    public boolean batchesUnsupported = false;
    public final Map<String, byte[]> objects = new LinkedHashMap<>();
    /** Every request the fake receives (any path), so tests can prove that a feature that is off sends nothing at all. */
    public volatile int requestCount = 0;
    public int sessionWrites = 0;
    public int eventWrites = 0;
    public int telemetryWrites = 0;
    public int shotMetaWrites = 0;
    public int objectWrites = 0;

    private final HttpServer server;

    public FakeSupabase() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 10);
        server.createContext("/", exchange -> {
            requestCount++;
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            try {
                if (path.equals("/auth/v1/token")) {
                    if (query != null && query.contains("grant_type=password")) {
                        Map<String, Object> body = readBody(exchange);
                        if (!tokenEmail.equals(body.get("email"))
                                || !password.equals(body.get("password"))) {
                            send(exchange, 400, "{\"code\":400,\"error_code\":\"invalid_credentials\","
                                    + "\"msg\":\"Invalid login credentials\"}");
                            return;
                        }
                    }
                    if (tokenExchangeFails) {
                        send(exchange, 400, "{\"error\":\"invalid_grant\"}");
                    } else {
                        send(exchange, 200, "{\"access_token\":\"tok\",\"refresh_token\":\"ref\","
                                + "\"expires_in\":3600,\"user\":{\"id\":" + jq(tokenUserId)
                                + ",\"email\":" + jq(tokenEmail) + "}}");
                    }
                } else if (path.equals("/rest/v1/employees")) {
                    requireAuth(exchange);
                    String uid = param(query, "auth_user_id");
                    if (uid != null && uid.startsWith("eq.")) {
                        uid = uid.substring(3);
                    }
                    List<Object> rows = new ArrayList<>();
                    Map<String, String> e = employees.get(uid);
                    if (e != null) {
                        rows.add(Map.of("id", e.get("id"), "tenant_id", e.get("tenant_id"),
                                "email", e.get("email")));
                    }
                    send(exchange, 200, toJsonArray(rows));
                } else if (path.equals("/rest/v1/workspace_members")) {
                    requireAuth(exchange);
                    String emp = param(query, "employee_id");
                    if (emp != null && emp.startsWith("eq.")) {
                        emp = emp.substring(3);
                    }
                    List<Object> rows = new ArrayList<>();
                    for (Map<String, String> ws : memberships.getOrDefault(emp, List.of())) {
                        rows.add(Map.of("workspace", Map.of("id", ws.get("id"),
                                "code", ws.get("code"), "name", ws.get("name"),
                                "tenant_id", ws.get("tenant_id"))));
                    }
                    send(exchange, 200, toJsonArray(rows));
                } else if (path.equals("/rest/v1/devices")) {
                    requireAuth(exchange);
                    if (exchange.getRequestMethod().equals("GET")) {
                        String emp = stripEq(param(query, "employee_id"));
                        String host = stripEq(param(query, "hostname"));
                        List<Object> rows = new ArrayList<>();
                        for (Map.Entry<String, Map<String, String>> d : devices.entrySet()) {
                            if (d.getValue().get("employee_id").equals(emp)
                                    && d.getValue().get("hostname").equals(host)) {
                                rows.add(Map.of("id", d.getKey()));
                            }
                        }
                        send(exchange, 200, toJsonArray(rows));
                    } else {
                        Map<String, Object> body = readBody(exchange);
                        devices.put(String.valueOf(body.get("id")),
                                Map.of("employee_id", String.valueOf(body.get("employee_id")),
                                        "hostname", String.valueOf(body.get("hostname"))));
                        send(exchange, 201, "{}");
                    }
                } else if (path.equals("/rest/v1/work_sessions")) {
                    requireAuth(exchange);
                    writeResult(exchange, sessions, true);
                    sessionWrites++;
                } else if (path.equals("/rest/v1/session_events")) {
                    requireAuth(exchange);
                    writeResult(exchange, events, false);
                    eventWrites++;
                } else if (path.equals("/rest/v1/telemetry_samples")) {
                    requireAuth(exchange);
                    writeResult(exchange, telemetry, false);
                    telemetryWrites++;
                } else if (path.equals("/rest/v1/analysis_windows")) {
                    requireAuth(exchange);
                    writeResult(exchange, analysisWindows, false);
                } else if (path.equals("/rest/v1/activity_ratings")) {
                    requireAuth(exchange);
                    writeResult(exchange, activityRatings, false);
                } else if (path.equals("/rest/v1/activity_windows")) {
                    requireAuth(exchange);
                    writeResult(exchange, activityWindows, false);
                } else if (path.equals("/rest/v1/analysis_findings")) {
                    requireAuth(exchange);
                    writeResult(exchange, analysisFindings, false);
                } else if (path.equals("/rest/v1/evidence_batches")) {
                    requireAuth(exchange);
                    writeResult(exchange, batches, false);
                } else if (path.equals("/rest/v1/rpc/mon_batches_supported")) {
                    requireAuth(exchange);
                    exchange.getRequestBody().readAllBytes();
                    if (batchesUnsupported) {
                        send(exchange, 404, "{\"code\":\"PGRST202\",\"message\":\"function not found\"}");
                    } else {
                        send(exchange, 200, "1");
                    }
                } else if (path.equals("/rest/v1/observations")) {
                    requireAuth(exchange);
                    writeResult(exchange, observations, false);
                } else if (path.equals("/rest/v1/screenshots")) {
                    requireAuth(exchange);
                    writeResult(exchange, shotMeta, false);
                    shotMetaWrites++;
                } else if (path.startsWith("/storage/v1/object/evidence/")) {
                    requireAuth(exchange);
                    if (denyObjects) {
                        send(exchange, 403, "{\"message\":\"denied by policy\"}");
                    } else if (failObjects) {
                        send(exchange, 500, "{\"message\":\"boom\"}");
                    } else {
                        String key = path.substring("/storage/v1/object/evidence/".length());
                        byte[] bytes = exchange.getRequestBody().readAllBytes();
                        objects.put(key, bytes);
                        objectWrites++;
                        send(exchange, 200, "{\"Key\":" + jq(key) + "}");
                    }
                } else if (path.startsWith("/storage/v1/object/authenticated/evidence/")) {
                    requireAuth(exchange);
                    if (denyObjects) {
                        send(exchange, 403, "{\"message\":\"denied by policy\"}");
                    } else {
                        String key = path.substring(
                                "/storage/v1/object/authenticated/evidence/".length());
                        byte[] bytes = objects.get(key);
                        if (bytes == null) {
                            send(exchange, 404, "{\"message\":\"not found\"}");
                        } else {
                            exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                            exchange.sendResponseHeaders(200, bytes.length);
                            try (OutputStream os = exchange.getResponseBody()) {
                                os.write(bytes);
                            }
                        }
                    }
                } else {
                    send(exchange, 404, "{\"error\":\"no such fake route\"}");
                }
            } catch (Denied d) {
                send(exchange, 401, "{\"error\":\"bad token\"}");
            } catch (Exception e) {
                send(exchange, 500, "{\"error\":\"fake crashed\"}");
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void writeResult(com.sun.net.httpserver.HttpExchange ex,
                             Map<String, String> table, boolean single) throws Exception {
        if (failPaths.contains(ex.getRequestURI().getPath())) {
            send(ex, 500, "{\"message\":\"boom\"}");
            return;
        }
        if (denyWrites) {
            send(ex, 403, "{\"message\":\"denied by policy\"}");
            return;
        }
        if (failWrites) {
            send(ex, 500, "{\"message\":\"boom\"}");
            return;
        }
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Object parsed = Json.parse(body);
        if (single) {
            Map<String, Object> o = Json.obj(parsed, "row");
            table.put(String.valueOf(o.get("id")), body);
        } else {
            for (Object item : Json.arr(parsed, "rows")) {
                Map<String, Object> o = Json.obj(item, "row");
                table.put(String.valueOf(o.get("id")), JsonBody.compact(item));
            }
        }
        send(ex, 201, "{}");
    }

    private void requireAuth(com.sun.net.httpserver.HttpExchange ex) throws Denied {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        if (!("Bearer " + expectedBearer).equals(h)) {
            throw new Denied();
        }
    }

    private static final class Denied extends Exception {}

    private Map<String, Object> readBody(com.sun.net.httpserver.HttpExchange ex) throws Exception {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return Json.obj(Json.parse(body), "body");
    }

    private static void send(com.sun.net.httpserver.HttpExchange ex, int code, String body)
            throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    private static String param(String query, String key) {
        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            int i = part.indexOf('=');
            if (i > 0 && part.substring(0, i).equals(key)) {
                return URLDecoder.decode(part.substring(i + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static String stripEq(String v) {
        if (v != null && v.startsWith("eq.")) {
            return v.substring(3);
        }
        return v;
    }

    private static String toJsonArray(List<Object> rows) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(JsonBody.compact(rows.get(i)));
        }
        return sb.append(']').toString();
    }

    static String jq(String v) {
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
