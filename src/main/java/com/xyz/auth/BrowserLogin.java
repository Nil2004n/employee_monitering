package com.xyz.auth;

import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Browser-based OAuth sign-in with PKCE for a desktop app.
 *
 * <p>Flow: loopback listener (127.0.0.1 only) → system browser opens
 * {@code /auth/v1/authorize} → provider → Supabase → redirect back to the
 * loopback {@code /callback?code=...} → code exchanged for tokens with the
 * PKCE verifier (never leaves this machine).
 *
 * <p>Validation: an {@code error} callback (denied/disabled provider)
 * fails fast; a wrong/absent {@code state} is rejected when Supabase echoes
 * it; in all cases the local server binds loopback-only, serves one request,
 * and shuts down on success, failure, or timeout.
 */
public final class BrowserLogin {
    /** Opens the system browser. Injectable for tests. */
    public interface BrowserOpener {
        void open(String url) throws IOException;
    }

    private BrowserLogin() {}

    public static BrowserOpener desktopOpener() {
        return url -> {
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                throw new IOException("no system browser available; open this URL manually:\n" + url);
            }
            try {
                Desktop.getDesktop().browse(URI.create(url));
            } catch (Exception e) {
                throw new IOException("cannot open browser; open this URL manually:\n" + url, e);
            }
        };
    }

    /** Result callback parameters from the loopback hit. */
    public record Callback(String code, String state, String error, String errorDescription) {}

    public static AuthState login(SupabaseConfig config, SupabaseClient client,
                                 BrowserOpener opener, Duration timeout)
            throws AuthException, IOException {
        String providerCheck = checkProvider(config, client);
        if (providerCheck != null) {
            throw new AuthException(providerCheck);
        }
        Pkce pkce = Pkce.generate();
        BlockingQueue<Callback> box = new ArrayBlockingQueue<>(1);
        HttpServer server;
        try {
            server = HttpServer.create(
                    new InetSocketAddress("127.0.0.1", config.redirectPort()), 1);
        } catch (BindException e) {
            throw new AuthException("cannot listen on 127.0.0.1:" + config.redirectPort()
                    + " (in use?). Close the other login attempt and retry.", e);
        }
        server.createContext("/callback", exchange -> {
            try {
                Callback cb = parseQuery(exchange.getRequestURI().getRawQuery());
                box.offer(cb);
                byte[] page = page(cb.error() == null);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(page);
                }
            } catch (IOException ignored) {
                // Best effort on the one-shot response.
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            String authorize = config.url() + "/auth/v1/authorize?provider=" + config.provider()
                    + "&redirect_to=" + encode(config.redirectUri())
                    + "&code_challenge=" + pkce.challenge()
                    + "&code_challenge_method=s256"
                    + "&state=" + pkce.state();
            try {
                opener.open(authorize);
            } catch (IOException e) {
                throw new AuthException("cannot open the browser: " + e.getMessage()
                        + "\nOpen this URL manually to sign in:\n" + authorize);
            }
            Callback cb;
            try {
                cb = box.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AuthException("sign-in interrupted.", e);
            }
            if (cb == null) {
                throw new AuthException("sign-in timed out after " + timeout.toMinutes()
                        + " minutes. Retry xyz login and complete the browser step.");
            }
            if (cb.error() != null) {
                throw new AuthException("sign-in was not completed (" + cb.error()
                        + (cb.errorDescription() == null ? "" : ": " + cb.errorDescription())
                        + "). If the provider is disabled, enable it in Supabase Auth settings.");
            }
            if (cb.code() == null || cb.code().isEmpty()) {
                throw new AuthException("sign-in callback carried no code. Retry xyz login.");
            }
            if (cb.state() != null && !cb.state().equals(pkce.state())) {
                throw new AuthException("sign-in callback state mismatch; refusing to continue.");
            }
            return client.exchangePkce(cb.code(), pkce.verifier(), config.redirectUri());
        } finally {
            server.stop(0);
        }
    }

    /** Returns null when the provider looks enabled, else a human-readable error. */
    static String checkProvider(SupabaseConfig config, SupabaseClient client) {
        try {
            Map<String, Object> settings = client.authSettings();
            Object external = settings.get("external_" + config.provider());
            if (external == null) {
                external = settings.get(config.provider());
            }
            if (!Boolean.TRUE.equals(external)) {
                return "provider '" + config.provider() + "' is not enabled on this Supabase project. "
                        + "Enable it under Authentication > Providers, then retry xyz login. "
                        + "Email sign-in stays pending for this milestone.";
            }
            return null;
        } catch (Exception e) {
            // Non-fatal: the callback itself will surface a clear error.
            return null;
        }
    }

    static Callback parseQuery(String raw) {
        String code = null, state = null, error = null, desc = null;
        if (raw != null) {
            for (String part : raw.split("&")) {
                int i = part.indexOf('=');
                String k = i < 0 ? part : part.substring(0, i);
                String v = i < 0 ? "" : decode(part.substring(i + 1));
                switch (k) {
                    case "code" -> code = v;
                    case "state" -> state = v;
                    case "error" -> error = v;
                    case "error_description" -> desc = v;
                    default -> { }
                }
            }
        }
        return new Callback(code, state, error, desc);
    }

    private static byte[] page(boolean ok) {
        String text = ok
                ? "Signed in — return to the xyz app."
                : "Sign-in failed — return to the xyz app for details.";
        return ("<html><body><p>" + text + "</p></body></html>")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String decode(String v) {
        return URLDecoder.decode(v, StandardCharsets.UTF_8);
    }

    private static String encode(String v) {
        return java.net.URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
