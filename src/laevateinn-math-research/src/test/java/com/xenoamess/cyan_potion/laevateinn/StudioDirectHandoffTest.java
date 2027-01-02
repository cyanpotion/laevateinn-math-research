package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.RenderingHints;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two synthetic registrations, a pinned direct paper and a loopback Responses service. */
@Timeout(60)
final class StudioDirectHandoffTest {
    private static final String QUESTION = "Count the edges of a singleton tree.";
    private static final String ANSWER = "There are no edges.";
    private record Request(String authorization, JsonNode body) {}

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst()
                .orElseThrow(() -> new AssertionError(id + " " + room.message));
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> room.message);
    }

    @Test void directDiscussionUsesTheNewLoginOnlyAfterNativeConfirmation(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).saveAll(StudioExecution.Mode.CODEX);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the opening conditions.");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges?");
        var paper = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        var roster = SyntheticAccounts.open(profile);
        var first = roster.add("甲");
        var next = roster.add("乙");
        roster.login(first);
        roster.login(next);
        roster.select(first);
        var consent = new StudioConsent(profile);
        var dialogs = new ArrayDeque<ResearchSession.Edit>();
        consent.request(roster::profiles, (title, text, accept) -> dialogs.add(accept), reason -> fail(reason),
                paper, "论文讨论", QUESTION, ignored -> {});
        dialogs.remove().accept(QUESTION);
        roster.markUsageLimited(first);
        roster.disconnect();

        var requests = new ConcurrentLinkedQueue<Request>();
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody())));
                byte[] body = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":"%s"}]}]}}

                        """.formatted(ANSWER).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        fixture.start();
        try (var room = new ResearchSession(home, profile, true,
                SyntheticAdvisor.remembered(home, profile, fixture.getAddress().getPort()))) {
            room.accounts.refresh.close();
            assertTrue(room.advisor.followPriority());
            assertEquals(next, room.advisor.selectedAccount().orElseThrow());
            room.advisor.seedModels(room.advisor.profiles().getLast(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            for (String id : List.of("library", "book_0"))
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
            assertFalse(room.codex.installed());
            assertEquals(StudioExecution.Mode.DIRECT, room.activePaperMode);
            var interrupted = new StudioHandoff.Discussion(first, room.notebook, room.paper, room.run,
                    QUESTION, "", "Partial reasoning.", true);
            room.accountUpdate(() -> room.handoff.stopped(interrupted));
            room.tick();
            for (String id : List.of("paper_tools", "research_record"))
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
            click(room, "transfer_open");
            assertTrue(room.handoff.showing(), room.message);
            assertDirectPreview(room);
            click(room, "transfer_cancel");
            assertEquals(first, consent.binding(paper));
            assertTrue(requests.isEmpty());
            for (var route : List.of(List.of("desk"), List.of("paper_tools", "research_record"))) {
                for (var id : route)
                    assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
                click(room, "auto_start");
                assertFalse(room.approval.showing());
                assertFalse(room.handoff.showing());
                assertEquals(first, consent.binding(paper));
                assertEquals(interrupted.run(), room.notebook.run(paper).orElseThrow());
                assertFalse(room.researchInProgress());
                assertTrue(requests.isEmpty());
            }
            click(room, "transfer_open");
            String changed = "Verify the singleton case under the revised rules.";
            Files.writeString(rules.resolve("opening.md"), changed);
            click(room, "transfer_confirm");
            assertFalse(room.researchInProgress());
            assertTrue(requests.isEmpty(), "A changed rule must not reach the new account without a fresh preview");
            assertEquals(first, consent.binding(paper));
            assertTrue(new DiscussionLedger(profile).pending(next, paper).isEmpty());

            click(room, "transfer_open");
            assertTrue(requests.isEmpty());
            click(room, "transfer_confirm");
            while (room.researchInProgress()) {
                Thread.sleep(5);
                room.tick();
            }
            assertEquals(next, consent.binding(paper));
            assertEquals(1, requests.size(), () -> room.message);
            var request = requests.remove();
            assertEquals("Bearer synthetic-" + next, request.authorization());
            assertEquals(3, request.body().path("tools").size());
            assertEquals("request_user_input_async", request.body().at("/tools/1/name").textValue());
            assertEquals("send_message_to_user_async", request.body().at("/tools/2/name").textValue());
            assertEquals("message_user", request.body().at("/tools/0/name").textValue());
            assertFalse(request.body().has("previous_response_id"));
            assertFalse(request.body().has("conversation"));
            assertFalse(request.body().toString().contains(first.toString()));
            assertEquals(1, request.body().path("input").size());
            var input = request.body().path("input").toString();
            assertTrue(input.contains(QUESTION) && input.contains("Partial reasoning."));
            assertFalse(input.contains("Responses 直连"));
            assertFalse(input.contains("内置公共规范"));
            assertTrue(request.body().path("instructions").asText().contains(changed));
            assertTrue(room.reply.contains(ANSWER), () -> room.message);
            assertTrue(new DiscussionLedger(profile).pending(next, paper).isEmpty());
            assertEquals(interrupted.run(), room.notebook.run(paper).orElseThrow());
        } finally {
            fixture.stop(0);
        }
    }

    private static void assertDirectPreview(ResearchSession room) throws Exception {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            String summary = StudioHandoff.DIRECT_SUMMARY;
            var rows = StudioTransferPanel.wrap(canvas.metrics(18), summary);
            assertEquals(2, rows.size(), rows::toString);
            assertTrue(rows.getFirst().contains("Responses 直连") && rows.getFirst().contains("不联网检索"));
            assertTrue(rows.getLast().contains("不可插话") && rows.getLast().contains("登记请求"));
            assertFalse(summary.contains("Codex"));
            new StudioTransferPanel("", "", "", summary, "", true).paint(canvas);
            assertArrayEquals(canvas.frame.getRGB(80, 229, 760, 60, null, 0, 760),
                    room.render().getRGB(80, 229, 760, 60, null, 0, 760));
        } finally {
            canvas.g.dispose();
        }
    }
}
