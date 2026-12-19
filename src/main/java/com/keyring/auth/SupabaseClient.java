package com.keyring.auth;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Minimal Supabase client over {@link HttpClient} (no extra dependencies).
 * Chosen approach for Milestone B: authenticated PostgREST calls guarded by
 * RLS (see migration 0002), not a separate ingestion function.
 *
 * <p>401/403 responses become {@link AuthException} (re-login, not retry);
 * network errors and 5xx become {@link IOException} (safe to retry: all
 * writes are idempotent upserts on stable client-generated IDs).
 */
public final class SupabaseClient {
    private final String baseUrl;
    private final String anonKey;
    private final HttpClient http;

    public SupabaseClient(SupabaseConfig config) {
        this(config.url(), config.anonKey(), HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15)).build());
    }

    SupabaseClient(String baseUrl, String anonKey) {
        this(baseUrl, anonKey, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15)).build());
    }

    public SupabaseClient(String baseUrl, String anonKey, HttpClient http) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.anonKey = anonKey;
        this.http = http;
    }

    // ---- auth ----

    /**
     * Email and password sign-in. The password is sent once over TLS to the
     * auth server and is never stored or logged by this application.
     */
    public AuthState signInWithPassword(String email, char[] password)
            throws AuthException, IOException {
        String body = "{\"email\":" + jq(email) + ",\"password\":"
                + jq(new String(password)) + "}";
        try {
            return toAuthState(post("/auth/v1/token?grant_type=password", body,
                    "application/json", null));
        } catch (AuthException e) {
            // The server's reply is reduced to what the person can act on.
            String m = String.valueOf(e.getMessage());
            if (m.contains("invalid_credentials") || m.contains("invalid_grant")) {
                throw new AuthException("email or password is incorrect.", e.httpStatus());
            }
            if (m.contains("email_not_confirmed")) {
                throw new AuthException("this email address is not confirmed yet.",
                        e.httpStatus());
            }
            if (m.contains("email_provider_disabled")) {
                throw new AuthException("email sign-in is disabled on this Supabase project.",
                        e.httpStatus());
            }
            throw e;
        }
    }

    public AuthState refresh(String refreshToken) throws AuthException, IOException {
        String body = "{\"refresh_token\":" + jq(refreshToken) + "}";
        String resp = post("/auth/v1/token?grant_type=refresh_token", body,
                "application/json", null);
        return toAuthState(resp);
    }

    private AuthState toAuthState(String resp) throws AuthException {
        Map<String, Object> o = Json.obj(Json.parse(resp), "token response");
        String uid = userIdOf(o);
        String email = Json.str(o, "email");
        if (email == null) {
            Object user = o.get("user");
            if (user instanceof Map) {
                email = Json.str(Json.obj(user, "user"), "email");
            }
        }
        String at = Json.str(o, "access_token");
        String rt = Json.str(o, "refresh_token");
        Object exp = o.get("expires_in");
        if (uid == null || at == null) {
            throw new AuthException("sign-in failed: token response missing user or access token.");
        }
        long expMs = System.currentTimeMillis() + 3_600_000L;
        if (exp instanceof Number) {
            expMs = System.currentTimeMillis() + ((Number) exp).longValue() * 1000L;
        }
        return new AuthState(uid, email, at, rt, expMs);
    }

    private static String userIdOf(Map<String, Object> o) throws AuthException {
        String id = Json.str(o, "user_id");
        if (id != null) {
            return id;
        }
        Object user = o.get("user");
        if (user instanceof Map) {
            return Json.str(Json.obj(user, "user"), "id");
        }
        return null;
    }

    // ---- data ----

    /** Employee row + workspace memberships for the signed-in user. */
    public List<Membership> listMemberships(String accessToken, String authUserId)
            throws AuthException, IOException {
        String emp = get("/rest/v1/employees?auth_user_id=eq." + authUserId
                + "&select=id,tenant_id,email", accessToken);
        List<Object> rows = Json.arr(Json.parse(emp), "employees");
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, Object> e = Json.obj(rows.get(0), "employee");
        String employeeId = Json.str(e, "id");
        String tenantId = Json.str(e, "tenant_id");
        String email = Json.str(e, "email");
        String mem = get("/rest/v1/workspace_members?employee_id=eq." + employeeId
                + "&select=workspace:workspaces(id,code,name,tenant_id)", accessToken);
        List<Object> mrows = Json.arr(Json.parse(mem), "memberships");
        List<Membership> out = new ArrayList<>();
        for (Object r : mrows) {
            Map<String, Object> ws = Json.obj(Json.obj(r, "member").get("workspace"), "workspace");
            out.add(new Membership(employeeId, tenantId,
                    Json.str(ws, "id"), Json.str(ws, "code"),
                    Json.str(ws, "name"), email));
        }
        return out;
    }

    /**
     * Calls one database function ({@code /rest/v1/rpc/<name>}) as the signed-in user and returns the parsed JSON answer (a map, a list, or null for an empty answer).
     * The database decides what this user may see; the name is checked here only so it can never alter the request path.
     */
    public Object rpc(String accessToken, String function, Map<String, Object> args)
            throws AuthException, IOException {
        if (function == null || !function.matches("[a-z][a-z0-9_]{0,62}")) {
            throw new IllegalArgumentException("not a function name: " + function);
        }
        String resp = post("/rest/v1/rpc/" + function, com.keyring.util.JsonOut.write(args == null ? Map.of() : args),
                "application/json", accessToken);
        return resp == null || resp.isBlank() ? null : Json.parse(resp);
    }

    /** Finds this employee's device row by hostname, creating it when absent. */
    public String ensureDevice(String accessToken, String tenantId, String employeeId,
                               String deviceId, String hostname, String os)
            throws AuthException, IOException {
        String found = get("/rest/v1/devices?employee_id=eq." + employeeId
                + "&hostname=eq." + form(hostname) + "&select=id&limit=1", accessToken);
        List<Object> rows = Json.arr(Json.parse(found), "devices");
        if (!rows.isEmpty()) {
            return Json.str(Json.obj(rows.get(0), "device"), "id");
        }
        String body = "{\"id\":" + jq(deviceId) + ",\"tenant_id\":" + jq(tenantId)
                + ",\"employee_id\":" + jq(employeeId)
                + ",\"hostname\":" + jq(hostname) + ",\"os\":" + jq(os) + "}";
        post("/rest/v1/devices", body, "application/json", accessToken);
        return deviceId;
    }

    /** Idempotent session upsert (stable client ID; retry sends the same row). */
    public void upsertSession(String accessToken, String id, String tenantId,
                              String workspaceId, String employeeId, String deviceId,
                              String clockInIso, String clockOutIso)
            throws AuthException, IOException {
        String body = "{\"id\":" + jq(id) + ",\"tenant_id\":" + jq(tenantId)
                + ",\"workspace_id\":" + jq(workspaceId)
                + ",\"employee_id\":" + jq(employeeId) + ",\"device_id\":" + jq(deviceId)
                + ",\"clock_in_at\":" + jq(clockInIso)
                + ",\"clock_out_at\":" + (clockOutIso == null ? "null" : jq(clockOutIso)) + "}";
        upsert("/rest/v1/work_sessions?on_conflict=id", body, accessToken);
    }

    /** Idempotent event upserts (stable client-generated event IDs). */
    public void upsertEvents(String accessToken, List<EventRow> events)
            throws AuthException, IOException {
        if (events.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < events.size(); i++) {
            EventRow e = events.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(jq(e.id()))
                    .append(",\"session_id\":").append(jq(e.sessionId()))
                    .append(",\"type\":").append(jq(e.type()))
                    .append(",\"reason\":").append(jq(e.reason()))
                    .append(",\"at\":").append(jq(e.atIso())).append('}');
        }
        upsert("/rest/v1/session_events?on_conflict=id", sb.append(']').toString(), accessToken);
    }

    public record EventRow(String id, String sessionId, String type, String reason, String atIso) {}

    /** Telemetry batch upsert (stable client IDs; chunked by caller). */
    public void upsertTelemetry(String accessToken, List<TelemetryRow> rows)
            throws AuthException, IOException {
        if (rows.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            TelemetryRow r = rows.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(jq(r.id()))
                    .append(",\"session_id\":").append(jq(r.sessionId()))
                    .append(",\"at\":").append(jq(r.atIso()))
                    .append(",\"cpu_pct\":").append(r.cpuPct() == null ? "null" : r.cpuPct())
                    .append(",\"mem_used_bytes\":").append(n(r.memUsedBytes()))
                    .append(",\"mem_total_bytes\":").append(n(r.memTotalBytes()))
                    .append('}');
        }
        upsert("/rest/v1/telemetry_samples?on_conflict=id", sb.append(']').toString(), accessToken);
    }

    public record TelemetryRow(String id, String sessionId, String atIso,
                               Double cpuPct, Long memUsedBytes, Long memTotalBytes) {}

    /** Optional-collector readings (stable client IDs; needs migration 0004). */
    public void upsertObservations(String accessToken, List<ObservationRow> rows)
            throws AuthException, IOException {
        if (rows.isEmpty()) {
            return;
        }
        List<Map<String, Object>> body = new ArrayList<>();
        for (ObservationRow r : rows) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", r.id());
            m.put("session_id", r.sessionId());
            m.put("at", r.atIso());
            m.put("kind", r.kind());
            m.put("status", r.status());
            m.put("source", r.source());
            m.put("data", r.data());
            m.put("detail", r.detail());
            body.add(m);
        }
        upsert("/rest/v1/observations?on_conflict=id", com.keyring.util.JsonOut.write(body),
                accessToken);
    }

    public record ObservationRow(String id, String sessionId, String atIso, String kind,
                                 String status, String source, Map<String, Object> data,
                                 String detail) {}

    /**
     * Derived analysis rows (windows first, then findings). Needs the analysis
     * migration. Rows are built by the uploader from aggregates; no log content
     * can be in them.
     */
    public void upsertAnalysis(String accessToken, String table, List<Map<String, Object>> rows)
            throws AuthException, IOException {
        if (rows.isEmpty()) {
            return;
        }
        if (!table.equals("analysis_windows") && !table.equals("analysis_findings")
                && !table.equals("activity_windows") && !table.equals("activity_ratings")
                && !table.equals("evidence_batches")) {
            throw new IllegalArgumentException("unexpected table");
        }
        upsert("/rest/v1/" + table + "?on_conflict=id", com.keyring.util.JsonOut.write(rows), accessToken);
    }

    /**
     * Asks whether the server schema supports minute batches (migration 20261214). True: yes. False: the function does not exist (HTTP 404), so
     * the caller must not send batches and the after-clock-out path carries everything. Any other failure is thrown (it is not a statement about the schema).
     */
    public boolean batchesSupported(String accessToken) throws AuthException, IOException {
        try {
            post("/rest/v1/rpc/mon_batches_supported", "{}", "application/json", accessToken);
            return true;
        } catch (IOException e) {
            if (String.valueOf(e.getMessage()).contains("HTTP 404")) {
                return false;
            }
            throw e;
        }
    }

    /** Screenshot metadata upsert (stable client IDs). */
    public void upsertScreenshots(String accessToken, List<ShotRow> rows)
            throws AuthException, IOException {
        if (rows.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            ShotRow r = rows.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(jq(r.id()))
                    .append(",\"session_id\":").append(jq(r.sessionId()))
                    .append(",\"tenant_id\":").append(jq(r.tenantId()))
                    .append(",\"workspace_id\":").append(jq(r.workspaceId()))
                    .append(",\"employee_id\":").append(jq(r.employeeId()))
                    .append(",\"device_id\":").append(jq(r.deviceId()))
                    .append(",\"at\":").append(jq(r.atIso()))
                    .append(",\"display_id\":").append(jq(r.displayId()))
                    .append(",\"mime_type\":").append(jq(r.mimeType()))
                    .append(",\"width_px\":").append(r.widthPx())
                    .append(",\"height_px\":").append(r.heightPx())
                    .append(",\"bytes\":").append(r.bytes())
                    .append(",\"sha256\":").append(jq(r.sha256()))
                    .append(",\"object_path\":").append(jq(r.objectPath()))
                    .append(",\"upload_state\":\"done\"}");
        }
        upsert("/rest/v1/screenshots?on_conflict=id", sb.append(']').toString(), accessToken);
    }

    public record ShotRow(String id, String sessionId, String tenantId, String workspaceId,
                          String employeeId, String deviceId, String atIso, String displayId,
                          String mimeType, int widthPx, int heightPx, long bytes,
                          String sha256, String objectPath) {}

    /**
     * Uploads one object to the private bucket (upsert: same path retries
     * safely). Path is relative to the bucket, e.g.
     * {@code <authUserUuid>/<sessionId>/<shotId>.jpg}.
     */
    public void uploadObject(String accessToken, String path, byte[] bytes, String mimeType)
            throws AuthException, IOException {
        HttpRequest req = HttpRequest.newBuilder(
                URI.create(baseUrl + "/storage/v1/object/evidence/" + path))
                .timeout(Duration.ofSeconds(120))
                .header("apikey", anonKey)
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", mimeType)
                .header("x-upsert", "true")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        send(req);
    }

    /** Authorized retrieval of one object (RLS applies server-side). */
    public byte[] downloadObject(String accessToken, String path)
            throws AuthException, IOException {
        HttpRequest req = HttpRequest.newBuilder(
                URI.create(baseUrl + "/storage/v1/object/authenticated/evidence/" + path))
                .timeout(Duration.ofSeconds(120))
                .header("apikey", anonKey)
                .header("Authorization", "Bearer " + accessToken)
                .GET().build();
        HttpResponse<byte[]> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (IOException e) {
            throw new NetworkException("network unavailable: " + describe(e), e);
        }
        int code = resp.statusCode();
        if (code >= 200 && code < 300) {
            return resp.body() == null ? new byte[0] : resp.body();
        }
        if (code == 401 || code == 403 || code == 404) {
            throw new AuthException("cannot retrieve object (HTTP " + code
                    + "): not uploaded yet, or not yours.", code);
        }
        throw new IOException("storage error (HTTP " + code + ")");
    }

    private static String n(Long v) {
        return v == null ? "null" : v.toString();
    }

    // ---- http ----

    private String get(String path, String accessToken) throws AuthException, IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("apikey", anonKey)
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .GET().build();
        return send(req);
    }

    private String post(String path, String body, String contentType, String accessToken)
            throws AuthException, IOException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("apikey", anonKey)
                .header("Content-Type", contentType)
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (accessToken != null) {
            b.header("Authorization", "Bearer " + accessToken);
        }
        // Token endpoints carry no user token; their 4xx are auth failures, not retryable I/O.
        return accessToken == null ? sendAuth(b.build()) : send(b.build());
    }

    private void upsert(String path, String body, String accessToken)
            throws AuthException, IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("apikey", anonKey)
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Prefer", "resolution=merge-duplicates,return=minimal")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        send(req);
    }

    private String send(HttpRequest req) throws AuthException, IOException {
        return send(req, false);
    }

    private String sendAuth(HttpRequest req) throws AuthException, IOException {
        return send(req, true);
    }

    private String send(HttpRequest req, boolean authEndpoint) throws AuthException, IOException {
        HttpResponse<String> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (IOException e) {
            throw new NetworkException("network unavailable: " + describe(e), e);
        }
        int code = resp.statusCode();
        if (code >= 200 && code < 300) {
            return resp.body() == null ? "" : resp.body();
        }
        if (code == 401 || code == 403
                || (authEndpoint && code == 400)) {
            throw new AuthException("request denied by the server (HTTP " + code + "): "
                    + shortBody(resp.body())
                    + ". Sign in again; another employee's data is never readable.", code);
        }
        throw new IOException("server error (HTTP " + code + "): " + shortBody(resp.body()));
    }

    private static String describe(IOException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static String shortBody(String b) {
        if (b == null) {
            return "";
        }
        String t = b.length() > 300 ? b.substring(0, 300) : b;
        return t.replaceAll("\\s+", " ");
    }

    static String jq(String v) {
        return com.keyring.util.JsonOut.quote(v);
    }

    private static String form(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
