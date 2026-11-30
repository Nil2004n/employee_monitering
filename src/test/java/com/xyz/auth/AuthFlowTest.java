package com.xyz.auth;

import com.xyz.testkit.FakeSupabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** MOCKED: proves the login client behavior, not the real Supabase/GitHub flow. */
class AuthFlowTest {

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static SupabaseConfig configFor(String baseUrl, int port, Path dir) throws Exception {
        Path p = dir.resolve("xyz.properties");
        Files.writeString(p, "supabase.url=" + baseUrl + "\n"
                + "supabase.anon.key=test-anon\n"
                + "auth.provider=github\n"
                + "auth.redirect-port=" + port + "\n");
        return SupabaseConfig.fromFile(p);
    }

    private static void hitCallback(int port, String params) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/callback" + params))
                .GET().build();
        HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String queryParam(String url, String key) {
        String q = URI.create(url).getRawQuery();
        for (String part : q.split("&")) {
            int i = part.indexOf('=');
            if (i > 0 && part.substring(0, i).equals(key)) {
                return part.substring(i + 1);
            }
        }
        return null;
    }

    @Test
    void successExchangesCode(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            AtomicReference<String> opened = new AtomicReference<>();
            AuthState state = BrowserLogin.login(config, client, url -> {
                opened.set(url);
                try {
                    hitCallback(port, "?code=authcode-1&state=" + queryParam(url, "state"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, Duration.ofSeconds(10));
            assertNotNull(opened.get());
            assertTrue(opened.get().contains("/auth/v1/authorize?provider=github"));
            assertTrue(opened.get().contains("code_challenge="));
            assertTrue(opened.get().contains("code_challenge_method=s256"));
            assertEquals("user-1", state.userId());
            assertEquals("tester@example.com", state.email());
            assertFalse(state.isExpired());
        }
    }

    @Test
    void accessDeniedIsCancellation(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            AuthException e = assertThrows(AuthException.class, () -> BrowserLogin.login(
                    config, client,
                    url -> {
                        try {
                            hitCallback(port, "?error=access_denied&error_description=user+said+no");
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, Duration.ofSeconds(10)));
            assertTrue(e.getMessage().contains("access_denied"));
        }
    }

    @Test
    void stateMismatchIsRejected(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            AuthException e = assertThrows(AuthException.class, () -> BrowserLogin.login(
                    config, client,
                    url -> {
                        try {
                            hitCallback(port, "?code=authcode-1&state=tampered");
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, Duration.ofSeconds(10)));
            assertTrue(e.getMessage().contains("state"));
        }
    }

    @Test
    void exchangeFailureSurfaces(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            fake.tokenExchangeFails = true;
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            assertThrows(AuthException.class, () -> BrowserLogin.login(config, client,
                    url -> {
                        try {
                            hitCallback(port,
                                    "?code=bad&state=" + queryParam(url, "state"));
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, Duration.ofSeconds(10)));
        }
    }

    @Test
    void disabledProviderFailsBeforeBrowser(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            fake.githubEnabled = false;
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            AuthException e = assertThrows(AuthException.class, () -> BrowserLogin.login(
                    config, client, url -> fail("browser must not open"), Duration.ofSeconds(5)));
            assertTrue(e.getMessage().contains("not enabled"));
        }
    }

    @Test
    void timeoutWhenUserNeverReturns(@TempDir Path dir) throws Exception {
        try (FakeSupabase fake = new FakeSupabase()) {
            int port = freePort();
            SupabaseConfig config = configFor(fake.baseUrl(), port, dir);
            SupabaseClient client = new SupabaseClient(
                    fake.baseUrl(), "test-anon", HttpClient.newHttpClient());
            AuthException e = assertThrows(AuthException.class, () -> BrowserLogin.login(
                    config, client, url -> { /* user never completes */ },
                    Duration.ofMillis(400)));
            assertTrue(e.getMessage().contains("timed out"));
        }
    }
}
