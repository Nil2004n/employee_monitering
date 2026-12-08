package com.keyring.sync;

import com.keyring.agent.AgentException;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.ConfigException;
import com.keyring.auth.Membership;
import com.keyring.auth.MembershipCache;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.EvidenceStore;
import com.keyring.secure.DataProtector;
import com.keyring.secure.OsKeyVault;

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
    private final DataProtector protector;

    private AppContext(SessionStore store, SupabaseConfig config, DataProtector protector)
            throws IOException {
        this.store = store;
        this.config = config;
        this.protector = protector;
        this.auth = new AuthStore(store, config != null && config.persistTokens(), protector);
        this.outbox = new Outbox(store);
        this.memberships = new MembershipCache(store);
        this.uploader = new Uploader(store, outbox, auth);
        this.uploader.useEvidence(new EvidenceStore(store.dir(), protector));
        this.uploader.onMemberships((user, fresh) -> memberships.save(user, fresh));
        this.agent = new AgentService(store, this::checkWorkspace, this::snapshotClosed);
    }

    /** Production wiring: the OS key store protects credentials and evidence. */
    public static AppContext open() throws IOException, ConfigException {
        SupabaseConfig config = SupabaseConfig.loadIfPresent();
        SessionStore store = new SessionStore();
        return new AppContext(store, config,
                new DataProtector(OsKeyVault.forCurrentOs(store.dir()), store.dir()));
    }

    /** Explicit store/config without encryption: tests and embedding callers. */
    public static AppContext open(SessionStore store, SupabaseConfig config) throws IOException {
        return new AppContext(store, config, null);
    }

    /** Explicit store/config with the given protection. */
    public static AppContext open(SessionStore store, SupabaseConfig config,
                                  DataProtector protector) throws IOException {
        return new AppContext(store, config, protector);
    }

    /** Test seam: explicit store/config in one package-visible step. */
    static AppContext openForTest(SessionStore store, SupabaseConfig config) throws IOException {
        return new AppContext(store, config, null);
    }

    /** Encrypts records left by an earlier version. Safe to repeat. */
    public String migrateStorage() throws IOException {
        if (protector == null) {
            return "encryption is not configured";
        }
        try (UploadLock lock = UploadLock.acquire(store)) {
            auth.current(); // migrates a plaintext sign-in file
            int files = evidence().encryptExisting();
            return files == 0 ? "no unencrypted evidence found"
                    : "encrypted " + files + " existing evidence files";
        }
    }


    private com.keyring.analysis.MonitoringSettings monitoring;

    /** The employee's choice about log monitoring (off until explicitly enabled). */
    public synchronized com.keyring.analysis.MonitoringSettings monitoring() {
        if (monitoring == null) {
            monitoring = new com.keyring.analysis.MonitoringSettings(store.dir());
        }
        return monitoring;
    }

    private com.keyring.activity.ActivitySettings activity;
    private com.keyring.activity.ActivitySettings apps;
    private com.keyring.activity.ActivitySettings domains;
    private com.keyring.activity.ActivitySettings screenshots;
    private com.keyring.activity.ActivitySettings live;
    private com.keyring.activity.ActivitySettings liveEvidence;
    private com.keyring.activity.ActivitySettings liveShots;
    private com.keyring.activity.DomainTracker domainTracker;

    /** The employee's choice about idle-time and input-recency monitoring (off until explicitly enabled). */
    public synchronized com.keyring.activity.ActivitySettings activity() {
        if (activity == null) {
            activity = com.keyring.activity.ActivitySettings.idle(store.dir());
        }
        return activity;
    }

    /** The employee's separate choice about foreground-application usage (off until explicitly enabled). */
    public synchronized com.keyring.activity.ActivitySettings apps() {
        if (apps == null) {
            apps = com.keyring.activity.ActivitySettings.apps(store.dir(),
                    config == null ? "allowlist" : config.appNames(),
                    config == null ? java.util.Set.of() : config.activityApps());
        }
        return apps;
    }

    /** The employee's separate choice about browser domains (off until explicitly enabled). */
    public synchronized com.keyring.activity.ActivitySettings domains() {
        if (domains == null) {
            domains = com.keyring.activity.ActivitySettings.domains(store.dir(),
                    config == null ? "allowlist" : config.domainNames(),
                    config == null ? java.util.Set.of() : config.activityDomains());
        }
        return domains;
    }

    /** Separate choice: send enabled evidence in one-minute batches while the session runs. */
    public synchronized com.keyring.activity.ActivitySettings liveEvidence() {
        if (liveEvidence == null) {
            liveEvidence = com.keyring.activity.ActivitySettings.liveEvidence(store.dir());
        }
        return liveEvidence;
    }

    /** Separate choice: also send screenshots while the session runs. */
    public synchronized com.keyring.activity.ActivitySettings liveScreenshots() {
        if (liveShots == null) {
            liveShots = com.keyring.activity.ActivitySettings.liveScreenshots(store.dir());
        }
        return liveShots;
    }

    /** The employee's separate choice about live updates of session events (off until explicitly enabled). */
    public synchronized com.keyring.activity.ActivitySettings live() {
        if (live == null) {
            live = com.keyring.activity.ActivitySettings.live(store.dir());
        }
        return live;
    }

    /** The employee's separate choice about screenshots (off until explicitly enabled). */
    public synchronized com.keyring.activity.ActivitySettings screenshots() {
        boolean auto;
        try {
            auto = new com.keyring.collect.DisplayTarget(store, config == null ? -1 : config.displayIndex()).isAuto();
        } catch (java.io.IOException e) {
            auto = false;
        }
        com.keyring.activity.ActivitySettings wanted = com.keyring.activity.ActivitySettings.screenshots(store.dir(),
                config == null ? 300 : config.shotSec(), config == null ? 0 : config.blurPx(), auto);
        if (screenshots == null || !screenshots.version().equals(wanted.version())) {
            screenshots = wanted;   // the display mode is part of what was consented to; it can change at runtime
        }
        return screenshots;
    }

    /** Latest browser-extension report (memory only). */
    public synchronized com.keyring.activity.DomainTracker domainTracker() {
        if (domainTracker == null) {
            domainTracker = new com.keyring.activity.DomainTracker(() -> System.nanoTime() / 1_000_000L);
        }
        return domainTracker;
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

    private volatile java.util.function.Consumer<Session> closeListener = s -> { };

    /** Runs synchronously when a session closes, before the pending upload record exists. */
    public void onSessionClosed(java.util.function.Consumer<Session> listener) {
        this.closeListener = listener;
    }

    private void snapshotClosed(Session done) throws IOException {
        try {
            closeListener.accept(done); // analysis finalizes first; its failure never blocks clock-out
        } catch (RuntimeException ignored) {
            // Best effort by design.
        }
        Recovery.clear(store.dir());
        outbox.ensureSnapshot(done, bindingFor(done, auth.cached()));
    }

    /** Resolves the server binding for a session, or unbound when unverifiable. */
    public Outbox.Binding bindingFor(Session session) {
        return bindingFor(session, auth.current());
    }

    private Outbox.Binding bindingFor(Session session, AuthState login) {
        if (login == null) {
            return Outbox.Binding.unbound();
        }
        for (Membership m : memberships.load(login.userId())) {
            if (m.workspaceCode().equals(session.workspaceCode())
                    && m.employeeId().equals(session.employeeId())) {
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
        // Cached sign-in only: the collector must never wait on a key store.
        // The agent loads a stored sign-in on its own threads.
        AuthState login = auth.cached();
        if (login != null && offlineExpiry(login.userId()) != null) {
            return Outbox.Binding.unbound();
        }
        return bindingFor(session, login);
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
        } catch (com.keyring.auth.AuthException e) {
            throw new IOException(e.getMessage(), e);
        }
        memberships.save(login.userId(), fresh);
        return fresh;
    }

    public SessionStore store() { return store; }
    public DataProtector protector() { return protector; }
    public AuthStore auth() { return auth; }
    public Outbox outbox() { return outbox; }
    public Uploader uploader() { return uploader; }
    public EvidenceStore evidence() { return uploader.evidence(); }
    public MembershipCache memberships() { return memberships; }
    public AgentService agent() { return agent; }
    public SupabaseConfig config() { return config; }
}
