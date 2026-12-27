package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawCancelTest {
    @Test @Timeout(20)
    void aSecondClickOnTheNextFrameCannotInterruptDrawCleanup(@TempDir Path home) throws Exception {
        var cleaning = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var interrupts = new AtomicInteger();
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.async("合成抽卡请求", () -> {
                try {
                    new CountDownLatch(1).await();
                    throw new AssertionError();
                } catch (InterruptedException cancelled) {
                    interrupts.incrementAndGet();
                    cleaning.countDown();
                    try {
                        finish.await(); // Keep the worker alive while the room renders another frame.
                    } catch (InterruptedException again) {
                        interrupts.incrementAndGet();
                    }
                    throw cancelled;
                }
            });
            room.drawWait = new StudioDrawWait(10, System.nanoTime());
            click(room, point(room, "draw_live"));
            var cancel = point(room, "cancel");
            click(room, cancel);
            assertTrue(cleaning.await(5, TimeUnit.SECONDS));
            assertTrue(room.researchInProgress());
            var controls = room.state().path("controls");
            click(room, cancel); // Same physical location, even if the button is now disabled.
            finish.countDown();
            while (room.researchInProgress()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(1, interrupts.get());
            assertFalse(controls.valueStream().anyMatch(c -> "cancel".equals(c.path("id").textValue())));
            assertNull(room.drawWait);
            assertEquals(ResearchSession.Screen.POOL, room.screen);
        } finally {
            finish.countDown();
        }
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
    }

    private static void click(ResearchSession room, ObjectNode point) {
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        room.nativeRelease(point.path("x").intValue(), point.path("y").intValue());
        room.tick();
    }
}
