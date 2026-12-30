package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts.Refresh;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class CatalogTokenTest {
    enum Query { INSPECT, SELECTED, CHECKED }
    enum Change { LOGOUT, RELOGIN, SWITCH }

    private final AtomicInteger generation = new AtomicInteger(1);
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private ChatGptAccounts accounts;
    private UUID owner;
    private UUID other;
    private Account original;
    private HttpServer server;

    @BeforeEach void restore(@TempDir Path home) throws Exception {
        var seed = SyntheticAccounts.open(home);
        owner = seed.add("A");
        other = seed.add("B");
        seed.login(owner);
        seed.login(other);
        seed.disconnect();
        accounts = SyntheticAccounts.restore(home, id -> Refresh.OK, id -> "synthetic-" + id + "-" + generation.get());
        original = accounts.profiles().getFirst().identity().orElseThrow();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach void close() {
        if (server != null) server.stop(0);
        if (accounts != null) accounts.disconnect();
    }

    private List<Model> query(Query query) throws Exception {
        accounts.select(query == Query.INSPECT ? other : owner);
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var service = new AdvisorService.Registered(accounts, owner, client);
            return switch (query) {
                case INSPECT -> service.inspectModels(original);
                case SELECTED -> service.models();
                case CHECKED -> service.models(() -> {});
            };
        }
    }

    @ParameterizedTest @EnumSource(Query.class)
    void everyRetryUsesTheLatestTokenOfTheOriginalLogin(Query query) throws Exception {
        server.createContext("/", exchange -> {
            try (exchange) {
                record(exchange);
                switch (requests.size()) {
                    case 1 -> unavailable(exchange);
                    case 2 -> {
                        generation.incrementAndGet();
                        exchange.getResponseHeaders().set("Connection", "close");
                        exchange.sendResponseHeaders(200, 100);
                        exchange.getResponseBody().write("{\"models\":[".getBytes(UTF_8));
                        exchange.getResponseBody().flush();
                    }
                    default -> catalog(exchange);
                }
            }
        });

        assertEquals("checked", query(query).getFirst().slug());
        assertEquals(List.of(get(1), get(2), get(3)), requests);
        var profiles = accounts.profiles();
        assertSame(original, profiles.getFirst().identity().orElseThrow());
        assertEquals(query == Query.INSPECT, profiles.getLast().selected());
        assertTrue(profiles.getFirst().windows().orElseThrow().summary(Instant.now()).orElseThrow().contains("73%"));
        assertTrue(profiles.getLast().windows().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"INSPECT,LOGOUT", "INSPECT,RELOGIN", "SELECTED,LOGOUT", "SELECTED,RELOGIN",
            "SELECTED,SWITCH", "CHECKED,RELOGIN", "CHECKED,SWITCH"})
    void retiredGrantCannotFetchAnotherCatalogOrMeter(Query query, Change change) {
        server.createContext("/", exchange -> {
            try (exchange) {
                record(exchange);
                if (requests.size() == 1) {
                    if (change == Change.SWITCH) {
                        accounts.select(other);
                    } else {
                        accounts.logout(owner);
                        if (change == Change.RELOGIN) {
                            accounts.login(owner);
                            if (query != Query.INSPECT) accounts.select(owner);
                        }
                    }
                    unavailable(exchange);
                } else {
                    catalog(exchange);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        });

        assertThrows(IOException.class, () -> query(query));
        assertEquals(List.of(get(1)), requests);
        var profiles = accounts.profiles();
        var current = profiles.getFirst().identity();
        switch (change) {
            case LOGOUT -> assertTrue(current.isEmpty());
            case RELOGIN -> {
                assertEquals(original, current.orElseThrow());
                assertNotSame(original, current.orElseThrow());
            }
            case SWITCH -> assertTrue(profiles.getLast().selected());
        }
        assertTrue(profiles.stream().allMatch(profile -> profile.windows().isEmpty()));
    }

    private String get(int version) {
        return "GET /v1/models Bearer synthetic-" + owner + "-" + version;
    }

    private void record(HttpExchange exchange) {
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + exchange.getRequestHeaders().getFirst("Authorization"));
    }

    private void unavailable(HttpExchange exchange) throws IOException {
        generation.incrementAndGet();
        exchange.getResponseHeaders().set("Retry-After", "0");
        exchange.sendResponseHeaders(503, -1);
    }

    private void catalog(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("x-codex-primary-used-percent", "27");
        exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
        byte[] body = """
                {"models":[{"slug":"checked","display_name":"Checked","visibility":"list"}]}
                """.getBytes(UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }
}
