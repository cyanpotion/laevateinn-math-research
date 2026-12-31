package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioApprovalPanelTest {
    @Test void usageNoticeIsReadyOnFirstPaintAndDoesNotPageOrInheritDeskActions() throws IOException {
        var c = new StudioCanvas();
        var panel = StudioApprovalPanel.usage();
        assertFalse(panel.presented());
        c.area("chat_send", 704, 735, 104, 46, true);
        c.g = c.frame.createGraphics();
        try {
            panel.paint(c, _ -> fail("The fixed notice must be ready without a preview worker"));
            assertTrue(panel.presented());
            assertEquals(List.of("approval_cancel", "approval_confirm"),
                    c.controls.stream().map(StudioCanvas.Control::id).toList());
            for (String line : List.of(StudioApprovalPanel.USAGE_DATA, StudioApprovalPanel.USAGE_COST,
                    StudioApprovalPanel.USAGE_REPEAT)) {
                assertTrue(c.width(line, 22) <= 777 - 145, line);
            }
        } finally {
            c.g.dispose();
        }
        var buttons = paint(c, panel);
        assertEquals(2, buttons.size());
        var notice = c.frame.getRGB(120, 266, 680, 313, null, 0, 680);
        for (int turn : new int[]{Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            panel.turn(turn);
            assertEquals(buttons, paint(c, panel));
            assertArrayEquals(notice, c.frame.getRGB(120, 266, 680, 313, null, 0, 680));
        }
        assertLabel(c, buttons.get("approval_cancel"), "取消", false);
        assertLabel(c, buttons.get("approval_confirm"), "继续", true);
        panel.cancel();
        assertFalse(panel.presented());

        var preview = new StudioApprovalPanel("使用 OpenAI 额度", "账号", "材料\n".repeat(20), false);
        assertNotNull(paint(c, preview).get("approval_next"));
    }

    @Test void continuingPastUsageCannotAlsoConfirmRebindingOrSubmission() throws IOException {
        var c = new StudioCanvas();
        var confirm = paint(c, StudioApprovalPanel.usage()).get("approval_confirm");
        for (var opener : List.of(new Rectangle(704, 735, 104, 46), new Rectangle(424, 635, 912, 63),
                new Rectangle(500, 375, 332, 48), new Rectangle(675, 635, 160, 43),
                new Rectangle(764, 643, 170, 45), new Rectangle(945, 672, 278, 44))) {
            assertFalse(confirm.intersects(opener));
        }
        for (boolean rebind : List.of(true, false)) {
            var heading = rebind ? "改用新账号" : StudioApprovalPanel.PORTAL_ACTION;
            var next = paint(c, new StudioApprovalPanel(heading, "账号", "材料\n".repeat(20), rebind));
            assertNotNull(next.get("approval_next"));
            assertTrue(next.values().stream().noneMatch(confirm::intersects));
            assertLabel(c, next.get("approval_confirm"), rebind ? "换号并继续" : "确认执行这一步", true);
        }
    }

    private static void assertLabel(StudioCanvas c, Rectangle button, String text, boolean gold) {
        // Compare the opaque face, excluding the translucent shadow at the corners.
        int x = button.x, y = button.y + 8, w = button.width, h = button.height - 16;
        var actual = c.frame.getRGB(x, y, w, h, null, 0, w);
        c.g = c.frame.createGraphics();
        try {
            c.button("expected", text, x, button.y, w, button.height, gold, true);
            assertArrayEquals(c.frame.getRGB(x, y, w, h, null, 0, w), actual, text);
        } finally {
            c.g.dispose();
        }
    }

    @Test void chatTitleWrapsBetweenFieldsAndKeepsTheWholeUsageWarning() throws IOException {
        var c = new StudioCanvas();
        String separator = "  ·  ";
        String route = "Responses 直连" + separator + "可能消耗 ChatGPT 方案用量";
        String model = "账号「离线讲义测试」" + separator + "gpt-5.4" + separator + "high";
        // Reproduce the narrow overflow even when the host uses a different CJK font.
        c.g = c.frame.createGraphics();
        try {
            while (StudioTransferPanel.wrap(c.metrics(18), model + separator + route).size() == 1) model += "W";
            assertEquals(2, StudioTransferPanel.wrap(c.metrics(18), model + separator + route).size());
            assertEquals(1, StudioTransferPanel.wrap(c.metrics(18), model).size());
            assertEquals(1, StudioTransferPanel.wrap(c.metrics(18), route).size());
        } finally {
            c.g.dispose();
        }
        for (String heading : List.of("确认发送附件", "换号后续聊", "恢复后续聊")) {
            String body = "第 17 / 187 页\n".repeat(15);
            var panel = new StudioApprovalPanel(heading, model + separator + route, body, true);
            var buttons = paint(c, panel);
            var notes = pixels(c, 181, 66);
            var first = pixels(c, 264, 368);
            var warning = pixels(c, 655, 58);
            assertEquals(buttons, paint(c, new StudioApprovalPanel(heading, model + "\n" + route, body, true)));
            assertArrayEquals(pixels(c, 181, 66), notes);
            assertArrayEquals(pixels(c, 264, 368), first);
            assertArrayEquals(pixels(c, 655, 58), warning);
            panel.turn(1);
            paint(c, panel);
            assertArrayEquals(notes, pixels(c, 181, 66));
        }
    }

    @Test void shortAndOversizeChatTitlesKeepTheirOriginalRows() throws IOException {
        var c = new StudioCanvas();
        String route = "  ·  原版 Codex  ·  可能消耗 ChatGPT 方案用量";
        for (String title : List.of("账号「甲」" + route, "账号「" + "长名字".repeat(60) + "」" + route)) {
            List<String> rows;
            c.g = c.frame.createGraphics();
            try {
                rows = StudioTransferPanel.wrap(c.metrics(18), title);
            } finally {
                c.g.dispose();
            }
            assertTrue(rows.size() == 1 || rows.size() > 2);
            String body = "本轮附件 · 1 份";
            paint(c, new StudioApprovalPanel("确认发送附件", title, body, true));
            var result = pixels(c, 181, 451);
            // A non-chat preview uses the original unmodified title layout.
            paint(c, new StudioApprovalPanel("翻译全文", title, body, false));
            assertArrayEquals(result, pixels(c, 181, 451));
        }
    }

    @Test void chatPreviewKeepsTheLastWordsWithTheQuestionAndPreservesConsent() throws IOException {
        var c = new StudioCanvas();
        String title = "账号「演示」\n可能消耗 ChatGPT 方案用量";
        String attachments = """
                本轮附件 · 3 份
                第 17 / 18 页
                图论例题 · 第 1 版
                第 2 份 · 本机 #1234abcd
                第 1 / 18 页 · 图论例题.pdf
                第 3 份 · 本机 #5678efab
                第 1 / 18 页 · 图论例题.pdf
                不会发送本机路径或短号。
                """;
        // Reproduce the fifteen visible rows independently of the host's Chinese font.
        String message = """
                如需移除材料，请取消并打开「附件」。

                本段已关闭搜索。

                本条消息
                请先看第 1 份附件。请解释第 17 页，再看下一
                页。""";
        for (String heading : List.of("确认发送附件", "换号后续聊", "恢复后续聊")) {
            var panel = new StudioApprovalPanel(heading, title, attachments + message, true);
            var first = paint(c, panel);
            var notes = pixels(c, 181, 66);
            var warning = pixels(c, 655, 58);
            var body = pixels(c, 264, 368);
            assertNotNull(first.get("approval_next"));
            panel.turn(1);
            var last = paint(c, panel);
            assertNull(last.get("approval_next"));
            assertEquals(first.get("approval_confirm"), last.get("approval_confirm"));
            assertArrayEquals(notes, pixels(c, 181, 66));
            assertArrayEquals(warning, pixels(c, 655, 58));
            var tail = pixels(c, 264, 368);
            paint(c, new StudioApprovalPanel(heading, title, attachments, true));
            assertArrayEquals(body, pixels(c, 264, 368));
            paint(c, new StudioApprovalPanel(heading, title, message, true));
            assertArrayEquals(tail, pixels(c, 264, 368));
            panel.turn(-1);
            paint(c, panel);
            assertArrayEquals(body, pixels(c, 264, 368));
        }
    }

    @Test void singleParagraphSpansBalancedChatPagesWithoutLosingWrappedRows() throws IOException {
        var c = new StudioCanvas();
        String paragraph = IntStream.rangeClosed(1, 400)
                .mapToObj(i -> "请核对第" + i + "项。").collect(Collectors.joining());
        List<String> rows;
        c.g = c.frame.createGraphics();
        try {
            rows = StudioTransferPanel.wrap(c.metrics(18), paragraph);
        } finally {
            c.g.dispose();
        }
        int pages = Math.ceilDiv(rows.size(), 14);
        assertTrue(pages >= 3);
        var panel = new StudioApprovalPanel("确认发送附件", "账号", paragraph, true);
        for (int page = 0, start = 0; page < pages; page++) {
            var controls = paint(c, panel);
            assertEquals(page + 1 < pages, controls.containsKey("approval_next"));
            var rendered = pixels(c, 264, 368);
            int end = start + Math.ceilDiv(rows.size() - start, pages - page);
            String expected = String.join("\n", rows.subList(start, end));
            paint(c, new StudioApprovalPanel("确认发送附件", "账号", expected, true));
            assertArrayEquals(rendered, pixels(c, 264, 368), "page " + page);
            start = end;
            panel.turn(1);
        }
    }

    @Test void researchCostsFitTheApprovalAndReportAndStayOffOtherConfirmations() throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            assertTrue(c.width(StudioApprovalPanel.RESEARCH_REMINDER, 17) <= 844 - 468);
            for (String line : StudioBudget.RESEARCH_COST.lines().toList()) {
                assertTrue(c.width(line, 18) <= 734, line);
                assertTrue(c.width(line, 19) <= 746, line);
            }
        } finally {
            c.g.dispose();
        }
        paint(c, new StudioApprovalPanel("委托自动研究", "账号", StudioBudget.RESEARCH_COST, false));
        var warning = pixels(c, 655, 58);
        paint(c, new StudioApprovalPanel("批量委托", "账号", StudioBudget.RESEARCH_COST, false));
        assertArrayEquals(warning, pixels(c, 655, 58));
        paint(c, new StudioApprovalPanel("翻译全文", "账号", "原文", false));
        assertFalse(java.util.Arrays.equals(warning, pixels(c, 655, 58)));
    }

    @Test void pendingApprovalOwnsInputAndCanBeDismissedBeforePublication(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            var approved = new ArrayList<String>();
            String first = "Private example paragraph\n".repeat(4_000);
            room.accountUpdate(() -> room.approval.review(
                    StudioApprovalPanel.PORTAL_ACTION, "测试账号", first, false, approved::add));
            room.tick();
            var state = room.state();
            assertEquals(1, state.path("controls").size());
            assertEquals("approval_cancel", state.at("/controls/0/id").asText());
            assertTrue(state.at("/controls/0/nativeOnly").asBoolean());
            assertFalse(state.toString().contains("Private example"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "approval_cancel")));
            for (String name : List.of("RIGHT", "ENTER")) {
                assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", name)).path("ok").asBoolean());
            }
            room.approval.press(room, "approval_confirm");
            assertTrue(approved.isEmpty());
            assertTrue(room.approval.showing());
            assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
            assertFalse(room.approval.showing());
            assertEquals("ROOM", room.state().path("screen").asText());

            String second = "Second request\r\n".repeat(4_000);
            room.accountUpdate(() -> room.approval.review(
                    StudioApprovalPanel.PORTAL_ACTION, "测试账号", second, false, approved::add));
            room.tick();
            room.render();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (room.state().path("controls").size() == 1 && System.nanoTime() < deadline) {
                Thread.sleep(10);
                room.tick();
            }
            var confirm = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("approval_confirm")).findFirst().orElseThrow();
            assertTrue(approved.isEmpty());
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", confirm.path("x").asInt())
                    .put("y", confirm.path("y").asInt())).path("ok").asBoolean());
            assertEquals(List.of(second), approved);
        }
    }

    @Test void longPreviewPublishesCompletePagesOnlyOnTheGameThread() throws Exception {
        var c = new StudioCanvas();
        var queue = new LinkedBlockingQueue<Runnable>();
        var extra = "完整标题的第三行";
        var last = "原文末尾 𝛼 ∈ ℝ";
        // One overflow row, then 14,000 body rows. Keep the empty paragraphs and trailing CRLF.
        String payload = "原文\r\n\r\n".repeat(6_999) + "末段\u2028" + last + "\r\n";
        var panel = new StudioApprovalPanel("翻译全文", "核对材料\n本机账号\n" + extra, payload, false);
        c.g = c.frame.createGraphics();
        try {
            c.area("reading_all", 0, 0, 1440, 900, true);
            panel.paint(c, queue::add);
            assertEquals(List.of("approval_cancel"), c.controls.stream().map(StudioCanvas.Control::id).toList());
            assertFalse(panel.presented());
            panel.turn(1);
            var finish = queue.poll(20, TimeUnit.SECONDS);
            assertNotNull(finish);
            panel.paint(c, queue::add);
            assertNull(c.find("approval_confirm"));
            finish.run();
            assertFalse(panel.presented());
        } finally {
            c.g.dispose();
        }
        assertNull(paint(c, panel).get("approval_back"));
        assertTrue(panel.presented());
        panel.turn(999);
        assertNotNull(paint(c, panel).get("approval_next"));
        panel.turn(1);
        assertNull(paint(c, panel).get("approval_next"));
        var finalPage = pixels(c, 264, 368);
        paint(c, new StudioApprovalPanel("翻译全文", "核对材料\n本机账号", last, false));
        assertArrayEquals(finalPage, pixels(c, 264, 368));
        assertTrue(queue.isEmpty());
    }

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
