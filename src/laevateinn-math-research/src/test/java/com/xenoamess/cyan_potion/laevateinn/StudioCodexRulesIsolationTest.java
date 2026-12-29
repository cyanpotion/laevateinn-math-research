package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Native app-server, a synthetic registration and a loopback-only Responses endpoint. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
final class StudioCodexRulesIsolationTest {
    private static final String FILE = "synthetic-premises.md";
    private static final String INPUT = "EDITED_QUESTION · 请核对树的边数。";
    private static final String APPROVED = "APPROVED_FINAL · 核对假设。";
    private static final String ORIGINAL = "UNSELECTED_CONTEXT\nOLD_EXCERPT\nUNSELECTED_TAIL";

    private static Path library(Path root) throws IOException {
        Files.createDirectory(root);
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["synthetic-premises.md"]}}
                """);
        return Files.writeString(root.resolve(FILE), ORIGINAL);
    }

    private record Desk(Path state, ChatGptAccounts accounts, UUID owner, RuleLoader rules,
                        CodexAppServer server, boolean advice, ConcurrentLinkedQueue<JsonNode> requests) {
        String digest() throws IOException {
            return rules.snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        }

        String send(String digest) throws IOException, InterruptedException {
            boolean search = advice && ResearchPrompt.requiresAdviceSearch(1);
            var prompt = advice ? ResearchPrompt.prepare(rules.requiringDigest(digest), 1, search) : null;
            try (var agent = SyntheticDiscussion.bind(accounts, owner, state, UUID.randomUUID(), rules, server, search)) {
                return advice ? StudioAdvice.viaCodex(prompt, INPUT, search, agent, ignored -> {})
                        : agent.run(1, INPUT, Duration.ofSeconds(30), ignored -> {}, digest);
            }
        }

        void rejected(String digest) {
            var failure = assertThrows(IOException.class, () -> send(digest));
            assertTrue(failure.getMessage().contains("规范"), failure::getMessage);
            if (!advice) assertEquals(ResearchAgent.Delivery.REJECTED,
                    assertInstanceOf(ResearchAgent.RoundFailure.class, failure).delivery());
            assertTrue(requests.isEmpty(), "A stale rule preview reached the native provider");
        }
    }

    @ParameterizedTest(name = "step-one advice = {0}")
    @ValueSource(booleans = {true, false})
    void onlyFreshlyApprovedLinesReachTheNativeProvider(boolean advice, @TempDir Path home) throws Exception {
        Path bundled = library(home.resolve("math_research_public"));
        Path local = library(home.resolve("private-fixture"));
        Path profile = home.resolve("profile");
        var selection = new RuleSelection(home, profile);
        var rules = RuleLoader.selected(home, profile);
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("synthetic-rule-owner");
        accounts.login(owner);
        accounts.select(owner);
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        try {
            CodexRoundProbeTest.runLocal(home.resolve("native"), accounts.accessToken(owner), advice, exchange -> {
                try (exchange) {
                    requests.add(JSON.readTree(exchange.getRequestBody()));
                    // Revocation after dispatch cannot recall the request. Discussions mark its result for review.
                    if (!advice) selection.revoke(FILE);
                    CodexRoundProbeTest.stream(exchange, response(advice));
                }
            }, server -> {
                var desk = new Desk(profile.resolve("state"), accounts, owner, rules, server, advice, requests);
                String publicDigest = desk.digest();
                Files.writeString(bundled, "REPLACED_PUBLIC_RULE");
                desk.rejected(publicDigest);
                Files.writeString(bundled, ORIGINAL);
                assertEquals(publicDigest, desk.digest());

                // Identical manifest, relative filename and bytes. Only the private selection is excerpted.
                selection.choosePrivate(local.getParent());
                selection.approve(selection.preview(FILE, "2"));
                String privateDigest = desk.digest();
                assertNotEquals(publicDigest, privateDigest);
                desk.rejected(publicDigest);
                selection.useBundled();
                desk.rejected(privateDigest);
                selection.choosePrivate(local.getParent());
                desk.rejected(privateDigest);
                selection.approve(selection.preview(FILE, "2"));
                var stale = selection.preview(FILE, "2");
                Files.writeString(local, ORIGINAL.replace("UNSELECTED_CONTEXT", "CHANGED_CONTEXT"));
                assertThrows(IOException.class, () -> selection.approve(stale));
                desk.rejected(privateDigest);
                selection.approve(selection.preview(FILE, "2"));
                String revised = desk.digest();
                assertNotEquals(privateDigest, revised);
                desk.rejected(privateDigest);
                selection.revoke(FILE);
                desk.rejected(revised);
                Files.writeString(local, "CHANGED_CONTEXT\n" + APPROVED + "\nUNSELECTED_TAIL");
                selection.approve(selection.preview(FILE, "2"));
                desk.rejected(revised);

                String current = desk.digest();
                String answer = desk.send(current);
                assertTrue(answer.contains("SYNTHETIC_REPLY"));
                if (!advice) assertTrue(answer.contains("当前无法核对所选规范"));
                assertEquals(1, requests.size());
                checkRequest(requests.remove(), advice, owner, current);
            });
        } finally {
            accounts.disconnect();
        }
    }

    private static void checkRequest(JsonNode request, boolean advice, UUID owner, String digest) {
        assertFalse(request.path("store").asBoolean(true));
        assertFalse(request.hasNonNull("previous_response_id") || request.hasNonNull("conversation"));
        assertEquals(advice, request.path("tools").valueStream().anyMatch(t -> "web_search".equals(t.path("type").asText())));
        assertFalse(request.path("tools").valueStream().anyMatch(t -> "research_tools".equals(t.path("name").asText())));
        var input = request.path("input");
        assertEquals("user", input.get(input.size() - 1).path("role").asText());
        String question = input.get(input.size() - 1).at("/content/0/text").textValue();
        assertTrue(question.endsWith(INPUT));
        if (advice) {
            assertEquals("developer", input.get(0).path("role").asText());
            assertEquals(INPUT, question);
        }
        String instructions = advice ? input.get(0).at("/content/0/text").textValue() : question;
        assertTrue(instructions.contains("\n--- 已核准摘录 ---\n" + APPROVED + "\n"));
        String wire = request.toString();
        assertEquals(wire.indexOf(APPROVED), wire.lastIndexOf(APPROVED));
        for (String forbidden : List.of(FILE, "private-fixture", "UNSELECTED_CONTEXT", "UNSELECTED_TAIL",
                "CHANGED_CONTEXT", "OLD_EXCERPT", "REPLACED_PUBLIC_RULE", "synthetic-rule-owner",
                owner.toString(), digest, "codex-home")) assertFalse(wire.contains(forbidden));
    }

    private static String response(boolean search) {
        String page = search ? """
                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"web_search_call","id":"ws","status":"completed","action":{"type":"open_page","url":"https://example.org/trees"}}}

                """ : "";
        return """
                data: {"type":"response.created","response":{"id":"r","status":"in_progress"}}

                %sdata: {"type":"response.output_item.done","output_index":%d,"item":{"type":"message","id":"msg","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"SYNTHETIC_REPLY"}]}}

                data: {"type":"response.completed","response":{"id":"r","status":"completed","output":[]}}

                """.formatted(page, search ? 1 : 0);
    }
}
