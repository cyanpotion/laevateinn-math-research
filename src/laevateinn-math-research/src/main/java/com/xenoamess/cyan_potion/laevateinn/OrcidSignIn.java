package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Open the public sign-in page by default. Only a registered client uses the browser handoff. */
final class OrcidSignIn {
    private static final String CLIENT = "LAEVATEINN_ORCID_CLIENT_ID";
    private static final String REDIRECT = "LAEVATEINN_ORCID_REDIRECT_URI";
    private static final URI SIGN_IN = URI.create("https://orcid.org/signin");
    private static final SecureRandom RANDOM = new SecureRandom();

    private OrcidSignIn() { }

    static boolean configured() {
        return origin(System.getenv(CLIENT), System.getenv(REDIRECT)) != null;
    }

    /** Call on the login worker. No listener or wait is needed for manual entry. */
    static String open() throws IOException, InterruptedException {
        return open(System.getenv(CLIENT), System.getenv(REDIRECT), uri -> Desktop.getDesktop().browse(uri),
                OrcidSignIn::listen, OrcidIdToken::verify);
    }

    @FunctionalInterface interface Browser {
        void visit(URI uri) throws IOException;
    }

    @FunctionalInterface interface Verify {
        String verify(String idToken, String client, String nonce) throws IOException, InterruptedException;
    }

    @FunctionalInterface interface Listener {
        Pending listen(String origin, String state, OrcidCallback.Check check) throws IOException;
    }

    interface Pending extends AutoCloseable {
        String await() throws IOException, InterruptedException;
        @Override void close();
    }

    private static Pending listen(String origin, String state, OrcidCallback.Check check) throws IOException {
        var callback = OrcidCallback.listen(origin, state, check);
        return new Pending() {
            @Override public String await() throws IOException, InterruptedException { return callback.await(); }
            @Override public void close() { callback.close(); }
        };
    }

    static String open(String client, String redirect, Browser browser, Listener listener, Verify verifier)
            throws IOException, InterruptedException {
        String origin = origin(client, redirect);
        if (origin == null) {
            browse(browser, SIGN_IN);
            return "";
        }
        String state = random();
        String nonce = random();
        // Use the response type and scope advertised by ORCID's production discovery document.
        var authorization = URI.create("https://orcid.org/oauth/authorize?response_type=id_token%20token"
                + "&scope=openid&client_id=" + client + "&redirect_uri=" + URLEncoder.encode(redirect, UTF_8)
                + "&state=" + state + "&nonce=" + nonce);
        try (var pending = listener.listen(origin, state, token -> verifier.verify(token, client, nonce))) {
            browse(browser, authorization);
            return pending.await();
        }
    }

    private static void browse(Browser browser, URI uri) throws IOException {
        try {
            browser.visit(uri);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            // The browser exception can include the full temporary authorization URL.
            throw new IOException("无法打开系统浏览器，请检查默认浏览器设置。");
        }
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // Validate configuration without DNS, browser or socket access. Keep the registered redirect
    // spelling for ORCID but compare the callback's Origin using browser host/port normalization.
    static String origin(String client, String redirect) {
        if (client == null || !client.matches("APP-[A-Z0-9]{16}") || redirect == null) return null;
        try {
            var uri = URI.create(redirect);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawAuthority().endsWith(":")
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !uri.normalize().equals(uri) || uri.getPath().contains("\\")
                    || uri.getPath().codePoints().anyMatch(Character::isISOControl)
                    || uri.getPath().matches(".*/\\.{1,2}(?:/.*)?")) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.matches("[a-z0-9.-]+\\.[a-z]{2,}")
                    || host.matches(".*\\.(?:localhost|local|internal|invalid|test|example|home\\.arpa)")) return null;
            int port = uri.getPort();
            return "https://" + host + (port < 0 || port == 443 ? "" : ":" + port);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
