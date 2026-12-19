package com.keyring.tasks;

import com.keyring.auth.AuthException;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@link TaskBoard.Remote} over the project's database functions, called as the signed-in user (the database does all the access checks). */
public final class SupabaseTaskRemote implements TaskBoard.Remote {
    private final SupabaseConfig config;
    private final AuthStore auth;

    public SupabaseTaskRemote(SupabaseConfig config, AuthStore auth) {
        this.config = config;
        this.auth = auth;
    }

    @Override
    public List<Map<String, Object>> list(String workspaceId, String employeeId) throws IOException {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_workspace", workspaceId);
        args.put("p_assignee", employeeId);
        args.put("p_limit", 100);
        Object rows = call("task_list", args);
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows instanceof List<?> list) {
            for (Object r : list) {
                if (r instanceof Map<?, ?> m) {
                    @SuppressWarnings("unchecked") Map<String, Object> row = (Map<String, Object>) m;
                    out.add(row);
                }
            }
        }
        return out;
    }

    @Override
    public Map<String, Object> detail(String taskId) throws IOException {
        return asMap(call("task_detail", Map.of("p_task", taskId)));
    }

    @Override
    public Map<String, Object> time(String taskId) throws IOException {
        return asMap(call("task_time_summary", Map.of("p_task", taskId)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) throws IOException {
        if (o instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IOException("the server answered with something other than a task");
    }

    private Object call(String function, Map<String, Object> args) throws IOException {
        AuthState login = auth.current();
        if (login == null) {
            throw new IOException("not signed in: sign in first (keyring login)");
        }
        SupabaseClient client = new SupabaseClient(config);
        try {
            if (login.isExpired()) {
                login = refresh(client, login);
            }
            try {
                return client.rpc(login.accessToken(), function, args);
            } catch (AuthException e) {
                if (e.httpStatus() != 401 || login.refreshToken() == null) {
                    throw e;
                }
                login = refresh(client, login); // a token rejected early (clock skew, rotation)
                return client.rpc(login.accessToken(), function, args);
            }
        } catch (AuthException e) {
            if (e.httpStatus() == 401) {
                auth.markSignInNeeded();
                throw new IOException("the sign-in was rejected: sign in again (keyring login)", e);
            }
            throw new IOException(describe(e), e);
        }
    }

    private AuthState refresh(SupabaseClient client, AuthState login) throws IOException, AuthException {
        if (login.refreshToken() == null) {
            auth.markSignInNeeded();
            throw new IOException("the sign-in expired: sign in again (keyring login)");
        }
        AuthState fresh = client.refresh(login.refreshToken());
        if (!auth.saveRefreshed(login, fresh)) {
            throw new IOException("signed out or in again meanwhile: try again");
        }
        return fresh;
    }

    private static String describe(AuthException e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? "the server refused the request" : m;
    }
}
