package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class ManuscriptDeliveryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String MARKER = "@manuscript/main.tex";
    private static final String TITLE = "Weights on a finite path";
    private static final String BODY = """
            # Abstract
            We count the total weight of a path.

            # Introduction
            Give each of the $n$ vertices weight $\\frac{1}{n}$.

            Proof. Adding the vertex weights gives one.
            """.strip();

    private static ObjectNode proposal(int step) {
        var data = JSON.createObjectNode();
        var target = step == 5 ? data.put("clear", false).putObject("replacement") : data;
        if (step == 6) data.put("mode", "revise");
        target.put("title", TITLE).put("body", MARKER);
        return data;
    }

    @Test void theStageReceivesTheResolvedFileEvenForAnUnfinishedDraft(@TempDir Path profile) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add(TITLE, "What is the total weight?").id(), "stable", 1).id();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("The valid draft should not need a correction.");
            }
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                                String revision, boolean proofFiles) {
                assertTrue(message.instructions().contains(MARKER));
                return new ResearchPilot.Response("""
                        {"status":"INCOMPLETE","summary":"仍需核对。","quote":"仍需核对。","gaps":[],"data":%s}
                        """.formatted(proposal(1)), List.of(), null, BODY);
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            var run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            var draft = OpeningDraft.read(book, run, 1).orElseThrow();
            assertEquals(TITLE, draft.title());
            assertEquals(BODY, draft.body());
            assertTrue(book.store().open(id).versions().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void expandsOnlyTheSelectedEditorBodyOnTheDetachedAnswer(int step) throws IOException {
        var data = proposal(step);
        data.put("excerpt", MARKER);
        data.putObject("proofDraft").putObject("data").put("body", MARKER);
        var reply = StageReply.parse("""
                {"status":"INCOMPLETE","summary":"仍待核对。","quote":"仍待核对。","gaps":[],"data":%s}
                """.formatted(data), step, false);
        var detached = (ObjectNode) reply.data();
        ManuscriptDelivery.resolve(step, detached, BODY);
        String path = step == 5 ? "/replacement" : "";
        assertEquals(data, reply.data());
        ((ObjectNode) data.at(path)).put("body", BODY);
        assertEquals(data, detached);
        var article = ArticleSource.write(TITLE, detached.at(path + "/body").textValue());
        assertEquals(BODY, ArticleSource.read(article).orElseThrow().body());
        String prompt = ManuscriptDelivery.instruction(step);
        assertTrue(prompt.contains(MARKER));
        assertTrue(prompt.contains(step == 5 ? "data.replacement.body" : "data.body"));
        if (step == 6) assertTrue(prompt.contains("mode=\"revise\""));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void repairsUseOnlyTheCurrentSelectedSnapshot(int step) throws Exception {
        var request = new Message("Original.", "Evidence.");
        var mark = proposal(step);
        var previous = """
                {"status":"COMPLETE","summary":"修订完成。","quote":"修订完成。","gaps":[],"data":%s}
                """.formatted(mark);
        var fix = ManuscriptDelivery.forRepair(request, step, previous, BODY);
        assertTrue(fix.input().endsWith(BODY));
        assertTrue(fix.instructions().contains(step == 5 ? "data.replacement.body" : "data.body"));
        assertEquals(step == 3, fix.instructions().contains("保留原标记 " + MARKER));
        for (var unsafe : List.of("token=synthetic-example", "Author: Jane Smith",
                "C:\\Users\\test\\Desktop\\paper.tex", "token\\u003dexample")) {
            assertSame(request, ManuscriptDelivery.forRepair(request, step, previous, unsafe));
        }
        assertSame(request, ManuscriptDelivery.forRepair(request, step, previous.replace(MARKER, "Inline."), BODY));
        assertSame(request, ManuscriptDelivery.forRepair(request, step, previous, null));
        assertSame(request, ManuscriptDelivery.forRepair(request, step, "Broken " + MARKER, BODY));
        assertSame(request, ManuscriptDelivery.forRepair(request, 4, previous, BODY));
    }

    private static String authorAnswer(int step, String note, String title, String body) {
        var data = proposal(step);
        var edit = step == 5 ? (ObjectNode) data.get("replacement") : data;
        if (title == null) edit.remove("title");
        else edit.put("title", title);
        if (body == null) edit.remove("body");
        else edit.put("body", body);
        var reply = JSON.createObjectNode().put("status", "COMPLETE").put("summary", "写作完成。" + note)
                .put("quote", "写作完成。");
        reply.putArray("gaps");
        reply.set("data", data);
        return reply.toString();
    }

    // The envelope parses, but a missing manuscript field still requires a correction.
    private static List<Message> corrections(int step, String snapshot, String first, String... attempts) throws Exception {
        var messages = new ArrayList<Message>();
        var request = new Message("Original.", "Evidence.");
        String complete = authorAnswer(step, "完整交付", TITLE, BODY);
        var result = FormatRepair.readAuthor(request, first, step, snapshot, text -> {
            var data = (ObjectNode) StageReply.parse(text, step, false).data();
            ManuscriptDelivery.resolve(step, data, snapshot);
            var edit = step == 5 ? data.path("replacement") : data;
            if (!edit.path("title").isTextual() || !edit.path("body").isTextual())
                throw new StageReply.Invalid("请补全标题和正文。");
            return edit.path("body").textValue();
        }, (id, message, attempt) -> {
            messages.add(message);
            return attempt <= attempts.length ? attempts[attempt - 1] : complete;
        });
        assertEquals(attempts.length + 1, result.corrections());
        assertEquals(complete, result.text());
        assertEquals(BODY, result.value());
        return messages;
    }

    private static void assertOnce(String text, String fragment) {
        assertTrue(text.contains(fragment));
        assertEquals(text.indexOf(fragment), text.lastIndexOf(fragment));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void selectedSnapshotSurvivesPartialHiddenAndEmptyAuthorCorrections(int step) throws Exception {
        String first = authorAnswer(step, "首轮论证", null, MARKER);
        String partial = authorAnswer(step, "最新修正", TITLE, null);
        String hidden = authorAnswer(step, "token=synthetic-hidden", TITLE, null);
        var messages = corrections(step, BODY, first, partial, hidden, "");
        for (var message : messages) {
            assertOnce(message.input(), "首轮论证");
            assertOnce(message.input(), BODY);
            assertTrue(message.instructions().contains(step == 5 ? "data.replacement.body" : "data.body"));
            assertFalse((message.input() + message.instructions()).contains("synthetic-hidden"));
        }
        assertOnce(messages.get(1).input(), "最新修正");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void repeatedAuthorAnswersAndRepeatedMarkersIncludeOnlyOneSnapshot(int step) throws Exception {
        String first = authorAnswer(step, "首次判断", null, MARKER);
        String revised = authorAnswer(step, "修正判断", null, MARKER);
        var messages = corrections(step, BODY, first, first, revised);
        for (var message : messages) {
            assertOnce(message.input(), "首次判断");
            assertOnce(message.input(), BODY);
        }
        assertOnce(messages.getLast().input(), "修正判断");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void inlineAuthorDraftSurvivesWithoutSelectingAFileDuringCorrection(int step) throws Exception {
        String first = authorAnswer(step, "内联初稿", null, BODY);
        String partial = authorAnswer(step, "遗漏正文", TITLE, null);
        String marker = authorAnswer(step, "补入标记", null, MARKER);
        var messages = corrections(step, "Unselected earlier draft.", first, partial, marker);
        for (var message : messages) {
            assertFalse((message.input() + message.instructions()).contains("Unselected earlier draft."));
            assertOnce(message.input(), "Proof. Adding the vertex weights gives one.");
        }
        assertOnce(messages.getLast().input(), "补入标记");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 5, 6})
    void privateOriginalAnswerOrSnapshotStaysHiddenAcrossCorrections(int step) throws Exception {
        String selected = authorAnswer(step, "原始判断", null, MARKER);
        String blocked = authorAnswer(step, "token=synthetic-private", null, MARKER);
        String partial = authorAnswer(step, "最新修正", TITLE, null);
        String repeated = authorAnswer(step, "再次选择", null, MARKER);
        for (var messages : List.of(corrections(step, BODY + "\nAuthor: Jane Smith", selected, partial, repeated),
                corrections(step, BODY, blocked, partial, repeated))) {
            for (var message : messages) {
                String text = message.instructions() + message.input();
                assertFalse(text.contains("Jane Smith"));
                assertFalse(text.contains("synthetic-private"));
                assertFalse(text.contains("Adding the vertex weights gives one."));
            }
            assertOnce(messages.get(1).input(), "最新修正");
        }
    }

    private static void rejected(int step, ObjectNode data, String body) {
        var prior = data.deepCopy();
        assertThrows(IOException.class, () -> ManuscriptDelivery.resolve(step, data, body));
        assertEquals(prior, data);
    }

    @Test void aReturnedDraftNeverOverridesAnInlineAnswerOrCreatesAnEdit() throws IOException {
        var review = proposal(5);
        ((ObjectNode) review.get("replacement")).put("body", BODY);
        for (var data : List.of(proposal(3).put("body", BODY), review, JSON.createObjectNode().putNull("replacement"),
                JSON.createObjectNode().put("mode", "compare"), JSON.createObjectNode().put("excerpt", MARKER))) {
            var prior = data.deepCopy();
            for (int step : List.of(1, 3, 5, 6)) {
                ManuscriptDelivery.resolve(step, data, "Unselected earlier draft.");
                ManuscriptDelivery.resolve(step, data, null);
                assertEquals(prior, data);
            }
        }
    }

    @Test void rejectsConflictsAndUnselectedStepsBeforeMutatingEitherBody() {
        for (int step : List.of(0, 2, 4, 7)) {
            assertTrue(ManuscriptDelivery.instruction(step).isEmpty());
            rejected(step, proposal(1), BODY);
            rejected(step, proposal(5), BODY);
        }
        rejected(1, proposal(5), BODY);
        rejected(3, proposal(5).put("body", "Keep this inline manuscript."), BODY);
        rejected(5, proposal(5).put("body", MARKER), BODY);
        rejected(5, proposal(5).put("clear", true), BODY);
        rejected(5, proposal(1).putNull("replacement"), BODY);
        rejected(6, proposal(5), BODY);
        for (String mode : List.of("audit", "compare", "REVISE", "revise ")) {
            rejected(6, proposal(6).put("mode", mode), BODY);
        }
    }

    @Test void acceptsOnlyTheExactMarkerAndRechecksTheDecodedFileText() {
        for (String path : List.of("@./manuscript/main.tex", "@manuscript/../main.tex", "@manuscript/other.tex",
                "@manuscript\\main.tex", "@MANUSCRIPT/main.tex", MARKER + "\n", " " + MARKER, "Prefix " + MARKER)) {
            rejected(3, proposal(3).put("body", path), BODY);
        }
        for (int step : List.of(1, 3, 5, 6)) {
            rejected(step, proposal(step), null);
            for (String draft : List.of("  ", MARKER, "A hidden \u202Econtrol.", "token=synthetic-example")) {
                rejected(step, proposal(step), draft);
            }
        }
    }
}
