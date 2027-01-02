package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Pending;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static org.junit.jupiter.api.Assertions.*;

final class StudioQuestionRoutingTest {
    private static Pending expired() {
        var card = new Pending("item", List.of(new Question("q", "", "Which?", List.of(), true, false)),
                true, "", StudioDialogue::safe);
        card.end(false);
        return card;
    }

    @Test void lateAnswersStayWithTheOriginalConversationAndMaterials(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            room.chat.open(room);
            var account = StudioConsent.previewAccount(advisor.profiles());
            var owner = account.id();
            var inbox = room.questions;
            var old = new PaperStore(home.resolve("other"));
            inbox.receive(room, owner, "same-paper", old).accept(expired().card());
            room.tick();
            assertEquals(0, inbox.count());

            inbox.submission(room, owner, "same-paper", room.notebook.store()).accept(expired().card());
            room.tick();
            click(room, "questions_open");
            click(room, "questions_close");
            assertTrue(room.chat.blankDraft());

            int thread = room.chat.dialogue.current();
            var doc = ChatDocument.file(Files.writeString(home.resolve("note.txt"), "Reference"));
            for (var grant : List.of(
                    new StudioChatTransport.Approval(account, StudioExecution.Mode.DIRECT, false, thread + 1),
                    new StudioChatTransport.Approval(account, StudioExecution.Mode.DIRECT, false, thread, List.of(doc)),
                    new StudioChatTransport.Approval(account, StudioExecution.Mode.DIRECT, false, thread))) {
                var late = expired();
                inbox.chat(room, grant, "chat", _ -> fail()).accept(late.card());
                room.tick();
                click(room, "questions_open");
                room.chatText("Mint");
                click(room, "questions_insert");
                assertNull(late.answers());
                if (grant.thread() != thread || !grant.documents().isEmpty()) {
                    assertTrue(room.chat.blankDraft());
                    assertTrue(inbox.showing());
                    click(room, "questions_cancel");
                }
                assertEquals(0, inbox.count());
            }
            assertTrue(room.chat.dialogue.draft().contains("Mint"));
            assertTrue(room.chat.dialogue.turns().isEmpty());
        }
    }
}
