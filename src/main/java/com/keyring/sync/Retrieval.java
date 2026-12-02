package com.keyring.sync;

import com.keyring.agent.AgentException;
import com.keyring.agent.Session;
import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.ConfigException;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.RobotScreenshots;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/** Authorized, checksum-verified retrieval of one uploaded screenshot. */
public final class Retrieval {
    private Retrieval() {}

    public static String fetch(AppContext ctx, String shotId, String out)
            throws AgentException, ConfigException, AuthException, IOException {
        SupabaseConfig config = ctx.config();
        if (config == null) {
            throw new ConfigException("no keyring.properties (see keyring login).");
        }
        AuthState login = ctx.auth().current();
        if (login == null) {
            throw new ConfigException("not signed in. Run keyring login first.");
        }
        EvidenceStore.IndexEntry entry = ctx.evidence().findShot(shotId);
        if (entry == null) {
            throw new AgentException("unknown shot " + shotId + " (not captured on this machine).");
        }
        Session session = findSession(ctx, entry.sessionId());
        if (session == null || !ctx.bindingFor(session).bound()) {
            throw new AgentException("shot's session is not attributable to you.");
        }
        byte[] bytes = new SupabaseClient(config)
                .downloadObject(login.accessToken(), entry.objectPath());
        if (!RobotScreenshots.sha256Hex(bytes).equals(entry.sha256())) {
            throw new IOException("checksum mismatch (transfer corrupt).");
        }
        Path dest = out == null
                ? ctx.store().dir().resolve("retrieved-" + shotId + ".jpg") : Path.of(out);
        Files.write(dest, bytes);
        try {
            Files.setPosixFilePermissions(dest, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort.
        }
        return "retrieved " + shotId + " (" + bytes.length + " bytes, sha256 verified) -> " + dest;
    }

    private static Session findSession(AppContext ctx, String sessionId) throws IOException {
        Session current = ctx.agent().status();
        if (sessionId.equals(current.sessionId())) {
            return current;
        }
        for (Outbox.Pending p : ctx.outbox().pending()) {
            if (sessionId.equals(p.session().sessionId())) {
                return p.session();
            }
        }
        return null;
    }
}
