package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts.Refresh;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.WebSearch;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorToolRefreshTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CALL = """
            {"type":"function_call","namespace":"research_tools","name":"inspect","id":"fc_1","call_id":"call_1","status":"completed","arguments":"{}"}""";
    private static final String ANSWER = """
            {"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"done"}]}""";

    enum Change { EXPIRE, DISABLE_NEW_TASKS, LOGOUT, USAGE_STOP, RENEWAL_DENIED }
    private record Post(UUID id, int generation, JsonNode input) {}

    // Only the synthetic session knows the expiry time. The service must ask it again after the tool.
    private static final class Grant {
        Instant now = Instant.EPOCH;
        Instant expiry = now;
        final List<UUID> attempts = new ArrayList<>();

        Refresh refresh(UUID owner, Change change) {
            if (!now.isBefore(expiry)) {
                attempts.add(owner);
                if (attempts.size() > 1 && change == Change.RENEWAL_DENIED) return Refresh.EXPIRED;
                expiry = now.plusSeconds(3600);
            }
            return Refresh.OK;
        }
    }

    @ParameterizedTest @EnumSource(Change.class)
    void continuationUsesTheCurrentGrantOfTheBoundLogin(Change change, @TempDir Path home) throws Exception {
        var seed = SyntheticAccounts.open(home);
        var owner = seed.add("A");
        seed.login(owner);
        seed.login(seed.add("B"));
        seed.disconnect();
        var grant = new Grant();
        var accounts = SyntheticAccounts.restore(home, id -> grant.refresh(id, change),
                id -> "synthetic-" + id + "-" + grant.attempts.size());
        accounts.select(owner);
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                String auth = headers.getFirst("Authorization");
                String prefix = "Bearer synthetic-" + owner + "-";
                int generation = (prefix + 1).equals(auth) ? 1 : (prefix + 2).equals(auth) ? 2 : 0;
                posts.add(new Post(UUID.fromString(headers.getFirst("X-Client-Request-Id")), generation,
                        JSON.readTree(exchange.getRequestBody()).path("input")));
                String item = posts.size() == 1 ? CALL : ANSWER;
                byte[] body = ("data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_" + posts.size()
                        + "\",\"status\":\"completed\",\"output\":[" + item
                        + "],\"usage\":{\"input_tokens\":7,\"output_tokens\":3,\"total_tokens\":10}}}\n\n").getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        var calls = new ArrayList<String>();
        var schema = JSON.readTree("""
                {"type":"object","additionalProperties":false,"properties":{},"required":[]}
                """);
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("inspect", "Inspect the fixture", schema)),
                (name, arguments) -> {
                    calls.add(name);
                    grant.now = grant.expiry.plusSeconds(1);
                    switch (change) {
                        case LOGOUT -> assertTrue(accounts.logout(owner));
                        case USAGE_STOP -> accounts.markUsageLimited(owner);
                        case DISABLE_NEW_TASKS -> accounts.setEnabled(owner, false);
                        case EXPIRE, RENEWAL_DENIED -> { }
                    }
                    return "already-computed";
                });
        var usage = new ArrayList<Long>();
        var progress = new ResponsesClient.RoundProgress() {
            @Override public void accept(ResponsesClient.Progress event) {}
            @Override public void usage(long input, long output) { usage.add(input + output); }
        };
        server.start();
        try (var service = new AdvisorService.Registered(accounts, owner,
                LoopbackResponses.open(server.getAddress().getPort()))) {
            ResponsesClient.Result result = null;
            IOException failure = null;
            try {
                result = service.roundWithTools("chosen", "high", "instructions", "question",
                        WebSearch.DISABLED, tools, 2, ignored -> {}, progress);
            } catch (IOException denied) {
                failure = denied;
            }
            assertEquals(List.of("inspect"), calls);
            if (change == Change.EXPIRE || change == Change.DISABLE_NEW_TASKS) {
                if (failure != null) throw failure;
                assertEquals(List.of(1, 2), posts.stream().map(Post::generation).toList());
                assertEquals(List.of(owner, owner), grant.attempts);
                assertNotEquals(posts.getFirst().id(), posts.getLast().id());
                var next = posts.getLast().input();
                assertEquals(3, next.size());
                assertEquals(JSON.readTree(CALL), next.get(1));
                assertEquals("function_call_output", next.get(2).path("type").textValue());
                assertEquals("call_1", next.get(2).path("call_id").textValue());
                assertEquals("already-computed", next.get(2).path("output").textValue());
                assertEquals(List.of(10L, 10L), usage);
                assertEquals(2, result.requests());
                assertEquals("done", result.text());
            } else {
                assertEquals(List.of(1), posts.stream().map(Post::generation).toList());
                assertNotNull(failure);
                assertEquals(List.of(10L), usage);
                assertEquals(change == Change.RENEWAL_DENIED ? List.of(owner, owner) : List.of(owner), grant.attempts);
            }
        } finally {
            server.stop(0);
            accounts.disconnect();
        }
    }
}
