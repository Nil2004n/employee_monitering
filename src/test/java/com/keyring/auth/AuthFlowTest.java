package com.keyring.auth;

import com.keyring.testkit.FakeSupabase;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED: proves the sign-in client behaviour, not the real Supabase server. */
class AuthFlowTest {

    private static SupabaseClient client(FakeSupabase fake) {
        return new SupabaseClient(fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
    }

    @Test
    void passwordSignInSendsJsonAndReturnsTheIdentity() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            // Quotes and backslashes must survive the request encoding.
            AuthState state = client(fake).signInWithPassword("tester@example.com",
                    fake.password.toCharArray());
            assertEquals("user-1", state.userId());
            assertEquals("tester@example.com", state.email());
            assertFalse(state.isExpired());
            assertNotNull(state.refreshToken());
        }
    }

    @Test
    void wrongPasswordOrEmailIsExplainedWithoutEchoingSecrets() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            for (String[] bad : new String[][] {{"tester@example.com", "wrong-secret"},
                    {"nobody@example.com", "pa\"ss \\ word"}}) {
                AuthException e = assertThrows(AuthException.class, () ->
                        client(fake).signInWithPassword(bad[0], bad[1].toCharArray()));
                assertEquals("email or password is incorrect.", e.getMessage());
                assertEquals(400, e.httpStatus());
                assertFalse(e.getMessage().contains(bad[1]));
            }
        }
    }

    @Test
    void refreshFailureIsAnAuthErrorNotARetry() throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            fake.tokenExchangeFails = true;
            assertThrows(AuthException.class, () -> client(fake).refresh("old-refresh-token"));
        }
    }
}
