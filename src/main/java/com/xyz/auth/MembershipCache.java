package com.xyz.auth;

import com.xyz.agent.SessionStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Cached workspace memberships, refreshed at login and at each upload.
 * Lets clock-in validate the workspace while offline; the server's RLS
 * remains authoritative at upload time.
 */
public final class MembershipCache {
    private final Path file;

    public MembershipCache(SessionStore store) {
        this.file = store.dir().resolve("membership.json");
    }

    public synchronized void save(String userId, List<Membership> memberships) throws IOException {
        StringBuilder sb = new StringBuilder("{\"userId\":" + q(userId) + ",\"fetchedAt\":"
                + System.currentTimeMillis() + ",\"memberships\":[");
        for (int i = 0; i < memberships.size(); i++) {
            Membership m = memberships.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"employeeId\":").append(q(m.employeeId()))
                    .append(",\"tenantId\":").append(q(m.tenantId()))
                    .append(",\"workspaceId\":").append(q(m.workspaceId()))
                    .append(",\"workspaceCode\":").append(q(m.workspaceCode()))
                    .append(",\"workspaceName\":").append(q(m.workspaceName()))
                    .append(",\"email\":").append(q(m.email())).append('}');
        }
        Files.writeString(file, sb.append("]}").toString(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(file, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort.
        }
    }

    public synchronized List<Membership> load(String userId) {
        try {
            if (!Files.isRegularFile(file)) {
                return List.of();
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (!json.contains(q(userId))) {
                return List.of(); // Another user's cache; never mix identities.
            }
            List<Membership> out = new ArrayList<>();
            String marker = "\"memberships\":[";
            int arr = json.indexOf(marker);
            if (arr < 0) {
                return out;
            }
            String inner = json.substring(arr + marker.length(), json.lastIndexOf(']'));
            int depth = 0, start = -1;
            for (int j = 0; j < inner.length(); j++) {
                char c = inner.charAt(j);
                if (c == '{') {
                    if (depth == 0) {
                        start = j;
                    }
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        String o = inner.substring(start, j + 1);
                        out.add(new Membership(raw(o, "employeeId"), raw(o, "tenantId"),
                                raw(o, "workspaceId"), raw(o, "workspaceCode"),
                                raw(o, "workspaceName"), raw(o, "email")));
                        start = -1;
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    public synchronized void clear() throws IOException {
        Files.deleteIfExists(file);
    }

    private static String q(String v) {
        return v == null ? "null"
                : "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String raw(String json, String key) {
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) {
            return null;
        }
        int s = i + k.length();
        while (s < json.length() && Character.isWhitespace(json.charAt(s))) {
            s++;
        }
        if (s < json.length() && json.charAt(s) == '"') {
            int e = json.indexOf('"', s + 1);
            return e < 0 ? null : json.substring(s + 1, e);
        }
        return null;
    }
}
