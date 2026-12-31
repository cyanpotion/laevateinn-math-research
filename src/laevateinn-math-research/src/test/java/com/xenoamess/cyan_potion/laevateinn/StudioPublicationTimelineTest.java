package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Log;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioPublicationTimeline.streamingReply;
import static org.junit.jupiter.api.Assertions.*;

class StudioPublicationTimelineTest {
    private static Entry entry(String kind, String text) {
        return new Entry(UUID.randomUUID(), Instant.parse("2026-01-15T12:34:00Z"), 2, kind, text);
    }

    @Test void copySelectionSummarizesTheFileButLeavesApprovalAndOriginalEvidenceIntact() {
        String sha = "01ab".repeat(16);
        String label = "投稿副本 submission.pdf · 3 页 · SHA-256 " + sha;
        var selected = entry("COPY_SELECTED", label + "\n本版投稿目标校验  " + "dead".repeat(16));
        var text = StudioPublicationTimeline.transcript(new Log(Path.of("book"), List.of(selected)));
        assertTrue(text.contains("投稿副本 · 3 页 · 编号 01ab01ab01"), text);
        assertFalse(text.contains("dead"));
        assertFalse(text.contains(sha));
        assertTrue(selected.text().contains(sha));
        var approved = entry("ACTION_APPROVED", label);
        assertTrue(StudioPublicationTimeline.transcript(new Log(Path.of("book"), List.of(approved))).contains(sha));
        assertEquals("请重新选择", StudioPublicationTimeline.copySummary("请重新选择"));
    }

    @Test void onlyTheTopLevelReplyIsVisibleAtEveryBoundary() {
        String json = """
                {"action":{"reply":"hidden","value":"hidden"},"reply":"核对\\n\\"题名\\"\\\\LaTeX\\u3002\\uD83C\\uDF33","draft":"hidden"}
                """;
        String expected = "核对\n\"题名\"\\LaTeX。🌳";
        String previous = "";
        for (int i = 0; i <= json.length(); i++) {
            String next = streamingReply(json.substring(0, i));
            assertTrue(expected.startsWith(next) && next.startsWith(previous), "offset " + i + " gave " + next);
            previous = next;
        }
        assertEquals(expected, previous);
        assertEquals("本轮建议。", streamingReply("{\"reply\":\"本轮建议。"));
        assertEquals("本轮建议。", streamingReply("{\"reply\":\"本轮建议。\",\"action\":{\"field\":\"f1"));
    }

    @Test void incompleteMalformedAndPrivateValuesNeverFallBackToRawJson() {
        for (String input : List.of("", " ", "{", "{\"reply\":", "unstructured", "[{\"reply\":\"hidden\"}]",
                "{\"reply\":{\"reply\":\"hidden\"}}", "{\"draft\":\"hidden", "{\"reply\":\"abc\\q",
                "{\"reply\":\"\\u0070assword=hidden", "{\"reply\":\"\\u002ftmp/hidden"))
            assertEquals("", streamingReply(input));
    }

    @Test void storedMessagesRetainTheEntireDiscussionWithoutPresentingControlDataAsDialogue() {
        String question = "请保留这句。\n".repeat(10_000) + "末行";
        var log = new Log(Path.of("book"), List.of(
                entry("PLAYER", question), entry("PAGE", "hidden fields"),
                entry("STEERING", "请先看摘要。"), entry("STEER_FAILED", "尚未确认。"),
                entry("STEERING", "再看看标题。"), entry("STEERED", "已收到。"),
                entry("CODEX", "{\"reply\":\"核对摘要。\",\"action\":{\"value\":\"hidden\"}}"),
                entry("CODEX", "{\"draft\":\"hidden\",\"reply\":\"核对标题。\"}"),
                entry("CODEX", "{\"action\":\"hidden"), entry("CODEX", "早期纯文本回复。"),
                entry("DRAFT", "已保存。"), entry("APPROVED", "同意。"),
                entry("PUBLISH", "只读查询。"), entry("RESULT", "待核对。")));
        String text = StudioPublicationTimeline.transcript(log);
        assertTrue(text.startsWith("你    ·    第 2 版    ·    2026-01-"));
        assertTrue(text.contains(question));
        assertFalse(text.contains("hidden"));
        for (String expected : List.of("你（插话）", "请先看摘要。", "插话未确认送达", "再看看标题。", "插话已送达",
                "莱雯婷", "核对摘要。", "核对标题。", "早期纯文本回复。", "本机草稿", "已授权发布", "发布核对", "核对结果"))
            assertTrue(text.contains(expected), expected);
    }

    @Test void followsNewPagesUntilTheReaderGoesBackAndDropsThePreviousPreviewOnRetry(@TempDir Path home)
            throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var timeline = new StudioPublicationTimeline();
            var question = entry("PLAYER", "问题\n".repeat(31));
            var log = new Log(home, List.of(question));
            String preview = "{\"reply\":\"" + "本轮。\\n".repeat(20);
            canvas.g = canvas.frame.createGraphics();
            try {
                timeline.paint(canvas, room, log, "", false);
                assertEquals(1, room.reportPage);
                assertEquals("report_prev", canvas.hit(90, 673));
                timeline.paint(canvas, room, log, preview, false);
                assertEquals(3, room.reportPage);
                timeline.paint(canvas, room, log, "", false);
                assertEquals(1, room.reportPage);
                timeline.paint(canvas, room, log, "{\"reply\":\"重新回复。", false);
                assertEquals(2, room.reportPage);
                room.reportPage = 1;
                timeline.paint(canvas, room, log, "", false);
                timeline.paint(canvas, room, log, preview, false);
                assertEquals(1, room.reportPage);
                room.reportPage = 0;
                canvas.controls.clear();
                timeline.paint(canvas, room, log, preview, false);
                assertEquals(0, room.reportPage);
                assertEquals("report_next", canvas.hit(350, 673));
                assertNull(canvas.find("report_prev"));
                var steered = new Log(home, List.of(question, entry("STEERING", "请看另一版。")));
                timeline.paint(canvas, room, steered, preview, false);
                assertEquals(0, room.reportPage);
                timeline.paint(canvas, room, steered, "", false);
                assertEquals(0, room.reportPage);
                room.reportPage = Integer.MAX_VALUE;
                timeline.paint(canvas, room, steered, preview, false);
                assertEquals(3, room.reportPage);
                var saved = new Log(home, List.of(question, entry("CODEX", "{\"reply\":\"已核对。\"}")));
                timeline.paint(canvas, room, saved, preview, false);
                assertEquals(2, room.reportPage, "The stale preview must not follow the completed reply");
                var turns = new Log(home, List.of(entry("PLAYER", "题名？"), entry("STEERING", "先看摘要。"),
                        entry("STEERED", "已送达。"), entry("CODEX", "可以。"), entry("PLAYER", "还需要什么？"),
                        entry("CODEX", "补充关键词。")));
                timeline.paint(canvas, room, turns, "", true);
                assertEquals(1, room.reportPage);
                var rows = timeline.viewport(room.reportPage, canvas.metrics(19));
                assertTrue(rows.size() <= StudioOpeningPages.ROWS);
                assertTrue(rows.contains("还需要什么？"));
                assertEquals("补充关键词。", rows.getLast());
            } finally {
                canvas.g.dispose();
            }
        }
    }
}
