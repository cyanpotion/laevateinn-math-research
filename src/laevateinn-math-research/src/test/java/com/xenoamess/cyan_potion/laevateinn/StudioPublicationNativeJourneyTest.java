package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Desktop input on a headless canvas, with bundled Codex and a synthetic loopback model endpoint. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
class StudioPublicationNativeJourneyTest {
    private static final String QUESTION = "请检查英文摘要。";
    private static final String CORRECTION = "先只检查题名。\n请保留作者原来的拼写。";
    private static final String ANSWER = "{\"reply\":\"这次只检查题名，保留原来的拼写。\"}";
    private static final String FOLLOW_UP = "接着上次讨论，下一步呢？";
    private static final String SECOND = "{\"reply\":\"现在可以一起核对摘要。\"}";
    private static final String PREVIEW = "修改前的临时片段。";

    private enum Desk { JOURNAL, PREPRINT }

    private static JsonNode button(ResearchSession s, String id) {
        return s.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private static void click(ResearchSession s, String id) {
        var button = button(s, id);
        assertNotNull(button, () -> id + " · " + s.message);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        if (id.equals("steer") || id.endsWith("_ask") || id.equals("approval_confirm")) {
            assertTrue(button.path("nativeOnly").asBoolean(), id);
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", at));
        }
        assertTrue(s.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private static void await(ResearchSession s, BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            Thread.sleep(5);
            s.tick();
        }
    }

    private static void open(ResearchSession s, Desk desk) throws InterruptedException {
        click(s, desk == Desk.JOURNAL ? "help_submit" : "preprint_open");
        await(s, () -> s.progress.isEmpty());
        if (desk == Desk.PREPRINT && s.form.showing()) click(s, "form_cancel");
        assertTrue(desk == Desk.JOURNAL ? s.submissionOpen() : s.preprintOpen(), s.message);
    }

    private static List<Entry> history(ResearchSession s, Desk desk) throws IOException {
        var root = s.installation();
        var collection = s.notebook.collection();
        String id = s.paper.id();
        return (desk == Desk.JOURNAL ? SubmissionHistory.read(root, collection, id)
                : SubmissionHistory.readPreprints(root, collection, id)).entries();
    }

    private static void type(ResearchSession s, String text) {
        assertTrue(s.form.showing(), s.message);
        s.chatText(text);
        click(s, "form_confirm");
        assertFalse(s.form.showing());
    }

    private static void partial(ResearchSession s, HttpExchange post) throws Exception {
        CodexRoundProbeTest.stream(post, """
                data: {"type":"response.created","response":{"id":"resp_old","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_old","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_old","output_index":0,"content_index":0,"delta":"{\\"reply\\":\\"%s"}

                """.formatted(PREVIEW));
        await(s, () -> s.publicationPartial().contains(PREVIEW) || s.progress.isEmpty());
        assertEquals(PREVIEW, StudioPublicationTimeline.streamingReply(s.publicationPartial()));
        assertFalse(s.state().toString().contains(PREVIEW));
    }

    private static void verifyHistory(String prompt, Desk desk) throws IOException {
        String key = desk == Desk.JOURNAL ? "本篇投稿历史" : "本篇预印本历史";
        var previous = JSON.readTree(prompt.split(key + "\n", 2)[1].lines().findFirst().orElseThrow());
        assertEquals(List.of("PLAYER", "STEERING", "STEERED", "CODEX"),
                previous.valueStream().map(row -> row.path("role").textValue()).toList());
        assertEquals(QUESTION, previous.get(0).path("text").textValue());
        assertEquals(CORRECTION, previous.get(1).path("text").textValue());
        assertEquals(ANSWER, previous.get(3).path("text").textValue());
    }

    private static void exchange(ResearchSession s, Desk desk, String question, String reply, boolean steer)
            throws Exception {
        var owner = s.advisor.selectedAccount().orElseThrow();
        var accounts = SyntheticAccounts.restore(s.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var posts = new LinkedBlockingQueue<HttpExchange>();
        var root = Files.createTempDirectory(s.installation(), "codex-");
        String rules = s.language.researchInstructions(desk == Desk.JOURNAL
                ? StudioSubmissionThread.INSTRUCTIONS : StudioPreprintThread.INSTRUCTIONS);
        String token = accounts.accessToken(owner);
        var approved = new AtomicReference<String>();
        CodexRoundProbeTest.runLocal(root, token, posts::add, server -> {
            StudioChatTransport.Codex fixture = (id, state, request, choice, search) -> {
                assertEquals(owner, id);
                assertFalse(search);
                return SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                        new RuleLoader(root.resolve("unused")), server);
            };
            s.publicationModel = room -> {
                var model = StudioSubmissionModel.prepare(room);
                return new StudioPublicationTurn.Channel(model.label(), (instructions, prompt, delta) -> {
                    approved.set(prompt);
                    return model.send(instructions, prompt, delta, fixture);
                }, model::canSteer, model::steer);
            };
            boolean firstUse = history(s, desk).isEmpty();
            click(s, desk == Desk.JOURNAL ? "submit_ask" : "preprint_ask");
            type(s, question);
            await(s, () -> s.publicationTurn != null || s.progress.isEmpty());
            assertEquals(firstUse, s.approval.showing(), s.message);
            if (firstUse) {
                assertNull(approved.get());
                assertTrue(posts.isEmpty());
                click(s, "approval_confirm");
            }
            try (var first = posts.poll(10, TimeUnit.SECONDS)) {
                assertNotNull(first, s.message);
                var request = JSON.readTree(first.getRequestBody());
                String prompt = approved.get();
                assertNotNull(prompt);
                CodexRoundProbeTest.checkRequest(root, request, rules, prompt);
                assertTrue(prompt.endsWith(question));
                assertFalse(request.hasNonNull("previous_response_id") || request.hasNonNull("conversation"));
                for (String hidden : List.of(token, owner.toString(), s.paper.id(), "private-", PREVIEW))
                    assertFalse(request.toString().contains(hidden));
                String stream = CodexWebSearchProbeTest.chatResponse(reply, null, null);
                if (steer) {
                    partial(s, first);
                    click(s, "steer");
                    type(s, CORRECTION);
                    // Keep the first stream open until native Codex has sent the revised request.
                    try (var revised = posts.poll(10, TimeUnit.SECONDS)) {
                        assertNotNull(revised);
                        CodexRoundProbeTest.checkRequest(root, JSON.readTree(revised.getRequestBody()),
                                rules, prompt, CORRECTION);
                        int end = stream.lastIndexOf("data:", stream.indexOf("\"response.output_item.done\""));
                        CodexRoundProbeTest.stream(revised, stream.substring(0, end));
                        String updated = JSON.readTree(reply).path("reply").textValue();
                        await(s, () -> s.publicationPartial().contains(updated) || s.progress.isEmpty());
                        assertEquals(updated, StudioPublicationTimeline.streamingReply(s.publicationPartial()));
                        assertFalse(s.publicationPartial().contains(PREVIEW));
                        revised.getResponseBody().write(stream.substring(end).getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    verifyHistory(prompt, desk);
                    CodexRoundProbeTest.stream(first, stream);
                }
            }
            await(s, () -> s.progress.isEmpty());
            assertFalse(server.connected());
            assertTrue(posts.isEmpty());
            assertNull(button(s, "steer"));
            assertNull(s.publicationTurn);
            assertEquals(reply, history(s, desk).getLast().text(), s.message);
        });
    }

    @ParameterizedTest @EnumSource(Desk.class)
    void steerBeforeCompletionAndReopenToContinueWithOnlyTheVerifiedHistory(Desk desk, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var s = new ResearchSession(home, profile, false, advisor)) {
            s.nativeEditor();
            s.accounts.refresh.close();
            advisor.login(advisor.addAccount("private-alias"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
            advisor.select("gpt-5.4", "high");
            var book = s.notebook;
            String id = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
            book.store().saveDraft(id, "private-source", PaperPdf.draft("Trees", "private-pdf"));
            for (String key : List.of("library", "book_0", "research_record")) click(s, key);

            open(s, desk);
            byte[] masked = s.screenshot();
            exchange(s, desk, QUESTION, ANSWER, true);
            var first = history(s, desk);
            assertEquals(List.of("PLAYER", "STEERING", "STEERED", "CODEX"), first.stream().map(Entry::kind).toList());
            assertEquals(CORRECTION, first.get(1).text());
            click(s, "report_close");
            open(s, desk);
            exchange(s, desk, FOLLOW_UP, SECOND, false);
            var saved = history(s, desk);
            assertEquals(first, saved.subList(0, first.size()));
            assertEquals(List.of(FOLLOW_UP, SECOND), saved.stream().skip(first.size()).map(Entry::text).toList());
            assertTrue(history(s, desk == Desk.JOURNAL ? Desk.PREPRINT : Desk.JOURNAL).isEmpty());
            assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
            assertFalse(Files.exists(profile.resolve("publications")));
            assertArrayEquals(masked, s.screenshot());
            assertFalse(s.state().toString().contains(FOLLOW_UP));
        }
    }
}
