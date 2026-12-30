package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioPoolRecoveryTest {
    @Test void visiblePhraseFindsTheSameGlassCardAfterDiscardAndRestart(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        String question = "Count rooted\r\n  trees\u00a0\u00a0with n=3 leaves.";
        String preview = StudioPool.preview(question);
        assertEquals("Count rooted trees with n=3 leaves.", preview);
        var conditions = JSON.createObjectNode().put("conditions",
                "来源=手录\n评级=待评\n开题=否\n复评=否\n关键词=" + preview);
        Card original;
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", question));
            original = room.cards.getFirst();
            assertEquals("X", original.badge());
            room.execute("add_topic", JSON.createObjectNode().put("title", "Cycles").put("question", "Count cycles."));
            room.execute("filter_topics", conditions);
            assertEquals(List.of(original), room.cards);
            press(room, "trash");
            assertTrue(room.cards.isEmpty());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            assertFalse(room.state().path("poolFiltered").asBoolean());
            press(room, "deck_row_0");
            press(room, "trash_view");
            room.execute("filter_topics", conditions);
            assertEquals(original.id(), room.cards.getFirst().id());
            press(room, "restore");
            press(room, "trash_view");
            assertEquals(2, room.state().path("poolTotal").asInt());
            assertEquals(List.of(original), room.cards);
            assertEquals(question, room.cards.getFirst().question());
        }
    }

    @Test void longReappraisalDoesNotHideTheReasonForDeferral(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            room.screen = ResearchSession.Screen.POOL;
            String preamble = "本轮初评 · 待独立复核\n旧题复评 " + "Rechecked the old observations. ".repeat(12) + "\n";
            for (String grade : List.of("D", "冻结")) {
                String label = grade.equals("冻结") ? "冻结理由　" : "初评意见　";
                int[] first = null;
                for (String reason : List.of("Missing lemma", "Incomplete proof")) {
                    room.cards = List.of(new Card("id", "Trees", "Count leaves.", "图论", "手录", grade,
                            true, false, "", "", preamble + label + reason + "\nT1", "Check source", "batch"));
                    canvas.paint(room);
                    int[] visible = canvas.frame.getRGB(407, 506, 407, 54, null, 0, 407);
                    if (first != null) assertFalse(Arrays.equals(first, visible), grade);
                    first = visible;
                }
            }
        }
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }
}
