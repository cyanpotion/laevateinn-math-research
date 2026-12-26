package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioWorkTest {
    @TempDir Path root;

    @Test void desktopCancelInterruptsOnlyTheCurrentRequest() throws Exception {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            var started = new CountDownLatch(1);
            s.async("Testing", () -> {
                started.countDown();
                Thread.sleep(60_000);
                return () -> fail("Cancelled work must not return a result");
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalArgumentException.class, () -> press(s, "cancel"));
            for (var button : s.state().get("controls")) {
                if (button.path("id").asText().equals("cancel")) {
                    assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", button.get("x").intValue())
                            .put("y", button.get("y").intValue())).get("ok").asBoolean());
                }
            }
            long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!s.progress.isEmpty() && System.nanoTime() < timeout) {
                s.tick();
                Thread.sleep(5);
            }
            assertTrue(s.progress.isEmpty());
            assertTrue(s.message.contains("中止"));
        }
    }

    @Test void lateEmptyBatchDoesNotDisplaceAnOpenTrashCard() throws Exception {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", "Test").put("question", "Example"));
            press(s, "trash");
            press(s, "trash_view");
            press(s, "card_detail");
            s.showBatch(new TopicPool.Batch("id", 10, "Test", "2026-12-27", 0,
                    List.of(), List.of(), "", Map.of(), Map.of()));
            assertEquals("CARD", s.state().get("screen").asText());
            assertTrue(s.trash);
            assertEquals(1, s.cards.size());
            press(s, "card_close");
            assertEquals("POOL", s.state().get("screen").asText());
            assertNull(s.reveal);
        }
    }

    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }
}
