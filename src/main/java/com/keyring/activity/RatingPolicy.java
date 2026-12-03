package com.keyring.activity;

import com.keyring.auth.Json;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A versioned category policy: which applications and domains count as productive, neutral or unproductive,
 * with workspace defaults and role overrides. Anything not listed is UNCATEGORIZED. There is no built-in list.
 *
 * <p>In Phase 2B a policy exists only as a synthetic local file ({@code policy.json} in the profile) used to
 * exercise the contract. Nothing here lets an employee publish a rule to a workspace, and a policy is never
 * uploaded; only its version and source name travel with a result. Managers will own real policies in Phase 3.
 */
public final class RatingPolicy {
    public enum Category { PRODUCTIVE, NEUTRAL, UNPRODUCTIVE }

    private static final Pattern APP = Pattern.compile("[a-z0-9._-]{1,64}");
    private static final Pattern DOMAIN = Pattern.compile("(?=.{3,253}$)([a-z0-9][a-z0-9-]{0,61}\\.)+[a-z][a-z0-9-]{0,61}");

    /** The only supported policy source in Phase 2B. Neither source nor version proves who issued a policy. */
    public static final java.util.Set<String> SOURCES = java.util.Set.of("synthetic-local");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,59}");

    private final String version;
    private final String source;
    private final String workspace;
    private final Map<String, Category> apps;
    private final Map<String, Category> domains;
    private final Map<String, Map<String, Category>[]> roles;

    @SuppressWarnings("unchecked")
    private RatingPolicy(String version, String source, String workspace, Map<String, Category> apps,
                         Map<String, Category> domains, Map<String, Map<String, Category>[]> roles) {
        this.version = version;
        this.source = source;
        this.workspace = workspace;
        this.apps = apps;
        this.domains = domains;
        this.roles = roles;
    }

    public String version() {
        return version;
    }

    public String source() {
        return source;
    }

    /** True when this policy is meant for the given workspace code ("*" matches any). */
    public boolean appliesTo(String workspaceCode) {
        return "*".equals(workspace) || workspace.equals(workspaceCode);
    }

    /** The category of an application for a role, or null (uncategorized). Role overrides beat defaults. */
    public Category app(String id, String role) {
        Map<String, Category>[] r = roles.get(role);
        if (r != null && r[0].containsKey(id)) {
            return r[0].get(id);
        }
        return apps.get(id);
    }

    /** The category of a domain for a role, or null (uncategorized). */
    public Category domain(String domain, String role) {
        Map<String, Category>[] r = roles.get(role);
        if (r != null && r[1].containsKey(domain)) {
            return r[1].get(domain);
        }
        return domains.get(domain);
    }

    @SuppressWarnings("unchecked")
    public static RatingPolicy parse(String json) throws IOException {
        try {
            Map<String, Object> o = Json.obj(Json.parse(json), "policy");
            String version = str(o, "policyVersion", 60);
            if (!VERSION.matcher(version).matches()) {
                throw new IOException("policyVersion must match [A-Za-z0-9][A-Za-z0-9._-]{0,59}");
            }
            String source = str(o, "source", 40);
            if (!SOURCES.contains(source)) {
                throw new IOException("source must be one of " + SOURCES + " (manager-issued sources do not exist yet)");
            }
            String workspace = o.get("workspace") == null ? "*" : str(o, "workspace", 60);
            Map<String, Object> d = o.get("defaults") == null ? Map.of() : Json.obj(o.get("defaults"), "defaults");
            Map<String, Category> apps = rules(d.get("apps"), APP, "apps");
            Map<String, Category> domains = rules(d.get("domains"), DOMAIN, "domains");
            Map<String, Map<String, Category>[]> roles = new LinkedHashMap<>();
            if (o.get("roles") != null) {
                Map<String, Object> rr = Json.obj(o.get("roles"), "roles");
                if (rr.size() > 20) {
                    throw new IOException("too many roles");
                }
                for (Map.Entry<String, Object> e : rr.entrySet()) {
                    Map<String, Object> ro = Json.obj(e.getValue(), "role");
                    roles.put(e.getKey(), new Map[] {rules(ro.get("apps"), APP, "role apps"),
                            rules(ro.get("domains"), DOMAIN, "role domains")});
                }
            }
            return new RatingPolicy(version, source, workspace, apps, domains, roles);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("policy is not valid: " + e.getMessage());
        }
    }

    private static String str(Map<String, Object> o, String key, int max) throws IOException {
        Object v = o.get(key);
        if (!(v instanceof String s) || s.isBlank() || s.length() > max) {
            throw new IOException(key + " is required (text up to " + max + " characters)");
        }
        return s;
    }

    private static Map<String, Category> rules(Object raw, Pattern key, String what) throws Exception {
        Map<String, Category> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        Map<String, Object> m = Json.obj(raw, what);
        if (m.size() > 500) {
            throw new IOException("too many " + what + " rules");
        }
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!key.matcher(e.getKey()).matches()) {
                throw new IOException("invalid " + what + " rule name");
            }
            try {
                out.put(e.getKey(), Category.valueOf(String.valueOf(e.getValue()).toUpperCase()));
            } catch (IllegalArgumentException bad) {
                throw new IOException("category must be productive, neutral or unproductive");
            }
        }
        return out;
    }
}
