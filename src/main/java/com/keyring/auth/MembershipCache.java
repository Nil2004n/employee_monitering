package com.keyring.auth;

import com.keyring.agent.SessionStore;
import com.keyring.util.JsonIn;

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
        com.keyring.util.Durable.write(file, sb.append("]}").toString());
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
            JsonIn r = JsonIn.parse(Files.readString(file, StandardCharsets.UTF_8));
            if (userId == null || !userId.equals(r.str("userId"))
                    || !(r.get("memberships") instanceof List<?> list)) {
                return List.of(); // Another user's cache; never mix identities.
            }
            List<Membership> out = new ArrayList<>();
            for (Object item : list) {
                JsonIn m = JsonIn.of(item);
                out.add(new Membership(m.str("employeeId"), m.str("tenantId"),
                        m.str("workspaceId"), m.str("workspaceCode"),
                        m.str("workspaceName"), m.str("email")));
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** When the server last confirmed these memberships, or null. */
    public synchronized Long fetchedAt(String userId) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            JsonIn r = JsonIn.parse(Files.readString(file, StandardCharsets.UTF_8));
            return userId != null && userId.equals(r.str("userId"))
                    ? r.optLong("fetchedAt") : null;
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void clear() throws IOException {
        Files.deleteIfExists(file);
    }

    private static String q(String v) {
        return com.keyring.util.JsonOut.quote(v);
    }
}
