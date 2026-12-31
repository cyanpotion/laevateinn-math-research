package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the browser handoff without opening a browser, a local port or an external connection. */
class OrcidSignInTest {
    private static final String CLIENT = "APP-ABCDEFGHIJKLMN01";
    private static final String REDIRECT = "https://Pages.Example.org:443/orcid/callback%20page.html";
    private static final String SUBJECT = "0000-0000-0000-001X";

    private static void manual(String client, String redirect) throws Exception {
        var opened = new ArrayList<URI>();
        assertNull(OrcidSignIn.origin(client, redirect));
        assertEquals("", OrcidSignIn.open(client, redirect, opened::add,
                (_, _, _) -> fail("Manual entry must not start a listener"),
                (_, _, _) -> fail("Manual entry must not verify credentials")));
        assertEquals(List.of(URI.create("https://orcid.org/signin")), opened);
    }

    @Test void missingOrMalformedConfigurationOnlyOpensTheOfficialSite() throws Exception {
        manual(null, null);
        manual(CLIENT, null);
        manual(null, REDIRECT);
        for (String client : List.of("", " ", "APP-short", CLIENT + "&scope=email", CLIENT + " "))
            manual(client, REDIRECT);
        for (String redirect : List.of("", "not a URL", "/callback.html", "http://pages.example.org/callback",
                "https://localhost:49328/path", "https://127.0.0.1/callback", "https://[::1]/callback",
                "https://user@pages.example.org/callback", "https://pages.example.org:/callback",
                "https://pages.example.org:0/path", "https://pages.example.org:65536/path",
                "https://pages.example.org/../callback", "https://pages.example.org/%2e%2e/callback",
                "https://pages.example.org/%5cpath", "https://pages.example.org/%0Dpath",
                REDIRECT + "?state=a", REDIRECT + "#fragment")) manual(CLIENT, redirect);
    }

    private static class BrowserFlow implements OrcidSignIn.Browser, OrcidSignIn.Listener, OrcidSignIn.Verify,
            OrcidSignIn.Pending {
        final List<String> events = new ArrayList<>();
        final Map<String, String> params = new HashMap<>();
        String origin, state;
        OrcidCallback.Check check;

        String open() throws Exception {
            return OrcidSignIn.open(CLIENT, REDIRECT, this, this, this);
        }

        @Override public OrcidSignIn.Pending listen(String origin, String state, OrcidCallback.Check check) {
            events.add("listen");
            this.origin = origin;
            this.state = state;
            this.check = check;
            return this;
        }

        @Override public void visit(URI address) throws IOException {
            events.add("browse");
            assertEquals("https://orcid.org/oauth/authorize", address.toString().split("[?]", 2)[0]);
            assertNull(address.getFragment());
            for (String pair : address.getRawQuery().split("&")) {
                var parts = pair.split("=", 2);
                assertNull(params.put(parts[0], URLDecoder.decode(parts[1], UTF_8)));
            }
        }

        @Override public String await() throws IOException, InterruptedException {
            events.add("await");
            return check.verify("synthetic");
        }

        @Override public String verify(String idToken, String client, String nonce) {
            events.add("verify");
            assertEquals("synthetic", idToken);
            assertEquals(CLIENT, client);
            assertEquals(params.get("nonce"), nonce);
            return SUBJECT;
        }

        @Override public void close() { events.add("close"); }
    }

    @Test void bindsOneStateAndNonceToEachBrowserVisitAndReturnsOnlyTheVerifiedSubject() throws Exception {
        var first = new BrowserFlow();
        assertEquals(SUBJECT, first.open());
        assertEquals(List.of("listen", "browse", "await", "verify", "close"), first.events);
        assertEquals("https://pages.example.org", first.origin);
        assertEquals("https://pages.example.org:8443",
                OrcidSignIn.origin(CLIENT, "https://pages.example.org:8443/bridge/"));
        assertEquals(Set.of("response_type", "scope", "client_id", "redirect_uri", "state", "nonce"),
                first.params.keySet());
        assertEquals("id_token token", first.params.get("response_type"));
        assertEquals("openid", first.params.get("scope"));
        assertEquals(CLIENT, first.params.get("client_id"));
        assertEquals(REDIRECT, first.params.get("redirect_uri"));
        assertEquals(first.state, first.params.get("state"));
        assertTrue(first.state.matches("[A-Za-z0-9_-]{43}"));
        assertTrue(first.params.get("nonce").matches("[A-Za-z0-9_-]{43}"));
        assertNotEquals(first.state, first.params.get("nonce"));
        var next = new BrowserFlow();
        assertEquals(SUBJECT, next.open());
        assertNotEquals(first.state, next.state);
        assertNotEquals(first.params.get("nonce"), next.params.get("nonce"));
    }

    @Test void denialAndInterruptionBothCloseTheListenerWithoutAcceptingAnIdentifier() throws Exception {
        var denied = new BrowserFlow() {
            @Override public String await() { return ""; }
        };
        assertEquals("", denied.open());
        assertEquals(List.of("listen", "browse", "close"), denied.events);
        var cancelled = new BrowserFlow() {
            @Override public String await() throws InterruptedException { throw new InterruptedException(); }
        };
        assertThrows(InterruptedException.class, cancelled::open);
        assertEquals(List.of("listen", "browse", "close"), cancelled.events);
    }

    @Test void browserFailureClosesTheListenerAndCannotRevealTheAuthorizationUrl() {
        var failure = new BrowserFlow() {
            @Override public void visit(URI address) throws IOException {
                events.add("failure");
                throw new IOException(address.toString());
            }
        };
        var error = assertThrows(IOException.class, failure::open);
        assertEquals(List.of("listen", "failure", "close"), failure.events);
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains(failure.state));
        assertFalse(error.getMessage().contains(CLIENT));
    }
}
