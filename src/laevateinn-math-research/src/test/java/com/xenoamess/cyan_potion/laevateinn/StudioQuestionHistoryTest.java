package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Option;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Pending;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** No native process, OAuth client, network request or prior user profile is used. */
final class StudioQuestionHistoryTest {
    private static final List<Question> QUESTIONS = List.of(
            new Question("type", "Trees", "Which tree?", List.of(new Option("Birch", "White bark")), false, false),
            new Question("size", "", "How many vertices?", List.of(), true, false));
    @TempDir Path home;
    private Path profile;
    private UUID owner, alternate;

    @BeforeEach void register() throws Exception {
        profile = home.resolve("profile");
        var roster = SyntheticAccounts.open(profile);
        owner = roster.add("First");
        alternate = roster.add("Second");
        roster.login(owner);
        roster.login(alternate);
        roster.disconnect();
    }

    private ResearchSession open() throws Exception {
        var advisor = SyntheticAdvisor.remembered(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.followPriority();
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        room.tick();
        return room;
    }

    private static void offer(ResearchSession room, Card card) throws Exception {
        var grant = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                StudioExecution.Mode.DIRECT, false, room.chat.dialogue.current());
        room.questions.chat(room, grant, "chat", ignored -> fail("unexpected receipt")).accept(card);
        room.tick();
    }

    private static Pending pending(boolean async) {
        return new Pending("item", QUESTIONS, async, "", StudioDialogue::safe);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void restoresMultiQuestionDraftInItsOwnConversationWithoutReplaying(boolean async) throws Exception {
        var original = pending(async);
        try (var room = open()) {
            room.chat.open(room);
            offer(room, original.card());
            offer(room, original.card());
            assertEquals(1, room.questions.count());
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_forward");
            room.chatText("Tw");
            room.questions.press(room, "questions_later");
        }
        byte[] archive = ProfileFiles.readChats(profile).orElseThrow();
        assertTrue(new String(archive, UTF_8).startsWith("chat-history-v9\t"));
        assertFalse(new String(archive, UTF_8).contains(owner.toString()));
        var entry = StudioChatArchive.decode(archive).getFirst();
        assertTrue(entry.turns().isEmpty());
        var draft = entry.pending().getFirst();
        assertEquals(1, draft.cursor());
        assertEquals(QUESTIONS, draft.questions());
        assertEquals(List.of("Birch", "Tw"), draft.answers());
        assertFalse(draft.toString().contains("Birch"));
        try (var room = open()) {
            assertFalse(room.questions.showing());
            assertFalse(room.chatOpen());
            assertEquals(1, room.questions.count());
            var thread = room.chat.dialogue.threads().getFirst().id();
            assertNotEquals(thread, room.chat.dialogue.current());
            room.chat.open(room);
            room.chatText("Other draft");
            int other = room.chatInputScope();
            room.questions.press(room, "questions_open");
            room.chatText("o");
            room.questions.press(room, "questions_send");
            assertEquals(1, room.questions.count());
            assertEquals(other, room.chatInputScope());
            room.questions.press(room, "questions_insert");
            assertEquals(thread, room.chatInputScope());
            String answer = room.chat.dialogue.draft();
            assertTrue(answer.contains("Birch") && answer.contains("Two"), answer);
            assertEquals(async, answer.contains("request_user_input_async"));
            assertTrue(room.chat.dialogue.turns().isEmpty());
            assertNull(original.answers());
            assertEquals(0, room.questions.count());
            assertTrue(room.chat.dialogue.select(other));
            assertEquals("Other draft", room.chat.dialogue.draft());
        }
        try (var room = open()) {
            assertEquals(0, room.questions.count());
            assertTrue(room.chat.dialogue.select(room.chat.dialogue.threads().getFirst().id()));
            assertTrue(room.chat.dialogue.draft().contains("Birch"));
        }
    }

    @Test void secretsTemporaryChatsAndPrivateDraftsAreExcluded() throws Exception {
        try (var room = open()) {
            room.chat.open(room);
            room.chat.dialogue.toggleTemporary();
            offer(room, new Pending("ephemeral", QUESTIONS, true, "", StudioDialogue::safe).card());
            room.chat.dialogue.create();
            offer(room, new Pending("hidden", List.of(new Question("password", "", "Access code?", List.of(),
                    true, true)), false, "", StudioDialogue::safe).card());
            offer(room, new Pending("unsafe", List.of(new Question("bad", "", "token: private", List.of(),
                    true, false)), false, "", StudioDialogue::safe).card());
        }
        assertTrue(ProfileFiles.readChats(profile).isEmpty());
        try (var room = open()) {
            room.chat.open(room);
            offer(room, pending(false).card());
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_forward");
            room.chatText("password: never-store");
        }
        var archive = ProfileFiles.readChats(profile).orElseThrow();
        var entries = StudioChatArchive.decode(archive);
        assertEquals(1, entries.size());
        var cards = entries.getFirst().pending();
        assertEquals(1, cards.size());
        assertEquals("item", cards.getFirst().item());
        assertEquals(1, cards.getFirst().cursor());
        assertEquals(List.of("", ""), cards.getFirst().answers());
        assertFalse(new String(archive, UTF_8).contains("never-store"));
    }

    @Test void newLiveRequestCanReplaceRecoveryOnlyByExplicitAnswerAndDeletionSurvivesRestart() throws Exception {
        try (var room = open()) {
            room.chat.open(room);
            offer(room, pending(false).card());
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_forward");
            room.chatText("Four");
        }
        try (var room = open()) {
            assertTrue(room.chat.dialogue.select(room.chat.dialogue.threads().getFirst().id()));
            var next = pending(false);
            offer(room, next.card());
            assertEquals(1, room.questions.count());
            assertNull(next.answers());
            room.chat.dialogue.remove();
            room.tick();
            assertEquals(0, room.questions.count());
            assertNull(next.answers());
        }
        try (var room = open()) {
            assertEquals(0, room.questions.count());
            assertTrue(room.chat.dialogue.threads().isEmpty());
        }
    }

    @Test void paperScopesAndAccountSelectionDoNotShareAnswers() throws Exception {
        try (var room = open()) {
            var store = room.notebook.store();
            for (var display : List.of(
                    room.questions.receive(room, owner, "first", store),
                    room.questions.receive(room, owner, "second", store),
                    room.questions.discussion(room, owner, "first", store, 1, true),
                    room.questions.submission(room, owner, "first", store, StudioQuestionScope.SUBMISSION, 1),
                    room.questions.submission(room, owner, "first", store, StudioQuestionScope.PREPRINT, 1))) {
                display.accept(pending(true).card());
                display.accept(pending(true).card());
            }
            room.tick();
            assertEquals(5, room.questions.count());
            room.advisor.moveAccount(alternate, 0);
            room.advisor.followPriority();
            room.questions.tick(room);
            assertEquals(0, room.questions.count());
            room.advisor.moveAccount(owner, 0);
            room.advisor.followPriority();
            room.questions.tick(room);
            assertEquals(5, room.questions.count());
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_cancel");
            assertEquals(4, room.questions.count());
        }
        try (var room = open()) {
            assertEquals(4, room.questions.count());
            room.collection = Files.createDirectory(home.resolve("other"));
            room.notebook = new Notebook(home, profile, room.collection);
            room.questions.tick(room);
            assertEquals(0, room.questions.count());
        }
        assertTrue(ProfileFiles.readChats(profile).isEmpty());
    }

    @Test void delayedResearchAnswerReopensOnlyTheOriginalPaper() throws Exception {
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Which trees are minimal?").id(), "").id();
        String other = book.start(book.topics().add("Graphs", "Count edges in this graph.").id(), "").id();
        try (var room = open()) {
            room.questions.receive(room, owner, id).accept(pending(false).card());
            room.tick();
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_forward");
            room.chatText("Four");
        }
        try (var room = open()) {
            room.openQueued(other);
            var previous = room.conversation.current(room).composer.input;
            previous.replace("Unrelated draft");
            room.questions.press(room, "questions_open");
            assertEquals(other, room.paper.id());
            room.questions.press(room, "questions_insert");
            assertEquals(id, room.paper.id());
            assertEquals("Unrelated draft", previous.text());
            assertTrue(room.conversation.current(room).composer.input.text().contains("Four"));
            assertEquals(0, room.questions.count());
            assertTrue(room.chat.blankDraft());
        }
        try (var room = open()) {
            assertEquals(0, room.questions.count());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void publicationDraftReopensItsOwnEditorWithoutStartingAnExchange(boolean preprint) throws Exception {
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "Two vertices.", PaperPdf.draft("Trees", "Two vertices."));
        var scope = preprint ? StudioQuestionScope.PREPRINT : StudioQuestionScope.SUBMISSION;
        try (var room = open()) {
            room.questions.submission(room, owner, id, room.notebook.store(), scope, 1).accept(pending(true).card());
            room.tick();
        }
        try (var room = open()) {
            var drafts = new java.util.ArrayList<String>();
            room.editor = (title, initial, send) -> drafts.add(initial);
            room.publicationModel = ignored -> { throw new AssertionError("No exchange was approved"); };
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_forward");
            room.chatText("Four");
            room.questions.press(room, "questions_insert");
            while (!room.progress.isEmpty()) {
                room.tick();
                Thread.sleep(5);
            }
            assertTrue(preprint ? room.preprintOpen() : room.submissionOpen(), () -> room.message);
            assertEquals(1, drafts.size());
            assertTrue(drafts.getFirst().contains("Four"));
            assertTrue(room.chat.blankDraft());
            assertFalse(room.conversation.current(room).composer.hasContent());
            assertEquals(0, room.questions.count());
        }
    }

    @Test void manualDiscussionReopensItsNormalApprovalPreview() throws Exception {
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many vertices?");
        String id = book.startReviewed(card, "stable", 1, Notebook.Harness.DIRECT).id();
        try (var room = open()) {
            room.questions.discussion(room, owner, id, room.notebook.store(), 0, false).accept(pending(false).card());
            room.tick();
        }
        try (var room = open()) {
            room.nativeEditor();
            var drafts = new java.util.ArrayList<String>();
            room.editor = (title, initial, send) -> {
                drafts.add(initial);
                room.form.request(title, initial, send);
            };
            room.questions.press(room, "questions_open");
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_forward");
            room.chatText("Twenty");
            room.questions.press(room, "questions_insert");
            assertEquals(1, drafts.size(), () -> room.message);
            assertTrue(drafts.getFirst().contains("Twenty"));
            assertTrue(room.formOpen());
            assertEquals(0, room.questions.count());
            assertNull(room.consent.binding(id));
            assertFalse(room.conversation.current(room).composer.hasContent());
        }
    }

    @Test void expiredCopyHasNoResponseChannelAndUncertainDispatchIsNotRestored() throws Exception {
        var copy = Card.restored("item", QUESTIONS, false, true);
        assertEquals(Status.EXPIRED, copy.status());
        assertFalse(copy.submit(List.of("Birch", "Two")));
        assertFalse(copy.submit(List.of()));
        assertNull(copy.approval());
        assertNull(copy.mcp());
        assertThrows(IllegalStateException.class, () -> copy.draft(List.of("Not an option", "Two")));
        try (var room = open()) {
            var prompt = pending(false);
            offer(room, prompt.card());
            assertTrue(prompt.card().submit(List.of("Birch", "Two")));
            prompt.end(true);
            room.tick();
            assertEquals(Status.UNCERTAIN, prompt.card().status());
        }
        try (var room = open()) {
            assertEquals(0, room.questions.count());
        }
    }
}
