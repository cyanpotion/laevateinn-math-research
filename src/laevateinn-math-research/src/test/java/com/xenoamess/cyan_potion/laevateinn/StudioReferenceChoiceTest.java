package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Restore a local step-six decision and exercise the same controls as desktop input. */
@Timeout(90)
final class StudioReferenceChoiceTest {
    private static final String RETRY = "desk_reference_retry", NEXT = "desk_reference_next";
    private static final Path RULES = Path.of("math_research_public");
    private static final String GAP = "引用核验缺少可核对的网页来源，未采纳本轮答复。请重新检索并核对公开原文。";
    private static final String ADVICE = "换一个公开来源，逐页核实定义。";

    @TempDir Path home;

    private static ResearchRun waiting(Notebook book, String title) throws IOException {
        var topic = book.topics().add(title, "Count the edges in " + title + ".");
        String id = book.startReviewed(topic, "", 5, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, title, "A tree is connected [1].\n\n# References\n[1] A. Example. Trees. 2025.");
        String revision = Stage.revisionOf(book, id);
        // Skip the optional prior review so the next request is for the citation audit itself.
        var run = ResearchRun.start(id, 5, 5);
        while (run.status() == Status.READY) {
            var sent = run.dispatch(revision, "review");
            run = sent.finish(sent.pending().id(), StepReport.unverified(revision, "未审稿"));
        }
        run = run.skip();
        var rules = new RuleLoader(RULES).snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        for (int n = 1; n <= 3; n++) {
            var sent = run.dispatch(revision, rules, ResearchRun.CallIds.random());
            var report = n < 3 ? StepReport.localRetry(revision, GAP)
                    : new StepReport(revision, GAP, StepReport.Meaning.BLOCKED, GAP,
                    List.of(GAP, ResearchRun.REFERENCE_CHOICE + "同版连续 3 次未取得可核对的原文。"), List.of(), 2);
            run = sent.finish(sent.pending().id(), report);
        }
        assertTrue(run.awaitingReferenceChoice());
        return book.saveRun(id, run);
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst()
                .orElseThrow(() -> new AssertionError(id + " on " + room.screen + " · " + room.message));
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void click(ResearchSession room, String id) {
        var at = point(room, id);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
        room.nativeRelease(at.path("x").asInt(), at.path("y").asInt());
        room.tick();
    }

    private static void rejectAutomation(ResearchSession room, String id) {
        var at = point(room, id);
        assertTrue(room.state().path("controls").valueStream().anyMatch(c ->
                id.equals(c.path("id").textValue()) && c.path("nativeOnly").asBoolean()));
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
    }

    private static void open(ResearchSession room, ResearchRun saved) {
        click(room, "library");
        int index = room.papers.stream().map(p -> p.id()).toList().indexOf(saved.id());
        click(room, "book_" + index);
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertEquals(saved, room.run);
        assertFalse(room.automating());
    }

    @Test void restartAndSwitchingPapersNeverChooseOrMarkUnverifiedReferencesAsPassed() throws Exception {
        Path profile = home.resolve("profile");
        ResearchRun first, other;
        try (var room = new ResearchSession(home, profile, false)) {
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            first = waiting(room.notebook, "Trees");
            other = waiting(room.notebook, "Paths");
            open(room, first);
            assertTrue(room.state().path("deskReferenceChoice").asBoolean());
            click(room, "research_record");
            assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
            assertTrue(StudioResearch.guidance(room.run, false, true).contains("研究对话"));
            assertFalse(room.state().path("controls").toString().contains("manual_review"));
            click(room, "reader_close");
            assertEquals(first, room.run);
            assertTrue(room.state().path("deskReferenceChoice").asBoolean());
            rejectAutomation(room, RETRY);
            rejectAutomation(room, NEXT);
            room.nativeCapture(() -> fail("Private desk screenshots must bypass native capture"));
            var mask = room.screenshot();
            click(room, "desk_input");
            room.chatText(ADVICE);
            rejectAutomation(room, "desk_send");
            room.execute("ui_key", JSON.createObjectNode().put("key", "ENTER"));
            assertEquals(first, room.run);
            assertFalse(room.state().toString().contains(ADVICE));
            assertArrayEquals(mask, room.screenshot());
            open(room, other);
            assertEquals(first, room.notebook.run(first.id()).orElseThrow());
            assertTrue(room.run.instructions().isEmpty());
        }
        ResearchRun accepted;
        try (var room = new ResearchSession(home, profile, false)) {
            open(room, first);
            assertTrue(room.run.awaitingReferenceChoice());
            click(room, NEXT);
            accepted = room.notebook.run(first.id()).orElseThrow();
            assertEquals(first.acceptUnverifiedReferences(), accepted);
            assertFalse(room.state().path("deskReferenceChoice").asBoolean());
            assertEquals(7, accepted.step());
            assertTrue(accepted.acceptedUnverifiedReferences());
            var skip = accepted.history().getLast();
            assertEquals(Action.SKIP, skip.action());
            assertEquals(6, skip.step());
            assertEquals(first.gaps(), skip.gaps());
            assertNull(skip.report());
            assertEquals(Stage.revisionOf(room.notebook, first.id()), skip.referenceChoiceRevision());
            assertEquals(first.total(), accepted.total());
            assertEquals(other, room.notebook.run(other.id()).orElseThrow());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            open(room, accepted);
            open(room, other);
            assertTrue(room.run.awaitingReferenceChoice());
            rejectAutomation(room, NEXT);
        }
    }

    @Test void aNewEditionCannotInheritAnOldChoiceToSkipVerification() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            var old = waiting(room.notebook, "Trees");
            open(room, old);
            room.notebook.saveDraft(old.id(), 1, "Trees", "An updated manuscript.");
            click(room, NEXT);
            assertEquals(old, room.notebook.run(old.id()).orElseThrow());
            assertTrue(room.run.awaitingReferenceChoice());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void retryOrFreeTextResumesExactlyOnceOnTheSelectedPaper(boolean withAdvice) throws Exception {
        var profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        var loader = new RuleLoader(RULES);
        for (var snapshot : List.of(loader.snapshot(4, RuleLoader.Role.COORDINATOR),
                loader.snapshot(6, RuleLoader.Role.COORDINATOR), loader.snapshot(6, RuleLoader.Role.INDEPENDENT))) {
            for (var path : snapshot.paths()) {
                Files.createDirectories(rules.resolve(path).getParent());
                if (!Files.exists(rules.resolve(path))) Files.copy(RULES.resolve(path), rules.resolve(path));
            }
        }
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()).path("input").toString());
                // A retry still lacks sources. The new instruction instead leads to a different decision.
                var reply = withAdvice ? """
                        {"status":"BLOCKED","summary":"是否提供私人资料？","quote":"是否提供私人资料？",
                         "gaps":["是否提供私人资料？"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
                        """ : "这次仍然未取得可核对的原文。";
                var event = JSON.createObjectNode().put("type", "response.completed");
                var output = event.putObject("response").put("status", "completed").putArray("output");
                var sources = output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources");
                if (withAdvice) sources.addObject().put("type", "url").put("url", "https://example.test/article");
                output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                        .putArray("content").addObject().put("type", "output_text").put("text", reply);
                byte[] bytes = ("data: " + event + "\n\n").getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
            try (var room = new ResearchSession(home, profile, true, advisor)) {
                room.nativeEditor();
                room.accounts.refresh.close();
                room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
                StudioUsageNotice.remember(profile);
                advisor.login(advisor.addAccount("本机合成账号"));
                assertTrue(advisor.followPriority());
                advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
                advisor.select("gpt-6-astra", "xhigh");
                var first = waiting(room.notebook, "Trees");
                var other = waiting(room.notebook, "Cycles");
                open(room, first);
                click(room, "desk_input");
                room.chatText(ADVICE);
                rejectAutomation(room, "desk_send");
                assertTrue(requests.isEmpty());
                click(room, withAdvice ? "desk_send" : RETRY);
                while (room.automating()) {
                    room.tick();
                    Thread.sleep(10);
                }
                room.tick();
                var saved = room.notebook.run(first.id()).orElseThrow();
                assertEquals(1, requests.size(), () -> room.message + " " + room.automationLine()
                        + " " + saved.status() + " " + saved.history().getLast().action());
                assertEquals(withAdvice, requests.getFirst().contains(ADVICE));
                assertEquals(withAdvice ? "" : ADVICE, room.conversation.current(room).composer.text());
                assertEquals(withAdvice ? List.of(ADVICE) : List.of(),
                        saved.instructions().stream().map(ResearchRun.Instruction::text).toList());
                assertEquals(6, saved.step());
                assertEquals(first.total() + 1, saved.total());
                assertEquals(!withAdvice, saved.awaitingReferenceChoice());
                assertFalse(saved.acceptedUnverifiedReferences());
                assertEquals(1, saved.history().stream().filter(ResearchRun::retriedReferences).count());
                assertEquals(other, room.notebook.run(other.id()).orElseThrow());
            }
        } finally {
            server.stop(0);
        }
    }
}
