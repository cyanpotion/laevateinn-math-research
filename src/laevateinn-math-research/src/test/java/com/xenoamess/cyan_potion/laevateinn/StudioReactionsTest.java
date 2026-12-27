package com.xenoamess.cyan_potion.laevateinn;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReactionsTest {
    @Test void touchReactsThenSettlesWithoutClearingTheLineOrAffectingProgress(@TempDir Path root) throws Exception {
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), false)) {
            long start = System.nanoTime();
            int[] initial = face(room);
            room.execute("press", JSON.createObjectNode().put("id", "face"));
            assertEquals("PUZZLED", room.state().path("expression").asText());
            assertFalse(java.util.Arrays.equals(initial, face(room)));
            String line = room.message;
            long revision = room.revision();
            room.settleExpression(start + 1_000_000_000L);
            assertEquals(revision, room.revision());
            room.settleExpression(System.nanoTime() + 4_000_000_000L);
            assertEquals(line, room.message);
            assertArrayEquals(initial, face(room));
            room.execute("press", JSON.createObjectNode().put("id", "greenbook"));
            assertEquals("LAUGHING", room.state().path("expression").asText());
            assertFalse(java.util.Arrays.equals(initial, face(room)));
            room.execute("press", JSON.createObjectNode().put("id", "library"));
            room.execute("press", JSON.createObjectNode().put("id", "room"));
            assertEquals("LISTENING", room.state().path("expression").asText());
            assertEquals(0, room.career.completed());
            assertEquals(0, room.career.affection());
        }
    }

    private static int[] face(ResearchSession room) {
        return room.render().getRGB(910, 241, 183, 140, null, 0, 183);
    }

    @Test void laterGreetingsRespondToTrustAndRetainQuieterScenes() {
        assertEquals(StudioTouch.Expression.PUZZLED, StudioTouch.reaction("face", 0, 0));
        assertEquals(StudioTouch.Expression.LAUGHING, StudioTouch.reaction("face", 54, 0));
        assertEquals(StudioTouch.Expression.LISTENING, StudioTouch.reaction("face", 31, 0));
        assertEquals(StudioTouch.Expression.LISTENING, StudioTouch.reaction("bookmark", 54, 0));
    }
}
