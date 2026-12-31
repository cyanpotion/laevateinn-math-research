package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Multi-turn chat goes through the same registration and completion checks as a single message. */
class AdvisorChatTest {
    private static final ObjectMapper JSON = new ObjectMapper();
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
                            {"models":[{"slug":"gpt-6.9-astra","display_name":"Astra","visibility":"list"}]}
                            """;
                } else {
                    requests.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                    exchange.getResponseHeaders().set("x-codex-primary-used-percent", "21");
                    exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                    reply = """
                            data: {"type":"response.output_text.delta","delta":"预览"}

                            data: {"type":"response.output_item.done","output_index":1,"item":{"type":"message","role":"assistant","status":"completed","phase":"partial_answer","content":[{"type":"output_text","text":"先核对条件。"}]}}

                            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"最终答案"}]}]}}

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
    }

    @AfterEach void close() {
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
    }

    @Test void publicAsidesReachChatActivityWithoutBeingAppendedToTheReply() throws Exception {
        var events = new ArrayList<String>();
        var parts = new ArrayList<String>();
        var listener = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { parts.add(text); }
            @Override public void chatActivity(String action, String detail) { events.add(action + " " + detail); }
        };
        assertEquals("最终答案", advisor.chat(owner, List.of(), "请核对。", listener));
        assertEquals(List.of("进度说明 先核对条件。"), events);
        assertEquals(List.of("预览"), parts);
        assertEquals(1, requests.size());
    }

    @Test void approvedPairsKeepTheirRolesAndNeverBecomeInstructionsOrImplicitMemory() throws Exception {
        var history = List.of(new Turn("设 a 为偶数。", "写成 a=2k。"), new Turn("k 是什么？", "整数。"));
        var previews = new ArrayList<String>();
        assertEquals("最终答案", advisor.chat(owner, history, "那 a² 呢？", previews::add));
        assertEquals(List.of("预览"), previews);
        assertTrue(advisor.profiles().getFirst().windows().isPresent());
        var request = requests.remove();
        assertEquals(JSON.readTree("""
                [{"role":"user","content":"设 a 为偶数。"},
                 {"role":"assistant","content":"写成 a=2k。"},
                 {"role":"user","content":"k 是什么？"},
                 {"role":"assistant","content":"整数。"},
                 {"role":"user","content":"那 a² 呢？"}]
                """), request.get("input"));
        String persona = request.path("instructions").asText();
        assertTrue(persona.contains("莱雯婷"));
        assertTrue(persona.contains("证明"));
        assertFalse(persona.contains("a=2k"));
        assertFalse(request.has("tools"));
        assertEquals("gpt-6.9-astra", request.path("model").asText());
        assertEquals("xhigh", request.at("/reasoning/effort").asText());
        advisor.executeRound(owner, new Message("研究角色", "审稿"), false, ignored -> {});
        var research = requests.remove();
        assertEquals("研究角色", research.path("instructions").asText());
        assertEquals(1, research.path("input").size());
        assertEquals("审稿", research.at("/input/0/content").asText());
        assertEquals("最终答案", advisor.chat(owner, "新话题", ignored -> {}));
        var next = requests.remove();
        assertEquals(1, next.path("input").size());
        assertEquals("新话题", next.at("/input/0/content").asText());
        assertTrue(requests.isEmpty());
    }

    @Test void staleOwnerCannotSendApprovedHistoryThroughAnotherLogin() throws Exception {
        var history = List.of(new Turn("只给原账号", "明白。"));
        UUID second = advisor.addAccount("新账号");
        advisor.login(second);
        advisor.selectAccount(second);
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, history, "继续", ignored -> {}));
        assertThrows(IllegalArgumentException.class, () -> advisor.chat(second, history, "  ", ignored -> {}));
        assertTrue(requests.isEmpty());
        assertEquals("最终答案", advisor.chat("你好", ignored -> {}));
        var request = requests.remove();
        assertEquals(1, request.path("input").size());
        assertEquals("你好", request.at("/input/0/content").asText());
    }
}
