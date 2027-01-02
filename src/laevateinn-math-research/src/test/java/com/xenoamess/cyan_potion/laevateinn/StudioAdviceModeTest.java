package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioAdviceModeTest {
    private static final String MATERIAL = "Count the edges of a singleton tree.";
    private static final String RULE = "Check the boundary case.";
    private static final String ANSWER = "No edges. See https://example.org/text-only";
    private static final String OPEN = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w"}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"w","status":"completed","action":{"type":"open_page","url":"https://example.org/trees"}}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w","action":{"type":"openPage","url":"https://example.org/trees"}}}}
            """;
    private record Request(String authorization, JsonNode body, boolean registered) {}
    private record Preview(String title, Consumer<String> submit) {}
    @TempDir Path home;
    private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
    private final SyntheticCodexCheck codex = new SyntheticCodexCheck();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;
    private DiscussionLedger ledger;

    @BeforeEach void rules() throws IOException {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["trees.md"],"2":["trees.md"],
                 "6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"Coordinator","independent":"Blind"}}}
                """);
        Files.writeString(rules.resolve("trees.md"), RULE);
        Files.writeString(rules.resolve("REFERENCE_AUDIT_PROMPT.md"), "## Coordinator\n" + RULE + "\n## Blind\nBlind only");
        Files.writeString(rules.resolve("REFERENCE_AUDIT.md"), "Check citations.");
        Files.writeString(rules.resolve("REFERENCE_AUDIT_TEMPLATE.md"), "Blank form");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void open(Mode mode, String response) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Question omitted by the author");
        String paper = book.startReviewed(card, "", 10, Notebook.Harness.valueOf(mode.name())).id();
        ledger = new DiscussionLedger(profile);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody()), ledger.pending(owner, paper).isPresent()));
                byte[] body = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"%s"}]}]}}

                        """.formatted(response).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select("chosen", "high");
        for (String id : List.of("library", "book_0", "paper_tools", "manuscript")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
        }
        assertEquals(mode, room.activePaperMode);
        room.execution.save(StudioExecution.Feature.RESEARCH, mode == Mode.DIRECT ? Mode.CODEX : Mode.DIRECT);
    }

    private void pressNative(String id) throws Exception {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    private void submit(String id, String route) throws Exception {
        var previews = new ArrayDeque<Preview>();
        room.editor = (title, initial, accept) -> previews.add(new Preview(title, accept));
        pressNative(id);
        assertEquals(1, previews.size(), () -> room.message);
        var preview = previews.remove();
        assertTrue(preview.title().contains(route), preview::title);
        assertTrue(requests.isEmpty());
        var before = room.run;
        preview.submit().accept(MATERIAL);
        assertTrue(room.approval.showing());
        assertFalse(StudioUsageNotice.known(room.profile));
        assertFalse(room.researchInProgress());
        assertTrue(ledger.pending(owner, room.paper.id()).isEmpty());
        assertTrue(requests.isEmpty());
        pressNative("approval_confirm");
        assertTrue(StudioUsageNotice.known(room.profile));
        assertFalse(room.approval.showing());
        while (room.researchInProgress()) {
            Thread.sleep(5);
            room.tick();
            assertFalse(room.canSteer());
        }
        assertEquals(ResearchSession.Screen.REPLY, room.screen, room.message);
        assertEquals(before, room.notebook.run(before.id()).orElseThrow());
    }

    @Test void directDiscussionRegistersOneUnsearchedRequestEvenAtStepOne() throws Exception {
        open(Mode.DIRECT, ANSWER);
        assertFalse(room.codex.installed());
        submit("codex", "Responses 直连");
        assertEquals(1, requests.size(), () -> room.message);
        var request = requests.remove();
        assertTrue(request.registered());
        assertEquals("Bearer synthetic-" + owner, request.authorization());
        assertEquals("chosen", request.body().path("model").asText());
        StudioDialogueTest.assertInteractiveTools(request.body(), false, false);
        assertEquals(MATERIAL, request.body().at("/input/0/content").textValue());
        assertTrue(request.body().path("instructions").asText().contains(RULE));
        assertTrue(ledger.pending(owner, room.paper.id()).isEmpty());
        assertTrue(room.reply.contains(ANSWER), () -> room.message);
        assertTrue(room.canAdopt());
    }

    @Test void anIncompleteDraftFromACompletedDiscussionCannotBeAdoptedOrLeftPending() throws Exception {
        open(Mode.DIRECT, "<<<DRAFT>>>");
        submit("codex", "Responses 直连");
        assertEquals(1, requests.size());
        assertTrue(requests.remove().registered());
        assertTrue(ledger.pending(owner, room.paper.id()).isEmpty());
        assertTrue(room.message.contains("缺少结束标记"), () -> room.message);
        assertFalse(room.canAdopt());
    }

    @Test void invalidCodexCannotSendAdviceThroughTheNewDirectPreference() throws Exception {
        open(Mode.CODEX, ANSWER);
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        Files.writeString(bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"), "fixture");
        submit("discuss", "Codex");
        assertTrue(requests.isEmpty());
        assertTrue(ledger.pending(owner, room.paper.id()).isEmpty());
        assertFalse(room.canAdopt());
        assertFalse(room.reply.contains(ANSWER));
    }

    private String viaCodex(int step, String evidence) throws Exception {
        boolean search = ResearchPrompt.requiresAdviceSearch(step);
        var accounts = SyntheticAccounts.open(home.resolve("profile"));
        var id = accounts.add("合成账号");
        accounts.login(id);
        accounts.select(id);
        var rules = RuleLoader.selected(home, home.resolve("profile"));
        var prompt = ResearchPrompt.prepare(rules, step, search);
        codex.events = evidence + """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"%s"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(ANSWER);
        try (var agent = codex.bindRequest(accounts, id, home.resolve("unused"), home.resolve("state"),
                UUID.randomUUID(), rules, "chosen", "high", search, ignored -> {})) {
            return StudioAdvice.viaCodex(prompt, MATERIAL, search, agent, ignored -> {});
        }
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 6})
    void codexAdviceUsesAPersistentThreadAndSearchesForOpeningAndJournals(int step) throws Exception {
        boolean search = step == 1 || step == 2;
        String answer = viaCodex(step, search ? OPEN : "");
        assertTrue(answer.contains(ANSWER));
        var thread = codex.pipe.sent(0).path("params");
        assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
        assertEquals(search, thread.path("experimentalRawEvents").asBoolean());
        String instructions = thread.path("baseInstructions").asText();
        assertTrue(instructions.contains(RULE));
        assertFalse(instructions.contains("Blind only"));
        assertEquals(search, instructions.contains("web_search"));
        assertEquals(search, instructions.contains("open_page"));
        assertEquals(MATERIAL, codex.pipe.sent(1).at("/params/input/0/text").textValue());
        assertFalse(codex.pipe.isAlive());
    }

    @Test void aLinkInTheAnswerCannotReplaceOpeningThePage() {
        assertThrows(StudioConsent.Unavailable.class, () -> viaCodex(1, ""));
        assertNotNull(codex.pipe);
        assertFalse(codex.pipe.isAlive());
    }
}
