package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Option;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Pending;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestionsTest;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless desktop clicks. No real account, model, journal or preprint service. */
@Timeout(45)
final class StudioInlineQuestionsTest {
    private static final String INLINE = "questions_inline_";

    private static ResearchSession open(Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("Synthetic"));
        assertTrue(advisor.followPriority());
        room.nativeEditor();
        return room;
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private static void click(ResearchSession room, String id) {
        var button = control(room, id);
        assertNotNull(button, () -> id + " on " + room.screen);
        if (id.startsWith(INLINE)) assertTrue(button.path("nativeOnly").asBoolean(), id);
        int x = button.required("x").asInt(), y = button.required("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
        room.nativeRelease(x, y);
    }

    private static void await(ResearchSession room, BooleanSupplier ready) {
        do {
            room.tick();
            if (Thread.currentThread().isInterrupted()) fail("Interrupted waiting for UI");
            LockSupport.parkNanos(1_000_000);
        } while (!ready.getAsBoolean());
    }

    private static Pending pick(String item) {
        return new Pending(item, List.of(new Question("stage", "Example", "Which tree?",
                List.of(new Option("Singleton", "Start small")), true, false)), false, "", StudioDialogue::safe);
    }

    @Test void codexMultipleQuestionsShareTheInboxEditorsAndReplyOnce(@TempDir Path home) throws Exception {
        try (var room = open(home)) {
            click(room, "chat");
            int thread = room.chatInputScope();
            var grant = new StudioChatTransport.Approval(room.advisor.profiles().getFirst(),
                    StudioExecution.Mode.CODEX, true, thread);
            var confirmed = new ConcurrentLinkedQueue<String>();
            CodexQuestionsTest.interact(home, room.questions.chat(room, grant, "Chat", confirmed::add), () -> {
                room.tick();
                assertNotNull(control(room, INLINE + "choice_1"));
                assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                        JSON.createObjectNode().put("id", INLINE + "choice_1")));
                click(room, INLINE + "choice_1");
                click(room, INLINE + "forward");
                click(room, INLINE + "full");
                room.chatText("保持自由");
                click(room, "questions_later");
                assertFalse(room.questions.showing());
                assertFalse(room.state().toString().contains("保持自由"));
                click(room, INLINE + "send");
                room.questions.press(room, INLINE + "send");
                await(room, () -> room.questions.count() == 0);
                assertEquals(thread, room.chatInputScope());
                assertEquals(List.of("> Which?\n\nB\n\n> What next?\n\n保持自由"), List.copyOf(confirmed));
                click(room, INLINE + "history");
                assertNull(control(room, INLINE + "send"));
                assertNull(control(room, INLINE + "choice_1"));
            });
        }
    }

    @ParameterizedTest @ValueSource(strings = {"en", "zh-CN"})
    void directProgressPagingSkipAndReceiptStayInTheOriginalChat(String language, @TempDir Path home) throws Exception {
        try (var room = open(home)) {
            room.language.texts().setLanguage(language);
            click(room, "chat");
            var grant = new StudioChatTransport.Approval(room.advisor.profiles().getFirst(),
                    StudioExecution.Mode.DIRECT, true, room.chatInputScope());
            var confirmed = new ConcurrentLinkedQueue<String>();
            var display = room.questions.chat(room, grant, "Chat", confirmed::add);
            var answer = pick("pick");
            display.accept(new Pending("update", List.of(), true, "Several steps\n".repeat(12), StudioDialogue::safe).card());
            room.tick();
            assertNotNull(control(room, INLINE + "close"));
            display.accept(answer.card());
            display.accept(pick("later").card());
            room.tick();
            click(room, INLINE + "choice_0");
            click(room, INLINE + "send");
            await(room, () -> answer.answers() != null);
            assertEquals(List.of("Singleton"), answer.answers());
            assertTrue(confirmed.isEmpty());
            assertNull(control(room, INLINE + "send"));
            answer.delivered();
            room.tick();
            assertEquals(List.of("> Which tree?\n\nSingleton"), List.copyOf(confirmed));
            click(room, INLINE + "cancel");
            await(room, () -> room.questions.count() == 1);
            assertNull(control(room, INLINE + "send"));
            click(room, INLINE + "next");
            click(room, INLINE + "prev");
            click(room, INLINE + "close");
            assertEquals(0, room.questions.count());
            click(room, INLINE + "history");
            click(room, INLINE + "next");
            click(room, INLINE + "more");
            assertNull(control(room, INLINE + "send"));
            assertFalse(room.state().toString().contains("Several steps"));
            click(room, "chat_new");
            assertNull(control(room, INLINE + "history"));
            assertEquals(1, confirmed.size());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void separateExplanationUsesTheAttachmentThreadEvenOnTheSamePaper(boolean pdf, @TempDir Path home)
            throws Exception {
        try (var room = open(home)) {
            var owner = room.advisor.selectedAccount().orElseThrow();
            var book = room.notebook;
            String paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
            if (pdf) book.store().saveDraft(paper, "source", PaperPdf.draft("Trees", "sample"));
            click(room, "library");
            click(room, "book_0");
            var research = pick("same-id");
            room.questions.receive(room, owner, paper).accept(research.card());
            room.tick();
            click(room, "chat");
            var attachments = room.chat.attachments();
            await(room, () -> !attachments.busy());
            assertTrue(attachments.readingSamePaper(room));
            assertNull(control(room, INLINE + "send"));
            var grant = new StudioChatTransport.Approval(room.advisor.profiles().getFirst(),
                    StudioExecution.Mode.DIRECT, true, room.chatInputScope(), attachments.documents(),
                    attachments.manuscript(room, owner), room.chat.dialogue.startedAt(), CodexCapabilities.NONE);
            var explanation = pick("same-id");
            room.questions.chat(room, grant, paper, ignored -> {}).accept(explanation.card());
            room.tick();
            assertNull(control(room, INLINE + "more"));
            click(room, INLINE + "choice_0");
            click(room, INLINE + "send");
            await(room, () -> explanation.answers() != null);
            explanation.delivered();
            room.tick();
            click(room, "chat_close");
            assertNull(control(room, INLINE + "history"));
            assertNotNull(control(room, INLINE + "send"));
            assertNull(research.answers());
            assertTrue(room.run.instructions().isEmpty());
        }
    }

    @Test void researchPublicationAndSecretInputNeverShareAForm(@TempDir Path home) throws Exception {
        try (var room = open(home)) {
            var owner = room.advisor.selectedAccount().orElseThrow();
            var book = room.notebook;
            String paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
            book.store().saveDraft(paper, "source", PaperPdf.draft("Trees", "sample"));
            click(room, "library");
            click(room, "book_0");
            assertTrue(StudioConversationDesk.active(room));
            var research = room.questions.receive(room, owner, paper);
            var secret = new Pending("secret", List.of(new Question("pin", "", "Private field",
                    List.of(), true, true)), false, "", StudioDialogue::safe);
            research.accept(secret.card());
            var journal = pick("journal");
            var preprint = pick("preprint");
            room.questions.submission(room, owner, paper, book.store(), StudioQuestionScope.SUBMISSION, room.edition)
                    .accept(journal.card());
            room.questions.submission(room, owner, paper, book.store(), StudioQuestionScope.PREPRINT, room.edition)
                    .accept(preprint.card());
            room.questions.discussion(room, owner, paper, book.store(), room.edition, false).accept(pick("discussion").card());
            room.tick();
            assertNull(control(room, INLINE + "full"));
            var original = pick("research");
            research.accept(original.card());
            room.tick();
            assertNull(control(room, INLINE + "more"));
            click(room, INLINE + "choice_0");
            click(room, INLINE + "send");
            await(room, () -> original.answers() != null);
            original.delivered();
            room.tick();
            assertTrue(room.run.instructions().isEmpty());
            click(room, "research_record");
            for (boolean isPreprint : List.of(false, true)) {
                click(room, isPreprint ? "preprint_open" : "help_submit");
                await(room, () -> room.progress.isEmpty());
                if (isPreprint && room.form.showing()) click(room, "form_cancel");
                assertTrue(isPreprint ? room.preprintOpen() : room.submissionOpen());
                assertNull(control(room, INLINE + "more"));
                assertNull(control(room, INLINE + "history"));
                click(room, "report_prev");
                assertNull(control(room, INLINE + "send"));
                click(room, "report_next");
                click(room, INLINE + "choice_0");
                click(room, INLINE + "send");
                var target = isPreprint ? preprint : journal;
                await(room, () -> target.answers() != null);
                assertEquals(List.of("Singleton"), target.answers());
                if (!isPreprint) assertNull(preprint.answers());
                target.delivered();
                room.tick();
                click(room, "report_close");
            }
            assertNull(secret.answers());
            assertTrue(room.run.instructions().isEmpty());
        }
    }
}
