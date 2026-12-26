package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DiscussionFreshnessTest {
    @TempDir Path home;

    @Test void anotherWindowSavingADraftOrInstructionInvalidatesTheLocalPreview() throws Exception {
        var profile = home.resolve("player");
        var writer = new Notebook(home, profile);
        var card = writer.topics().add("Finite trees", "How many leaves are required?");
        var paper = writer.start(card.id(), "stable");
        try (var desk = new ResearchSession(home, profile, false)) {
            open(desk);
            assertTrue(desk.currentDiscussion(), "a newly started paper needs no draft");
            writer.saveDraft(paper.id(), "Finite trees", "Let T be a finite tree.");
            assertFalse(desk.currentDiscussion());
        }
        try (var desk = new ResearchSession(home, profile, false)) {
            open(desk);
            assertTrue(desk.currentDiscussion());
            var run = writer.run(paper.id()).orElseThrow();
            writer.saveRun(paper.id(), run.instruct("additional", "请先核对边界情形。"));
            assertFalse(desk.currentDiscussion());
        }
        try (var desk = new ResearchSession(home, profile, false)) {
            open(desk);
            assertTrue(desk.currentDiscussion());
        }
    }

    @Test void minuteTicksRefreshAnIdleRoomWithoutErasingAnInteraction() throws Exception {
        try (var desk = new ResearchSession(home, home.resolve("player"), false)) {
            desk.message = "正在阅读。";
            long before = desk.revision();
            desk.refreshClock(1);
            assertTrue(desk.revision() > before);
            long refreshed = desk.revision();
            desk.refreshClock(1);
            org.junit.jupiter.api.Assertions.assertEquals(refreshed, desk.revision());
            org.junit.jupiter.api.Assertions.assertEquals("正在阅读。", desk.message);
        }
    }

    private static void open(ResearchSession session) {
        for (String id : new String[]{"library", "book_0"}) {
            assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
        }
    }
}
