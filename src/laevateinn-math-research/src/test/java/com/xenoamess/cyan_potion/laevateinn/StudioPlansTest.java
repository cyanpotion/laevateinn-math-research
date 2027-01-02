package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioPlansTest {
    @TempDir Path home;

    private void plan(Consumer<CodexQuestions.Card> display) throws Exception {
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(home, "")) {
            server.questions(display, CodexQuestions.Send::run);
            server.startChatThread("chosen", "Synthetic", 0, 0);
            server.startTurn("Please propose a plan.", "high");
            wire.send("""
                    {"method":"warning","params":{"message":"private diagnostic"}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"plan","id":"p","text":"Check calculation\\nVerify result"}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"f","text":"done"}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                    """);
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(2));
        }
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        if (id.startsWith("questions_")) assertTrue(button.path("nativeOnly").asBoolean());
        int x = button.required("x").asInt(), y = button.required("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }

    @Test void draftRequiresAnExplicitLocalChoiceInBothLanguages() throws Exception {
        for (String tag : List.of("zh-CN", "en")) {
            var root = home.resolve(tag);
            var profile = root.resolve("profile");
            var advisor = SyntheticAdvisor.open(root, profile, 0);
            try (var room = new ResearchSession(root, profile, false, advisor)) {
                room.accounts.refresh.close();
                advisor.login(advisor.addAccount("Synthetic"));
                assertTrue(advisor.followPriority());
                room.language.texts().setLanguage(tag);
                assertEquals("en".equals(tag) ? "Review plan" : "核对计划", room.language.texts().get("plan.heading"));
                assertEquals("en".equals(tag) ? "Plan progress" : "计划进度", room.language.caption("计划进度"));
                click(room, "chat");
                var grant = new StudioChatTransport.Approval(advisor.profiles().getFirst(),
                        StudioExecution.Mode.CODEX, false, room.chat.dialogue.current());
                var display = room.questions.chat(room, grant, "Chat", ignored -> fail("Not a question"));
                var masked = room.screenshot();
                plan(display);
                room.tick();
                assertFalse(room.questions.showing());
                assertTrue(room.chat.blankDraft());
                click(room, "questions_open");
                assertArrayEquals(masked, room.screenshot());
                assertFalse(room.state().toString().contains("Check calculation"));
                assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                        JSON.createObjectNode().put("id", "questions_plan")));
                click(room, "questions_later");
                assertTrue(room.chat.blankDraft());
                click(room, "questions_open");
                click(room, "questions_close");
                assertEquals(0, room.questions.count());
                assertTrue(room.chat.blankDraft());

                plan(display);
                room.tick();
                click(room, "questions_open");
                String action = "en".equals(tag) ? "questions_revise" : "questions_plan";
                click(room, action);
                assertEquals(0, room.questions.count());
                String draft = room.chat.dialogue.draft();
                assertTrue(draft.contains("en".equals(tag) ? "discuss changes" : "采用"));
                assertTrue(draft.contains("en".equals(tag) ? "no permission" : "不授权"));
                assertTrue(draft.endsWith("> Check calculation\n> Verify result"));
                assertFalse(draft.contains("private diagnostic"));
                assertFalse(room.chat.busy());
                assertTrue(room.chat.dialogue.turns().isEmpty());
                assertFalse(room.state().toString().contains("Verify result"));

                plan(display);
                room.tick();
                click(room, "questions_open");
                click(room, "questions_plan");
                assertEquals(draft, room.chat.dialogue.draft());
                assertEquals(1, room.questions.count());
                click(room, "questions_close");
            }
        }
    }

    @Test void wrongThreadAndOtherLibraryCannotReceiveTheDraft() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            click(room, "chat");
            var account = advisor.profiles().getFirst();
            var grant = new StudioChatTransport.Approval(account, StudioExecution.Mode.CODEX, false,
                    room.chat.dialogue.current() + 1);
            plan(room.questions.receive(room, account.id(), "paper", new PaperStore(home.resolve("elsewhere"))));
            room.tick();
            assertEquals(0, room.questions.count());
            plan(room.questions.chat(room, grant, "Chat", ignored -> fail("Not a question")));
            room.tick();
            click(room, "questions_open");
            click(room, "questions_plan");
            assertTrue(room.chat.blankDraft());
            assertEquals(1, room.questions.count());
        }
    }
}
