package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class DrawRenewalTest {
    private static final String CREATED = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_first"}}

            """;
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","query":"tree diameter"}}""";
    private static final String COMPLETE = """
            data: {"type":"response.output_item.done","output_index":0,"item":%s}

            data: {"type":"response.output_text.delta","output_index":1,"content_index":0,"delta":"one topic"}

            data: {"type":"response.completed","response":{"id":"resp_second","status":"completed",\
            "output":[%s,{"type":"message","role":"assistant","status":"completed",\
            "content":[{"type":"output_text","text":"one topic"}]}],\
            "usage":{"input_tokens":7,"output_tokens":3,"total_tokens":10}}}

            """.formatted(SEARCH, SEARCH);

    private record Post(String route, String requestId, String body, int generation) {}

    @ParameterizedTest @ValueSource(ints = {200, 503})
    void reconnectRenewsOnlyTheBoundLoginAndFinishesOneDraw(int firstStatus, @TempDir Path home) throws Exception {
        var seed = SyntheticAccounts.open(home);
        var owner = seed.add("A");
        seed.login(owner);
        seed.login(seed.add("B"));
        seed.disconnect();
        var expired = new AtomicBoolean();
        var accounts = SyntheticAccounts.restore(home, id -> SyntheticAccounts.Refresh.OK,
                id -> "synthetic-" + id + (expired.get() ? "-2" : "-1"));
        accounts.select(owner);

        var request = UUID.randomUUID();
        String draw = """
                {"requestId":"%s","direction":"trees","count":1}""".formatted(UUID.randomUUID());
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                String auth = headers.getFirst("Authorization");
                String prefix = "Bearer synthetic-" + owner + "-";
                int generation = (prefix + 1).equals(auth) ? 1 : (prefix + 2).equals(auth) ? 2 : 0;
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                posts.add(new Post(exchange.getRequestMethod() + " " + exchange.getRequestURI(),
                        headers.getFirst("X-Client-Request-Id"), body, generation));
                int status = posts.size() == 1 ? firstStatus : 200;
                String reply = status == 503 ? "{}" : posts.size() == 1 ? CREATED : COMPLETE;
                if (status == 503) exchange.getResponseHeaders().set("Retry-After", "0");
                String type = status == 200 ? "text/event-stream" : "application/json";
                exchange.getResponseHeaders().set("Content-Type", type);
                byte[] bytes = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        var accepted = new ArrayList<Boolean>();
        var queries = new ArrayList<String>();
        var preview = new StringBuilder();
        var usage = new ArrayList<ResponseActivity.DrawUsage>();
        var activity = new ResponseActivity() {
            @Override public UUID clientRequestId() { return request; }
            @Override public void activity(Phase phase) {
                if (phase == Phase.RETRYING) expired.set(true);
            }
            @Override public UUID beforeReconnect(UUID current, boolean admitted) {
                assertEquals(request, current);
                accepted.add(admitted);
                return current;
            }
            @Override public void searchQuery(String query) { queries.add(query); }
            @Override public void accept(String text) { preview.append(text); }
            @Override public void drawUsage(DrawUsage value) { usage.add(value); }
        };
        server.start();
        try (var service = new AdvisorService.Registered(accounts, owner,
                LoopbackResponses.open(server.getAddress().getPort()))) {
            var result = service.draw("chosen", "high", "one draw", draw, activity);
            assertEquals(List.of(firstStatus == 200), accepted);
            assertEquals(2, posts.size());
            for (var post : posts) {
                assertEquals("POST /v1/responses", post.route());
                assertEquals(request.toString(), post.requestId());
            }
            // The first POST supplied no draft or source that could change the original input.
            assertEquals(posts.getFirst().body(), posts.getLast().body());
            var input = new ObjectMapper().readTree(posts.getFirst().body()).required("input");
            assertEquals(1, input.size());
            assertEquals(draw, input.get(0).required("content").textValue());
            assertEquals(List.of("tree diameter"), queries);
            assertEquals("one topic", preview.toString());
            assertEquals("one topic", result.text());
            assertEquals(List.of(new ResponseActivity.DrawUsage(7, 3)), usage);
            assertEquals(List.of(1, 2), posts.stream().map(Post::generation).toList());
        } finally {
            server.stop(0);
            accounts.disconnect();
        }
    }
}
