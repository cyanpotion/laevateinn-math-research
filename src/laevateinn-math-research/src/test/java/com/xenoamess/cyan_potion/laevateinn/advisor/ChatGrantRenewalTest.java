package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ChatGrantRenewalTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String READ = """
            {"type":"function_call","namespace":"research_tools","name":"read_attachment","status":"completed",
             "call_id":"read_%1$d","arguments":"{\\"document\\":%1$d,\\"pages\\":[1],\\"format\\":\\"text\\"}"}""";
    private static final String ANSWER = """
            {"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"done"}]}""";

    enum Change { REFRESH, SWITCH, SWITCH_BACK, LOGIN_AGAIN }

    private record Post(String grant, JsonNode input) {}

    private static void assertRead(JsonNode input, int index, String text) {
        var output = input.get(index * 2);
        assertEquals("function_call_output", output.path("type").textValue());
        assertEquals("read_" + index, output.path("call_id").textValue());
        assertTrue(output.at("/output/0/text").textValue().contains(text));
    }

    @ParameterizedTest
    @EnumSource(Change.class)
    void onlyTheOriginalGrantMayReturnTheSecondAttachment(Change change, @TempDir Path home) throws Exception {
        var seed = SyntheticAccounts.open(home);
        var owner = seed.add("A");
        var other = seed.add("B");
        seed.login(owner);
        seed.login(other);
        seed.disconnect();

        var generation = new AtomicInteger(1);
        var accounts = SyntheticAccounts.restore(home, id -> SyntheticAccounts.Refresh.OK,
                id -> "synthetic-" + id + "-" + generation.get());
        accounts.select(owner);
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                String grant = ("Bearer synthetic-" + owner + "-1").equals(auth) ? "A1"
                        : ("Bearer synthetic-" + owner + "-2").equals(auth) ? "A2"
                        : ("Bearer synthetic-" + other + "-2").equals(auth) ? "B2" : "unexpected";
                posts.add(new Post(grant, JSON.readTree(exchange.getRequestBody()).path("input")));
                int n = posts.size();
                String item = n <= 2 ? READ.formatted(n) : ANSWER;
                byte[] body = ("data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
                        + "\"output\":[" + item.replace("\n", "") + "],"
                        + "\"usage\":{\"input_tokens\":7,\"output_tokens\":3,\"total_tokens\":10}}}\n\n").getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var service = new AdvisorService.Registered(accounts, owner, client);
            var identity = service.account().orElseThrow();
            long revision = accounts.selectedGrantRevision();
            // The material callback runs inside read_attachment. No polling or concurrent login timing is needed.
            var materials = new ChatMaterials(List.of(ChatDocument.text("a.txt", "第一份资料"),
                    ChatDocument.text("b.txt", "第二份资料")), () -> {
                if (posts.size() != 2 || !generation.compareAndSet(1, 2)) return;
                switch (change) {
                    case REFRESH -> { }
                    case SWITCH -> accounts.select(other);
                    case SWITCH_BACK -> {
                        accounts.select(other);
                        accounts.select(owner);
                    }
                    case LOGIN_AGAIN -> {
                        assertTrue(accounts.logout(owner));
                        assertDoesNotThrow(() -> accounts.login(owner));
                        accounts.select(owner);
                    }
                }
            });
            ResponsesClient.Result result = null;
            IOException denied = null;
            try {
                result = service.chat("chosen", "medium", "instructions", List.of(), materials.prompt("核对资料"),
                        false, ignored -> {}, () -> {}, materials);
            } catch (IOException failure) {
                denied = failure;
            }
            assertEquals(2, generation.get(), "Both tool calls must reach the actual attachment reader");
            assertEquals(1, posts.getFirst().input().size());
            assertEquals(3, posts.get(1).input().size());
            assertRead(posts.get(1).input(), 1, "第一份资料");
            if (change == Change.REFRESH) {
                if (denied != null) throw denied;
                assertSame(identity, service.account().orElseThrow());
                assertEquals(revision, accounts.selectedGrantRevision());
                assertEquals(List.of("A1", "A1", "A2"), posts.stream().map(Post::grant).toList());
                var last = posts.getLast().input();
                assertEquals(5, last.size());
                assertRead(last, 1, "第一份资料");
                assertRead(last, 2, "第二份资料");
                assertEquals("done", result.text());
                assertEquals(3, result.requests());
                assertEquals(21, result.inputTokens());
                assertEquals(9, result.outputTokens());
                return;
            }
            if (change != Change.SWITCH) {
                assertNotEquals(revision, accounts.selectedGrantRevision());
                var current = service.account().orElseThrow();
                assertEquals(identity, current, "The visible identity has not changed");
                if (change == Change.LOGIN_AGAIN) assertNotSame(identity, current);
                else assertSame(identity, current);
            }
            assertEquals(List.of("A1", "A1"), posts.stream().map(Post::grant).toList(),
                    "The old turn must stop before submitting the second read, even with its original token");
            assertNotNull(denied);
            var nextOwner = change == Change.SWITCH ? other : owner;
            var next = new AdvisorService.Registered(accounts, nextOwner, client);
            assertEquals("done", next.chat("chosen", "medium", "instructions", List.of(), "新问题",
                    false, ignored -> {}, () -> {}).text());
            assertEquals(3, posts.size());
            assertEquals(change == Change.SWITCH ? "B2" : "A2", posts.getLast().grant());
            assertEquals(1, posts.getLast().input().size());
            assertEquals("新问题", posts.getLast().input().at("/0/content").textValue());
        } finally {
            server.stop(0);
            accounts.disconnect();
        }
    }
}
