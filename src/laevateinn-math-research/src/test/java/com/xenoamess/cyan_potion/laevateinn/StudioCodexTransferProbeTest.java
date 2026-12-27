package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.stream;
import static org.junit.jupiter.api.Assertions.*;

/** Two independent native processes against loopback, without a game window or a real login. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class StudioCodexTransferProbeTest {
    private static final String QUESTION = "Count the edges of a tree.";
    private static final String STEER = "Check the singleton case.";
    private static final String PARTIAL = "先看一个顶点的树";
    private static final String ANSWER = "单个顶点没有边。";
    private static final Duration LIMIT = Duration.ofSeconds(30);

    @Test void manuallyApprovedTransferStartsANewSessionWithOnlyTheReviewedMaterial(@TempDir Path home)
            throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["paper.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Read only synthetic examples.");
        Files.writeString(rules.resolve("paper.md"), "ORIGINAL_GUIDANCE");
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", QUESTION).id(), "");
        var run = book.run(paper.id()).orElseThrow();
        var state = profile.resolve("discussions").resolve(paper.id());
        var ledger = new DiscussionLedger(profile);
        var accounts = SyntheticAccounts.open(profile);
        UUID first = accounts.add("first-private"), next = accounts.add("next-private");
        accounts.login(first);
        accounts.login(next);
        accounts.select(first);

        var consent = new StudioConsent(profile);
        var approvals = new ArrayList<ResearchSession.Edit>();
        var approved = new ArrayList<String>();
        consent.request(accounts::profiles, (title, text, accept) -> approvals.add(accept),
                ignored -> fail(), paper.id(), "讨论", QUESTION, approved::add);
        approvals.getFirst().accept(QUESTION);
        assertEquals(first, consent.binding(paper.id()));

        var requests = new LinkedBlockingQueue<HttpExchange>();
        var previews = new LinkedBlockingQueue<String>();
        var interrupted = new AtomicReference<StudioHandoff.Discussion>();
        var sessions = new ArrayList<String>();
        UUID initial = ledger.begin(first, paper.id());
        runLocal(home.resolve("first"), accounts.accessToken(first), requests::add, server -> {
            try (var agent = SyntheticDiscussion.bind(accounts, first, state, initial, book.rules(), server)) {
                var stopped = new FutureTask<>(() -> assertThrows(ResearchAgent.RoundFailure.class,
                        () -> agent.run(run.step(), approved.getFirst(), LIMIT, previews::add)));
                Thread.startVirtualThread(stopped);
                try (var original = requests.poll(10, TimeUnit.SECONDS)) {
                    var sent = read(original, first, sessions);
                    assertTrue(sent.getFirst().endsWith(QUESTION));
                    assertTrue(sent.getFirst().contains("ORIGINAL_GUIDANCE"));
                    stream(original, preview("first", PARTIAL));
                    String partial = previews.poll(10, TimeUnit.SECONDS);
                    assertEquals(PARTIAL, partial);
                    agent.steer(STEER);
                    try (var correction = requests.poll(10, TimeUnit.SECONDS)) {
                        assertEquals(List.of(sent.getFirst(), STEER), read(correction, first, sessions));
                        byte[] limit = """
                                {"error":{"type":"usage_limit_reached","message":"FIRST_DIAGNOSTIC","resets_at":4102444800}}
                                """.getBytes(StandardCharsets.UTF_8);
                        correction.getResponseHeaders().set("Content-Type", "application/json");
                        correction.sendResponseHeaders(429, limit.length);
                        correction.getResponseBody().write(limit);
                    }
                    var failure = stopped.get(10, TimeUnit.SECONDS);
                    assertTrue(failure.usageLimited());
                    assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
                    ledger.resolve(first, paper.id(), initial);
                    interrupted.set(new StudioHandoff.Discussion(first, book, paper, run, approved.getFirst(),
                            STEER + "\n", partial, failure.delivery() == ResearchAgent.Delivery.ACCEPTED));
                }
            }
        });
        assertTrue(requests.isEmpty() && previews.isEmpty());
        assertTrue(accounts.profiles().getFirst().usageLimited());
        assertThrows(IOException.class, () -> accounts.accessToken(first));
        assertEquals(first, consent.binding(paper.id()));

        assertTrue(interrupted.get().accepted());
        Files.writeString(rules.resolve("paper.md"), "CURRENT_GUIDANCE");
        accounts.select(next);
        var target = StudioConsent.previewAccount(accounts.profiles());
        String material = interrupted.get().material();
        OutboundMaterial.check(material, false);
        assertTrue(material.contains(QUESTION) && material.contains(STEER) && material.contains(PARTIAL));
        assertFalse(material.contains(first.toString()) || material.contains(initial.toString()));
        assertEquals(first, consent.binding(paper.id()));
        consent.handoff(paper.id(), first, target, accounts::profiles, () -> approved.add(material));
        assertEquals(List.of(QUESTION, material), approved);
        assertEquals(next, consent.binding(paper.id()));

        UUID resumed = ledger.begin(next, paper.id());
        assertNotEquals(initial, resumed);
        runLocal(home.resolve("next"), accounts.accessToken(next), requests::add, server -> {
            try (var agent = SyntheticDiscussion.bind(accounts, next, state, resumed, book.rules(), server)) {
                var result = new FutureTask<>(() -> agent.run(run.step(), approved.getLast(), LIMIT, previews::add));
                Thread.startVirtualThread(result);
                try (var exchange = requests.poll(10, TimeUnit.SECONDS)) {
                    var sent = read(exchange, next, sessions);
                    assertEquals(1, sent.size());
                    assertTrue(sent.getFirst().endsWith(material));
                    assertTrue(sent.getFirst().contains("CURRENT_GUIDANCE"));
                    assertFalse(sent.getFirst().contains("ORIGINAL_GUIDANCE"));
                    stream(exchange, preview("next", ANSWER) + """
                            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_next","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"%s"}]}}

                            data: {"type":"response.completed","response":{"id":"resp_next","status":"completed","output":[],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

                            """.formatted(ANSWER));
                }
                var answer = result.get(10, TimeUnit.SECONDS);
                assertTrue(answer.endsWith(ANSWER));
                assertFalse(answer.contains(PARTIAL));
                ledger.resolve(next, paper.id(), resumed);
            }
        });
        assertEquals(3, sessions.size());
        assertEquals(sessions.getFirst(), sessions.get(1));
        assertNotEquals(sessions.getFirst(), sessions.getLast());
        assertEquals(ANSWER, previews.poll());
        assertTrue(requests.isEmpty() && previews.isEmpty());
        assertEquals(run, book.run(paper.id()).orElseThrow());
        assertTrue(ledger.pending(first, paper.id()).isEmpty() && ledger.pending(next, paper.id()).isEmpty());
        assertTrue(accounts.profiles().getFirst().usageLimited());
        assertFalse(accounts.profiles().getLast().usageLimited());
    }

    private static List<String> read(HttpExchange exchange, UUID owner, List<String> sessions) throws IOException {
        assertNotNull(exchange);
        assertTrue(("Bearer synthetic-" + owner).equals(exchange.getRequestHeaders().getFirst("Authorization")));
        JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody());
        assertFalse(body.hasNonNull("previous_response_id") || body.hasNonNull("conversation"));
        assertFalse(body.path("store").asBoolean(true));
        String key = body.path("prompt_cache_key").textValue();
        assertNotNull(key);
        sessions.add(key);
        String wire = body.toString();
        if (!key.equals(sessions.getFirst())) assertFalse(wire.contains(sessions.getFirst()));
        for (var forbidden : List.of(owner.toString(), "first-private", "next-private", "synthetic-",
                "FIRST_DIAGNOSTIC", "same@example.test", "resp_first", "msg_first", "codex-home")) {
            assertFalse(wire.contains(forbidden));
        }
        var users = new ArrayList<String>();
        for (var item : body.path("input")) {
            if ("user".equals(item.path("role").textValue())) users.add(item.at("/content/0/text").textValue());
            else assertEquals("developer", item.path("role").textValue());
        }
        return users;
    }

    private static String preview(String id, String text) {
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_%1$s","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_%1$s","output_index":0,"content_index":0,"delta":"%2$s"}

                """.formatted(id, text);
    }
}
