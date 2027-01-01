package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the session's focus and frame clock without opening a window or contacting a provider. */
@Timeout(20)
final class StudioDrawFrameTest {
    private static final long SECOND = 1_000_000_000L;
    private final StudioDraw.Output output = new StudioDraw.Output();
    private ResearchSession room;
    @TempDir Path home;

    private void open(boolean desktop, boolean reduced) throws Exception {
        var profile = home.resolve("profile");
        var options = new StudioRoomOptions(true, false, false, null, null, 0, true,
                StudioRoomOptions.Season.OFF, false, reduced);
        StudioRoomOptions.save(profile, options.template());
        room = new ResearchSession(home, profile, desktop);
        room.audioVisible(true, true);
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        room.startDraw(10, new StudioDraw.Output(), progress -> {
            new CountDownLatch(1).await(); // Interruptible stand-in for a pending response.
            throw new AssertionError();
        });
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private int[] transcript() {
        return room.render().getRGB(98, 261, 708, 286, null, 0, 708);
    }

    // Sample every millisecond of a simulated interval, counting actual frame invalidations.
    private long frames(int fromSecond, int seconds) {
        long before = room.revision();
        for (long now = fromSecond * SECOND; now < (fromSecond + seconds) * SECOND; now += 1_000_000L) {
            room.tickDraw(now, output);
        }
        return room.revision() - before;
    }

    @Test void animationKeepsThirtyFramesPerSecondAcrossLoopsOnlyWhileFocused() throws Exception {
        open(true, false);
        assertEquals(36 * 30, frames(0, 36));
        assertEquals(36 * 30, frames(36, 36));
        room.audioVisible(true, false);
        assertEquals(0, frames(72, 2));
        room.audioVisible(false, false);
        assertEquals(0, frames(74, 2));
        room.audioVisible(true, true);
        assertEquals(30, frames(76, 1));
    }

    @Test void reducedMotionAndTranscriptOnlyTickTheClockUnlessVisibleTextChanges() throws Exception {
        open(true, true);
        assertEquals(4, frames(0, 4));
        long before = room.revision();
        output.accept("此前的模型输出");
        room.tickDraw(4 * SECOND - 1, output);
        assertEquals(before, room.revision());
        click("draw_live");
        var initial = transcript();
        assertEquals(3, frames(4, 3));
        before = room.revision();
        output.accept("新到的文字");
        room.tickDraw(7 * SECOND - 1, output);
        assertEquals(before + 1, room.revision());
        assertFalse(Arrays.equals(initial, transcript()));
        room.tickDraw(7 * SECOND - 1, output);
        assertEquals(before + 1, room.revision());
    }

    @Test void hiddenTranscriptAccumulatesDeltasAndRepaintsImmediatelyOnFocus() throws Exception {
        open(true, false);
        click("draw_live");
        assertEquals(3, frames(0, 3));
        for (boolean visible : new boolean[]{true, false}) {
            var shown = transcript();
            room.audioVisible(visible, false);
            long before = room.revision();
            for (int i = 0; i < 20; i++) {
                output.accept("增量");
                room.tickDraw(3 * SECOND - 1, output);
            }
            assertEquals(before, room.revision());
            assertArrayEquals(shown, transcript());
            room.audioVisible(true, true);
            room.tickDraw(3 * SECOND - 1, output); // Still within the previous clock second.
            assertEquals(before + 1, room.revision());
            assertFalse(Arrays.equals(shown, transcript()));
        }
        click("draw_animation");
        assertEquals(30, frames(3, 1));
    }

    @Test void headlessModeNeverAnimatesAndCancellationRetiresThePanel() throws Exception {
        open(false, false);
        assertEquals(0, frames(0, 3));
        click("draw_live");
        assertEquals(0, frames(3, 2));
        output.accept("只重绘有变化的实录");
        assertEquals(1, frames(5, 2));
        click("cancel");
        while (room.drawWait != null) {
            room.tick();
            Thread.sleep(5);
        }
        assertFalse(room.researchInProgress());
        assertEquals(ResearchSession.Screen.POOL, room.screen);
        var controls = room.state().path("controls");
        assertTrue(controls.valueStream().anyMatch(c -> "draw_10".equals(c.path("id").textValue())));
        assertFalse(controls.valueStream().anyMatch(c -> "draw_animation".equals(c.path("id").textValue())));
        room.tick();
        assertNull(room.drawWait);
        // Artwork can finish on any general tick. Measure just the retired draw
        // clock and prove a late delta cannot restart the panel or redraw it.
        output.accept("取消后到达的残余输出");
        assertEquals(0, frames(7, 2));
        assertNull(room.drawWait);
    }
}
