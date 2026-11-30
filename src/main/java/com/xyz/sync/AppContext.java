package com.xyz.sync;

import com.xyz.agent.AgentException;
import com.xyz.agent.AgentService;
import com.xyz.agent.Session;
import com.xyz.agent.SessionStore;
import com.xyz.auth.AuthState;
import com.xyz.auth.AuthStore;
import com.xyz.auth.ConfigException;
import com.xyz.auth.Membership;
import com.xyz.auth.MembershipCache;
import com.xyz.auth.SupabaseClient;
import com.xyz.auth.SupabaseConfig;
import com.xyz.collect.EvidenceStore;

import java.io.IOException;
import java.util.List;

/**
 * One wiring for both frontends: store, auth, outbox, uploader, agent.
 * The CLI builds one per invocation; the UI holds one for its lifetime.
 * Both re-read the store on every operation, so they always see each other.
 */
public final class AppContext {
    private final SessionStore store;
    private final AuthStore auth;
    private final Outbox outbox;
    private final Uploader uploader;
    private final MembershipCache memberships;
    private final AgentService agent;
    private final SupabaseConfig config;

    private AppContext(SessionStore store, SupabaseConfig config) throws IOException {
        this.store = store;
        this.config = config;
        this.auth = new AuthStore(store, config != null && config.persistTokens());
        this.outbox = new Outbox(store);
        this.uploader = new Uploader(store, outbox, auth);
        this.memberships = new MembershipCache(store);
        this.agent = new AgentService(store, this::checkWorkspace, this::snapshotClosed);
    }

    public static AppContext open() throws IOException, ConfigException {
        SupabaseConfig config = SupabaseConfig.loadIfPresent();
        return new AppContext(new SessionStore(), config);
    }

    /** Explicit store/config: used by the agent's tests and embedding callers. */
    public static AppContext open(SessionStore store, SupabaseConfig config) throws IOException {
        return new AppContext(store, config);
    }

    /** Test seam: explicit store/config in one package-visible step. */
    static AppContext openForTest(SessionStore store, SupabaseConfig config) throws IOException {
        return new AppContext(store, config);
    }

    private void checkWorkspace(String workspaceCode) throws AgentException {
        AuthState login = auth.current();
        if (login == null) {
            return; // Logged out: local-only session, never uploaded.
        }
        for (Membership m : memberships.load(login.userId())) {
            if (m.workspaceCode().equals(workspaceCode)) {
                return;
            }
        }
        throw new AgentException("workspace '" + workspaceCode + "' is not in your "
                + "provisioned memberships (cached). Sign in and verify access; "
                + "the editable field alone never authorizes upload.");
    }

    private void snapshotClosed(Session done) {
        try {
            outbox.ensureSnapshot(done, bindingFor(done));
        } catch (IOException ignored) {
            // Local closure already persisted; a later upload regenerates it.
        }
        Recovery.clear(store.dir());
    }

    /** Resolves the server binding for a session, or unbound when unverifiable. */
    public Outbox.Binding bindingFor(Session session) {
        AuthState login = auth.current();
        if (login == null) {
            return Outbox.Binding.unbound();
        }
        for (Membership m : memberships.load(login.userId())) {
            if (m.workspaceCode().equals(session.workspaceCode())) {
                return new Outbox.Binding(true, m.tenantId(), m.workspaceId(),
                        m.employeeId(), null);
            }
        }
        return Outbox.Binding.unbound();
    }

    /** Employee id to stamp at clock-in, or null for local-only sessions. */
    public String employeeFor(String workspaceCode) {
        AuthState login = auth.current();
        if (login == null) {
            return null;
        }
        for (Membership m : memberships.load(login.userId())) {
            if (m.workspaceCode().equals(workspaceCode)) {
                return m.employeeId();
            }
        }
        return null;
    }

    /** Refreshes memberships from the server (network). */
    public List<Membership> refreshMemberships(SupabaseClient client, AuthState login)
            throws IOException {
        List<Membership> fresh;
        try {
            fresh = client.listMemberships(login.accessToken(), login.userId());
        } catch (com.xyz.auth.AuthException e) {
            throw new IOException(e.getMessage(), e);
        }
        memberships.save(login.userId(), fresh);
        return fresh;
    }

    public SessionStore store() { return store; }
    public AuthStore auth() { return auth; }
    public Outbox outbox() { return outbox; }
    public Uploader uploader() { return uploader; }
    public EvidenceStore evidence() { return uploader.evidence(); }
    public MembershipCache memberships() { return memberships; }
    public AgentService agent() { return agent; }
    public SupabaseConfig config() { return config; }
}
