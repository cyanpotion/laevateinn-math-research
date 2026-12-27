package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioApprovalPanelTest {
    @Test void repeatingTheOpeningOrApprovalClickCannotGrantPermission() throws IOException {
        var c = new StudioCanvas();
        c.area("underlying_desk", 0, 0, 1440, 900, false);
        String material = "核对本次授权范围\n".repeat(40);
        var initial = new StudioApprovalPanel("委托自动研究", "第 1 位账号", material, false);
        var first = paint(c, initial);
        assertNull(first.get("approval_back"));
        assertNotNull(first.get("approval_next"));
        Rectangle confirm = first.get("approval_confirm");
        // Entry actions on the desk, research journal and batch queue.
        assertFalse(confirm.intersects(new Rectangle(764, 643, 170, 45)));
        assertFalse(confirm.intersects(new Rectangle(652, 375, 180, 48)));
        assertFalse(confirm.intersects(new Rectangle(675, 635, 160, 43)));

        initial.turn(1);
        var prior = paint(c, initial);
        assertEquals(confirm, prior.get("approval_confirm"));
        assertEquals(4, prior.size());
        var rebind = new StudioApprovalPanel("改用新账号", "确认改用新账号发送", material, true);
        var next = paint(c, rebind);
        assertEquals(prior.get("approval_cancel"), next.get("approval_cancel"));
        assertTrue(next.values().stream().noneMatch(confirm::intersects));
        assertTrue(prior.values().stream().noneMatch(next.get("approval_confirm")::intersects));
        rebind.turn(1);
        var middle = paint(c, rebind);
        assertEquals(next.get("approval_confirm"), middle.get("approval_confirm"));
        assertEquals(prior.get("approval_next"), middle.get("approval_next"));
        assertEquals(prior.get("approval_back"), middle.get("approval_back"));
    }

    @Test void titleOverflowAndTheLastLineOfALongBatchRemainReadable() throws IOException {
        var c = new StudioCanvas();
        String title = "仅本次 · 批量委托\n账号「演示账号」";
        String extra = "执行方式和所选规范";
        String last = "第 100 篇 · 末行 𝛼 ∈ ℝ";
        var batch = new StudioApprovalPanel("批量委托", title + "\n" + extra,
                "题名与题面\r\n".repeat(14_000 - 1) + last + "\n", false);
        paint(c, batch);
        var notes = pixels(c, 181, 66);
        var warning = pixels(c, 655, 58);
        var start = pixels(c, 264, 368);
        batch.turn(Integer.MAX_VALUE);
        var end = paint(c, batch);
        assertNotNull(end.get("approval_back"));
        assertNull(end.get("approval_next"));
        assertArrayEquals(notes, pixels(c, 181, 66));
        assertArrayEquals(warning, pixels(c, 655, 58));
        var finalPage = pixels(c, 264, 368);
        batch.turn(Integer.MIN_VALUE);
        paint(c, batch);
        assertArrayEquals(start, pixels(c, 264, 368));

        paint(c, new StudioApprovalPanel("批量委托", title, extra + "\n" + "题名与题面\n".repeat(13), false));
        assertArrayEquals(start, pixels(c, 264, 368));
        var single = paint(c, new StudioApprovalPanel("批量委托", title, last, false));
        assertEquals(2, single.size());
        assertArrayEquals(finalPage, pixels(c, 264, 368));
    }

    private static int[] pixels(StudioCanvas c, int y, int height) {
        return c.frame.getRGB(78, y, 766, height, null, 0, 766);
    }

    private static Map<String, Rectangle> paint(StudioCanvas c, StudioApprovalPanel panel) {
        c.g = c.frame.createGraphics();
        try {
            panel.paint(c);
        } finally {
            c.g.dispose();
        }
        var areas = new HashMap<String, Rectangle>();
        for (var button : c.controls) {
            assertTrue(button.id().startsWith("approval_") && button.nativeOnly(), button.id());
            var area = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(areas.values().stream().noneMatch(area::intersects));
            assertNull(areas.put(button.id(), area));
            assertEquals(button.id(), c.hit((int) area.getCenterX(), (int) area.getCenterY()));
        }
        assertNotNull(areas.get("approval_confirm"));
        assertNotNull(areas.get("approval_cancel"));
        return areas;
    }
}
