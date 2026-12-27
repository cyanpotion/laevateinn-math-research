package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class AdvisorInspectModelsTest {
    private final ConcurrentLinkedQueue<String> calls = new ConcurrentLinkedQueue<>();

    private void catalog(HttpExchange exchange) throws IOException {
        try (exchange) {
            calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getResponseHeaders().set("x-codex-primary-used-percent", "27");
            exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
            byte[] body = """
                    {"models":[{"slug":"checked","display_name":"Checked","visibility":"list"}]}
                    """.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    @Test void inspectsOnlyTheRequestedLoginWithoutActivatingIt(@TempDir Path home) throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var active = accounts.add("A");
        var other = accounts.add("B");
        var selectedLogin = accounts.login(active);
        var expected = accounts.login(other);
        accounts.select(active);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::catalog);
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var service = new AdvisorService.Registered(accounts, other, client);
            assertThrows(IOException.class, service::models);
            assertEquals(selectedLogin, expected);
            assertThrows(IOException.class, () -> service.inspectModels(selectedLogin));
            accounts.setEnabled(other, false);
            assertThrows(IOException.class, () -> service.inspectModels(expected));
            accounts.setEnabled(other, true);
            assertEquals("checked", service.inspectModels(expected).getFirst().slug());
            var profiles = accounts.profiles();
            assertTrue(profiles.getFirst().selected());
            assertTrue(profiles.getFirst().windows().isEmpty());
            assertFalse(profiles.getLast().selected());
            assertTrue(profiles.getLast().windows().orElseThrow().summary(Instant.now()).orElseThrow().contains("73%"));
            accounts.markUsageLimited(other);
            assertThrows(IOException.class, () -> service.inspectModels(expected));
            assertEquals(List.of("GET /v1/models Bearer synthetic-" + other), List.copyOf(calls));
        } finally {
            server.stop(0);
        }
    }

    @Test void replacementLoginDuringRequestReceivesNeitherCatalogNorMeter(@TempDir Path home) throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("B");
        var original = accounts.login(owner);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                accounts.login(owner);
            } catch (InterruptedException interrupted) {
                throw new IOException(interrupted);
            }
            catalog(exchange);
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var service = new AdvisorService.Registered(accounts, owner, client);
            assertThrows(IOException.class, () -> service.inspectModels(original));
            var profile = accounts.profiles().getFirst();
            assertEquals(original, profile.identity().orElseThrow());
            assertNotSame(original, profile.identity().orElseThrow());
            assertTrue(profile.windows().isEmpty());
            assertFalse(profile.selected());
            assertEquals(1, calls.size());
        } finally {
            server.stop(0);
        }
    }

    @Test void defaultAdapterChecksLoginIdentityBeforeReadingTheCatalog() throws Exception {
        var login = new Account("same@example.test", true);
        var adapter = new AdvisorService() {
            int reads;
            @Override public Optional<Account> account() { return Optional.of(login); }
            @Override public List<Model> models() { reads++; return List.of(); }
            @Override public void login() { fail(); }
            @Override public boolean logout() { return fail(); }
            @Override public void close() { }
            @Override public String reply(String slug, String effort, String instructions, String input,
                                          boolean search, Consumer<String> delta) { return fail(); }
        };
        assertThrows(IOException.class, () -> adapter.inspectModels(new Account(login.label(), true)));
        assertEquals(0, adapter.reads);
        assertTrue(adapter.inspectModels(login).isEmpty());
        assertEquals(1, adapter.reads);
    }
}
