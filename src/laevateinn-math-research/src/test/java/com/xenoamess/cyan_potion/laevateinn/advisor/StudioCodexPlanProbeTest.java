package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpHandler;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Capture the native Responses body from the approved plan check after another login's paper discussion. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class StudioCodexPlanProbeTest {
    private static final String DRAFT = "Private draft on a singleton tree.";
    private static final String HISTORY = "先前讨论中的未核对提案";
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();

    private HttpHandler answer(UUID owner, String id, String text) {
        return exchange -> {
            try (exchange) {
                // Check ownership without retaining or logging the authorization header.
                if (!("Bearer synthetic-" + owner).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                requests.add(new ObjectMapper().readTree(exchange.getRequestBody()));
                stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                        data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_%1$s","role":"assistant","phase":"final_answer","content":[]}}

                        data: {"type":"response.output_text.delta","item_id":"msg_%1$s","output_index":0,"content_index":0,"delta":"%2$s"}

                        data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_%1$s","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"%2$s"}]}}

                        data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[],"usage":{"input_tokens":17,"output_tokens":5,"total_tokens":22}}}

                        """.formatted(id, text));
            }
        };
    }

    @Test void freshNativePlanCheckReceivesTwelveWithoutPaperRulesOrPriorLoginHistory(@TempDir Path home)
            throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["paper.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "PRIVATE_RESEARCH_GUIDANCE");
        Files.writeString(rules.resolve("paper.md"), "Check the boundary case.");
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "");
        book.saveDraft(paper.id(), 0, "Trees", DRAFT);
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("check-private");
        var prior = accounts.add("author-private");
        accounts.login(owner);
        accounts.login(prior);
        accounts.select(prior);
        runLocal(home.resolve("prior"), accounts.accessToken(prior), answer(prior, "prior", HISTORY), server -> {
            try (var agent = SyntheticDiscussion.bind(accounts, prior, profile.resolve("discussions"),
                    UUID.randomUUID(), book.rules(), server)) {
                var draft = book.draft(paper.id()).orElseThrow().body();
                assertTrue(agent.run(1, draft, Duration.ofSeconds(30), ignored -> {}).endsWith(HISTORY));
            }
        });
        assertEquals(1, requests.size());
        var earlier = requests.remove();
        assertTrue(earlier.path("input").toString().contains(DRAFT));
        assertTrue(earlier.path("input").toString().contains("PRIVATE_RESEARCH_GUIDANCE"));
        String previousSession = earlier.path("prompt_cache_key").textValue();
        assertNotNull(previousSession);

        accounts.select(owner);
        var network = new NetworkProxy(profile);
        network.save("直连");
        Path executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        Path checks = profile.resolve("codex-checks");
        runLocal(home.resolve("check"), accounts.accessToken(owner), answer(owner, "check", "12"), server -> {
            var client = LoopbackResponses.open(0);
            Advisor.CodexFactory factory = (roster, id, binary, state, request, loader, model, effort, release) -> {
                assertEquals(owner, id);
                assertEquals(executable, binary);
                assertEquals(checks.resolve(owner.toString()), state);
                assertEquals("gpt-5.4", model);
                assertEquals("high", effort);
                return assertDoesNotThrow(() -> SyntheticDiscussion.bind(roster, id, state, request, loader, server));
            };
            try (var advisor = new Advisor(book.rules(), accounts,
                    id -> new AdvisorService.Registered(accounts, id, client), false, factory)) {
                assertTrue(advisor.followPriority());
                var approved = advisor.profiles().getFirst();
                advisor.seedModels(approved, List.of(new Model("gpt-5.4", "Test", List.of("high"))));
                advisor.select("gpt-5.4", "high");
                assertTrue(advisor.checkCodexPlan(approved, advisor.resolveChoice(null), executable, checks, network));
            }
        });
        assertEquals(1, requests.size());
        var check = requests.remove();
        assertFalse(check.hasNonNull("previous_response_id") || check.hasNonNull("conversation"));
        String wire = check.toString();
        for (String hidden : List.of(DRAFT, HISTORY, "PRIVATE_RESEARCH_GUIDANCE", previousSession,
                "resp_prior", "msg_prior", "check-private", "author-private", "synthetic-", "same@example.test",
                owner.toString(), prior.toString(), paper.id())) assertFalse(wire.contains(hidden));
        checkRequest(home, check, "只回答一个整数。", "只回答一个整数。三行四列共有多少格？");
    }
}
