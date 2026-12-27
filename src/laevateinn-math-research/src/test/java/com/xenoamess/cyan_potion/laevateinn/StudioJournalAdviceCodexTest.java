package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Manual step-two advice using the packaged app-server. All pages are synthetic loopback events. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
final class StudioJournalAdviceCodexTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final String JOURNALS = "docs/research/JOURNAL_POOL.md";
    private static final String INPUT = "请为有限路径计数的合成稿比较候选期刊。";
    private static final String ANSWER = "仍需核对费用和作者指南。https://example.org/text-only";
    private static final String HIT = "https://example.org/search-only";
    private static final String OPEN = "https://example.org/journal/guide";
    private static final String FIND = "https://example.org/journal/fees";

    @ParameterizedTest(name = "confirmed page actions = {0}")
    @ValueSource(booleans = {true, false})
    void journalAdviceSendsTheWholePoolAndRequiresConfirmedPages(boolean pages, @TempDir Path home)
            throws Exception {
        boolean search = ResearchPrompt.requiresAdviceSearch(2);
        assertTrue(search);
        var rules = new RuleLoader(RULES);
        var prompt = ResearchPrompt.prepare(rules, 2, search);
        var accounts = SyntheticAccounts.open(home.resolve("profile"));
        var owner = accounts.add("合成选刊");
        accounts.login(owner);
        accounts.select(owner);
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        String stream = response(pages);
        CodexRoundProbeTest.runLocal(home.resolve("native"), accounts.accessToken(owner), search, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, stream);
            }
        }, server -> {
            try (var agent = SyntheticDiscussion.bind(accounts, owner, home.resolve("advice"), UUID.randomUUID(),
                    rules, server, search)) {
                if (pages) {
                    String visible = StudioAdvice.viaCodex(prompt, INPUT, search, agent, ignored -> {});
                    assertTrue(visible.startsWith(prompt.header() + ANSWER));
                    int sources = visible.indexOf("本轮检索来源");
                    assertTrue(sources > visible.indexOf(ANSWER));
                    assertEquals(List.of(OPEN, FIND), visible.substring(sources).lines().skip(1).toList(),
                            "Only successful page actions belong in the source list");
                } else {
                    var rejected = assertThrows(StudioConsent.Unavailable.class,
                            () -> StudioAdvice.viaCodex(prompt, INPUT, search, agent, ignored -> {}));
                    assertTrue(rejected.getMessage().contains("网页核验"));
                }
            }
        });
        assertEquals(1, requests.size());
        var request = requests.remove();
        var tools = request.path("tools").valueStream().filter(t -> "web_search".equals(t.path("type").textValue()))
                .toList();
        assertEquals(1, tools.size());
        assertTrue(tools.getFirst().path("external_web_access").booleanValue());
        assertEquals(2, request.path("input").size());
        assertEquals("developer", request.at("/input/0/role").textValue());
        assertEquals("user", request.at("/input/1/role").textValue());
        assertEquals(INPUT, request.at("/input/1/content/0/text").textValue());
        String sent = request.at("/input/0/content/0/text").textValue();
        assertTrue(sent.contains("web_search") && sent.contains("作者指南"));
        assertTrue(sent.contains("open_page") && sent.contains("find_in_page"));
        String header = "\n--- " + JOURNALS + " ---\n";
        String pool = Files.readString(RULES.resolve(JOURNALS)).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        assertTrue(sent.contains(header + pool + "\n"), "Missing or truncated journal pool and policy evidence");
        assertEquals(sent.indexOf(header), sent.lastIndexOf(header));
    }

    private static String response(boolean pages) throws IOException {
        var items = new ArrayList<Map<String, ?>>();
        items.add(Map.of("type", "web_search_call", "id", "ws_0", "status", "completed",
                "action", Map.of("type", "search", "query", HIT, "sources", List.of(Map.of("type", "url", "url", HIT)))));
        if (pages) {
            items.add(Map.of("type", "web_search_call", "id", "ws_1", "status", "completed",
                    "action", Map.of("type", "open_page", "url", OPEN)));
            items.add(Map.of("type", "web_search_call", "id", "ws_2", "status", "completed",
                    "action", Map.of("type", "find_in_page", "url", FIND, "pattern", "fees")));
        }
        items.add(Map.of("type", "message", "id", "msg", "role", "assistant", "phase", "final_answer",
                "status", "completed", "content", List.of(Map.of("type", "output_text", "text", ANSWER))));
        var sse = new StringBuilder();
        event(sse, Map.of("type", "response.created", "response", Map.of("id", "r", "status", "in_progress")));
        for (int i = 0; i < items.size(); i++) {
            event(sse, Map.of("type", "response.output_item.done", "output_index", i, "item", items.get(i)));
        }
        event(sse, Map.of("type", "response.completed",
                "response", Map.of("id", "r", "status", "completed", "output", items)));
        return sse.toString();
    }

    private static void event(StringBuilder sse, Map<String, ?> event) throws IOException {
        sse.append("data: ").append(JSON.writeValueAsString(event)).append("\n\n");
    }
}
