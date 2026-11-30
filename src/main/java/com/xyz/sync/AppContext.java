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
        this.memberships = new MembershipCache(store);
        this.uploader = new Uploader(store, outbox, auth);
        this.uploader.onMemberships((user, fresh) -> memberships.save(user, fresh));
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
        String expired = offlineExpiry(login.userId());
        if (expired != null) {
            throw new AgentException(expired);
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

    /**
     * Null while the cached membership may still authorize new work offline,
     * otherwise why it may not. A clock moved far backwards also expires it.
     */
    public String offlineExpiry(String userId) {
        int days = config == null ? 7 : config.offlineMaxDays();
        Long fetched = memberships.fetchedAt(userId);
        if (fetched == null) {
            return null; // nothing cached: the membership checks refuse on their own
        }
        long age = System.currentTimeMillis() - fetched;
        long day = 24L * 3600 * 1000;
        if (age <= days * day && age >= -day) {
            return null;
        }
        return "cached authorization expired (last confirmed "
                + java.time.Instant.ofEpochMilli(fetched) + ", valid " + days
                + " days offline). Connect and sign in again.";
    }

    /** Binding for starting or continuing collection: expiry applies here only. */
    public Outbox.Binding collectionBinding(Session session) {
        AuthState login = auth.current();
        if (login != null && offlineExpiry(login.userId()) != null) {
            return Outbox.Binding.unbound();
        }
        return bindingFor(session);
    }

    /** Re-creates the pending record of the current closed session if it is missing. */
    public void ensureCurrentSnapshot() throws IOException {
        Session s = agent.status();
        if (s.clockOutEpochMilli() != null) {
            outbox.ensureSnapshot(s, bindingFor(s));
        }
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
