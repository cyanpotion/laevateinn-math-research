package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** A catalog update can change native compaction limits without changing the selected model or effort. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(60)
final class StudioChatWindowRefreshTest {
    private static final Advisor.Choice CHOICE = new Advisor.Choice("gpt-5.4", "high");
    private final List<JsonNode> posts = new CopyOnWriteArrayList<>();
    private final List<Turn> history = new ArrayList<>();

    @ParameterizedTest
    @CsvSource({"0, 4096, 0", "12000, 64000, 4096"})
    void compactsWithRefreshedLimitsWithoutDuplicatingHistory(int initialLimit, int window, int limit,
                                                             @TempDir Path home) throws Exception {
        var gets = new AtomicInteger();
        var catalog = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        catalog.createContext("/", exchange -> {
            try (exchange) {
                int revision = gets.incrementAndGet();
                if (!"GET".equals(exchange.getRequestMethod()) || !"/v1/models".equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var payload = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list"},
                        {"slug":"gpt-5.4","display_name":"Chat %d","visibility":"list","supported_reasoning_levels":["high"],
                         "context_window":%d,"auto_compact_token_limit":%d}]}
                        """.formatted(revision, revision < 3 ? 64000 : window, revision < 3 ? initialLimit : limit);
                byte[] bytes = payload.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        catalog.start();
        try {
            runLocal(home.resolve("first"), this::answer, first ->
                    runLocal(home.resolve("second"), this::answer, second ->
                            chat(home, catalog.getAddress().getPort(), new ArrayDeque<>(List.of(first, second)))));
        } finally {
            catalog.stop(0);
        }
        assertEquals(3, gets.get(), "Only explicit catalog refreshes should fetch models");
        assertEquals(5, posts.size(), "The smaller limit requires compaction before the fourth turn");
        var restored = posts.get(2).path("input");
        assertEquals(6, restored.size());
        for (int i = 1; i < restored.size(); i++) {
            var turn = history.get((i - 1) / 2);
            boolean question = i % 2 == 1;
            assertEquals(question ? "user" : "assistant", restored.get(i).path("role").asText());
            assertEquals(question ? turn.question() : turn.answer(), restored.get(i).at("/content/0/text").asText());
        }
        assertFalse(posts.get(3).toString().contains(history.getLast().question()));
        assertTrue(posts.get(4).toString().contains("Synthetic answer 4"));
        assertTrue(posts.get(4).toString().contains(history.getLast().question()));
        assertEquals(List.of("Synthetic answer 1", "Synthetic answer 2", "Synthetic answer 3", "Synthetic answer 5"),
                history.stream().map(Turn::answer).toList());
    }

    private void chat(Path home, int port, ArrayDeque<CodexAppServer> servers) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, port);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("合成甲");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.refreshModels();
            room.chat.open(room);
            StudioChatTransport.Codex launch = (id, state, request, choice, search) -> {
                assertEquals(owner, id);
                assertEquals(CHOICE, choice);
                assertFalse(search);
                var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
                accounts.select(id);
                return SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                        new RuleLoader(home.resolve("unused")), servers.remove());
            };
            send(room, owner, launch, "First question. " + "triangle ".repeat(250) + "End.");
            advisor.refreshModels();
            send(room, owner, launch, "And a square?");
            assertEquals(1, servers.size(), "A new display name alone must not reset the thread");

            advisor.refreshModels();
            send(room, owner, launch, "And a pentagon?");
            assertTrue(servers.isEmpty(), "The new limits must take effect on the first follow-up");
            send(room, owner, launch, "And a hexagon?");
        }
    }

    private void send(ResearchSession room, UUID owner, StudioChatTransport.Codex launch, String question)
            throws Exception {
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false);
        var result = StudioChatTransport.send(room, owner, history, question, CHOICE, ignored -> {}, launch);
        history.add(new Turn(question, result.text()));
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            posts.add(JSON.readTree(exchange.getRequestBody()));
            int n = posts.size();
            // Only the third answer exceeds the new budget, while remaining below the old one.
            int tokens = n == 3 ? 5000 : 11;
            CodexRoundProbeTest.stream(exchange, """
                    data: {"type":"response.created","response":{"id":"resp_%1$d","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_%1$d","role":"assistant","phase":"final_answer","content":[]}}

                    data: {"type":"response.output_text.delta","item_id":"msg_%1$d","output_index":0,"content_index":0,"delta":"Synthetic answer %1$d"}

                    data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_%1$d","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"Synthetic answer %1$d"}]}}

                    data: {"type":"response.completed","response":{"id":"resp_%1$d","status":"completed","output":[],"usage":{"input_tokens":%2$d,"output_tokens":7,"total_tokens":%3$d}}}

                    """.formatted(n, tokens, tokens + 7));
        }
    }
}
