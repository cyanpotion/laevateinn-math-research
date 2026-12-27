package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorChatChoiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Choice PIN = new Choice("gpt-6-astra", "high");
    private static final Choice CHAT = new Choice("discussion", "medium");
    private static final List<Turn> HISTORY = List.of(new Turn("设 a 为偶数。", "可写成 a=2k。"));
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String reply;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    reply = """
                            {"models":[
                              {"slug":"gpt-6-astra","display_name":"Astra","visibility":"list","supported_reasoning_levels":["xhigh","high"]},
                              {"slug":"discussion","display_name":"Chat","visibility":"list","supported_reasoning_levels":["medium"]}]}
                            """;
                } else {
                    requests.add(JSON.readTree(exchange.getRequestBody()));
                    reply = """
                            data: {"type":"response.output_text.delta","delta":"预览"}

                            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"终稿"}]}]}}

                            """;
                }
                byte[] body = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        advisor.login();
        owner = advisor.selectedAccount().orElseThrow();
        advisor.select(PIN.slug(), PIN.effort());
    }

    @AfterEach void close() {
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
    }

    @Test void overlappingChatsKeepTheirApprovedChoiceAndHistoryWithoutChangingTheAccount() throws Exception {
        var preview = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> advisor.chat(owner, HISTORY, "那 a² 呢？", CHAT, text -> {
                assertEquals("预览", text);
                preview.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                }
            }));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertEquals(PIN, advisor.resolveChoice(null));
                assertEquals("终稿", advisor.chat(owner, List.of(), "新话题", ignored -> {}));
                assertEquals("终稿", advisor.chat(owner, List.of(), "另一段", new Choice("", "xhigh"), ignored -> {}));
            } finally {
                resume.countDown();
            }
            assertEquals("终稿", first.get(5, TimeUnit.SECONDS));
        }
        var chosen = checkRequest(CHAT);
        assertEquals(JSON.readTree("""
                [{"role":"user","content":"设 a 为偶数。"},{"role":"assistant","content":"可写成 a=2k。"},
                 {"role":"user","content":"那 a² 呢？"}]
                """), chosen.get("input"));
        var inherited = checkRequest(PIN);
        assertEquals(chosen.get("instructions"), inherited.get("instructions"));
        assertEquals(1, inherited.get("input").size());
        assertEquals("新话题", inherited.at("/input/0/content").textValue());
        checkRequest(new Choice("gpt-6-astra", "xhigh"));
        assertEquals(PIN, advisor.resolveChoice(null));
        assertTrue(requests.isEmpty());
    }

    private JsonNode checkRequest(Choice expected) {
        var body = requests.remove();
        assertEquals(expected.slug(), body.path("model").textValue());
        assertEquals(expected.effort(), body.at("/reasoning/effort").textValue());
        assertTrue(body.path("instructions").textValue().contains("莱雯婷"));
        assertFalse(body.has("tools"));
        return body;
    }

    @Test void staleOwnerOrInvalidChoiceCannotSendHistoryOrFallBackToTheAccount() throws Exception {
        assertThrows(Advisor.Notice.class, () -> advisor.chat(UUID.randomUUID(), HISTORY, "继续", CHAT, ignored -> {}));
        for (var unavailable : List.of(new Choice("discussion", "high"), new Choice("removed", "medium"))) {
            assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, HISTORY, "继续", unavailable, ignored -> {}));
        }
        assertThrows(IllegalArgumentException.class, () -> advisor.chat(owner, null, "继续", CHAT, ignored -> {}));
        assertThrows(IllegalArgumentException.class, () -> advisor.chat(owner, HISTORY, "  ", CHAT, ignored -> {}));
        assertEquals(PIN, advisor.resolveChoice(null));
        assertTrue(requests.isEmpty());
    }
}
