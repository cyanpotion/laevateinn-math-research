package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestionsTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioQuestionsTest {
    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        assertTrue(control.path("nativeOnly").asBoolean());
        int x = control.required("x").asInt(), y = control.required("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }

    @Test @Timeout(45)
    void answerWithoutNavigatingOrExposingPrivateFields(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            var owner = advisor.selectedAccount().orElseThrow();
            var before = room.screen;
            CodexQuestionsTest.interact(home, room.questions.receive(room, owner, "Chat"), () -> {
                room.tick();
                assertEquals(1, room.state().path("questionCards").asInt());
                assertFalse(room.questions.showing());
                assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                        JSON.createObjectNode().put("id", "questions_open")));
                click(room, "questions_open");
                click(room, "questions_choice_1");
                click(room, "questions_forward");
                room.chatText("保持自由");
                assertFalse(room.state().toString().contains("保持自由"));
                click(room, "questions_later");
                click(room, "questions_open");
                click(room, "questions_send");
                while (room.questions.count() != 0) {
                    room.tick();
                    if (Thread.currentThread().isInterrupted()) fail();
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
                }
                assertEquals(before, room.screen);
            });
        }
    }
}
