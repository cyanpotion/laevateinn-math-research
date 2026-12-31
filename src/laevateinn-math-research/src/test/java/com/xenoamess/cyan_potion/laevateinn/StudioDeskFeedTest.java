package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskFeedTest {
    private static final Rectangle VIEW = new Rectangle(70, 180, 846, 498);
    private final StudioDeskFeed feed = new StudioDeskFeed();
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private static Entry event(int version) {
        return new Entry("event:" + version, 1, version, "莱雯婷 · 第 1 步", "09:30", "已核对初稿。", false);
    }

    private static ArrayList<Entry> events() {
        return new ArrayList<>(IntStream.rangeClosed(1, 18).mapToObj(StudioDeskFeedTest::event).toList());
    }

    private void paint(List<Entry> entries) {
        canvas.controls.clear();
        canvas.g.clearRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
        var original = canvas.g;
        feed.paint(canvas, entries, VIEW.x, VIEW.y, VIEW.width, VIEW.height);
        assertSame(original, canvas.g);
        for (var control : canvas.controls) {
            assertFalse(control.nativeOnly());
            assertTrue(VIEW.contains(control.x(), control.y(), control.w(), control.h()));
            assertEquals(control.id(), canvas.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
        }
    }

    @Test void draggingTheThumbCanReadEarlierEventsAndResumeFollowing() {
        var entries = events();
        paint(entries);
        var bar = canvas.scrollBar;
        int x = VIEW.x + VIEW.width - 5;
        assertTrue(bar.press(x, VIEW.y + VIEW.height - 8));
        bar.drag(VIEW.y);
        paint(entries);
        assertNotNull(canvas.find("desk_version_1"));
        assertNotNull(canvas.find("desk_latest"));
        entries.add(event(19));
        paint(entries);
        assertNotNull(canvas.find("desk_version_1"));
        bar.drag(VIEW.y + VIEW.height);
        bar.cancel();
        entries.add(event(20));
        paint(entries);
        assertNull(canvas.find("desk_latest"));
        assertNotNull(canvas.find("desk_version_20"));
    }

    @Test void followsTheTailUntilScrolledAndKeepsTheSameMessageInPlaceAcrossUpdates() {
        var entries = events();
        paint(entries);
        assertNotNull(canvas.find("desk_version_18"));
        assertNull(canvas.find("desk_latest"));
        feed.scroll(4);
        paint(entries);
        assertNotNull(canvas.find("desk_latest"));
        assertNull(canvas.find("desk_version_18"));
        var controls = List.copyOf(canvas.controls);
        entries.addFirst(event(19));
        entries.add(event(20));
        paint(entries);
        assertEquals(controls, canvas.controls);
        feed.latest();
        paint(entries);
        assertNull(canvas.find("desk_latest"));
        assertNotNull(canvas.find("desk_version_20"));
        entries.add(event(21));
        paint(entries);
        assertNotNull(canvas.find("desk_version_21"));
    }

    @Test void nodeSelectsTheLatestEvidenceAndUnfoldingFollowsItsIdAfterInsertion() {
        var entries = events();
        entries.addFirst(new Entry("proof1", 4, 42, "旧版检查", "", "旧稿已检查。", false));
        entries.add(3, new Entry("proof2", 4, 43, "重新检查", "", "核对引理。\n".repeat(80), false));
        entries.add(4, new Entry("note", 4, 0, "你 · 已记录", "", "检查边界。", true));
        feed.locate(4);
        paint(entries);
        assertNull(canvas.find("desk_version_42"));
        assertNotNull(canvas.find("desk_version_43"));
        assertNotNull(canvas.find("desk_toggle_3"));
        assertNotNull(canvas.find("desk_version_3"));
        feed.toggle(3);
        paint(entries);
        assertNotNull(canvas.find("desk_toggle_3"));
        assertNull(canvas.find("desk_version_3"));
        entries.addFirst(event(20));
        paint(entries);
        assertNotNull(canvas.find("desk_toggle_4"));
        assertNull(canvas.find("desk_version_3"));
        feed.scroll(-3);
        paint(entries);
        assertNull(canvas.find("desk_toggle_4"));
        feed.locate(4);
        paint(entries);
        feed.toggle(4);
        paint(entries);
        assertNotNull(canvas.find("desk_version_3"));
    }

    @Test void receiptJumpsToTheMatchingReplyEvenWithLaterRepliesInTheSameStep() {
        var entries = events();
        entries.add(new Entry("instruction", 1, 0, "你 · 已回应", "09:35", "补充引理。", true, "event:2"));
        paint(entries);
        assertNotNull(canvas.find("desk_reply_18"));
        assertNull(canvas.find("desk_version_0"));
        feed.reply(18);
        paint(entries);
        assertNotNull(canvas.find("desk_version_2"));
        assertNull(canvas.find("desk_version_1"));
        assertNull(canvas.find("desk_version_18"));
        assertNotNull(canvas.find("desk_latest"));
    }

    @Test void anUnvisitedStepClearsThePreviousHighlightWithoutMovingTheConversation() {
        var entries = events();
        entries.addFirst(new Entry("topic", 0, 0, "选题", "", "树的直径", false));
        paint(entries);
        feed.scroll(1000);
        paint(entries);
        int[] start = pixels();
        feed.locate(0);
        paint(entries);
        assertFalse(Arrays.equals(start, pixels()));
        feed.locate(4);
        paint(entries);
        assertArrayEquals(start, pixels());
        assertNotNull(canvas.find("desk_latest"));
    }

    @Test void repeatedReferencesShareOneVisiblePdfLinkAsItsFirstHeaderScrollsOffscreen() {
        var entries = IntStream.range(0, 12).mapToObj(i ->
                new Entry("event:" + i, 2, 3, "核对", "", "第 " + i + " 项", false)).toList();
        paint(entries);
        for (int i = 0; i < 12; i++) {
            feed.scroll(0.65);
            paint(entries);
            assertEquals(1, canvas.controls.stream().filter(c -> c.id().equals("desk_version_3")).count());
        }
    }

    @Test void foldingIsOnlyAPreviewAndTheEntireMarkdownTailRemainsReadable() {
        String log = "核对条目与原文。\n".repeat(160);
        var first = new Entry("log", 1, 0, "核验", "", log + "**最后一项**", false);
        paint(List.of(first));
        assertNotNull(canvas.find("desk_toggle_0"));
        assertNull(canvas.find("desk_latest"));
        feed.toggle(0);
        paint(List.of(first));
        assertNotNull(canvas.find("desk_latest"));
        feed.scroll(-1000);
        paint(List.of(first));
        assertNull(canvas.find("desk_latest"));
        var tail = pixels();
        paint(List.of(new Entry("log", 1, 0, "核验", "", log + "**另一个结尾**", false)));
        assertFalse(Arrays.equals(tail, pixels()));
        assertEquals(0, canvas.frame.getRGB(VIEW.x + 28, VIEW.y - 1));
        assertEquals(0, canvas.frame.getRGB(VIEW.x + 28, VIEW.y + VIEW.height));
    }

    private int[] pixels() {
        return pixels(VIEW.x, VIEW.y, VIEW.width, VIEW.height);
    }

    private int[] pixels(int x, int y, int width, int height) {
        return canvas.frame.getRGB(x, y, width, height, null, 0, width);
    }

    @Test void identicalTurnsUseTheSameBubbleSpeakerAndMarkdownAsStandaloneChat() {
        String question = "三行四列 𝑛 = ？", answer = "**12 格**。";
        canvas.g.clearRect(0, 0, 900, 640);
        new StudioChatTranscript().paint(canvas, List.of(), question, answer, false, "");
        int[] bubble = pixels(220, 153, 554, 54);
        int[] speaker = pixels(66, 219, 112, 34);
        int[] body = pixels(112, 261, 404, 28);
        for (int[] image : List.of(bubble, speaker, body)) assertTrue(Arrays.stream(image).anyMatch(p -> p != 0));
        canvas.g.clearRect(0, 0, 900, 640);
        feed.paint(canvas, List.of(new Entry("question", 1, 0, "你", "", question, true),
                new Entry("reply:1", 1, 0, "莱雯婷 · 第 1 步", "", answer, false)), 60, 145, 768, 493);
        assertArrayEquals(bubble, pixels(220, 191, 554, 54));
        assertArrayEquals(speaker, pixels(66, 260, 112, 34));
        assertArrayEquals(body, pixels(112, 299, 404, 28));
    }

    @Test void shortActivitiesKeepTimesAndOnlyLabelStepChangesWithoutUsingHeaderRows() {
        var entries = new ArrayList<Entry>();
        for (int i = 0; i < 12; i++) {
            entries.add(new Entry("activity:" + i, i < 6 ? 1 : 2, 0, "研究进度", "12-31 10:52:30",
                    "检索 · 第 " + i + " 项", false));
        }
        paint(entries);
        feed.scroll(100);
        paint(entries);
        assertNull(canvas.find("desk_latest"));
        int[] gutter = pixels(VIEW.x, VIEW.y, 52, VIEW.height);
        int[] clock = pixels(VIEW.x + VIEW.width - 200, VIEW.y, 145, VIEW.height);
        var middle = entries.get(7);
        entries.set(7, new Entry(middle.id(), 2, 0, "不应逐行显示", "12-31 10:52:48", middle.text(), false));
        paint(entries);
        assertArrayEquals(gutter, pixels(VIEW.x, VIEW.y, 52, VIEW.height));
        assertFalse(Arrays.equals(clock, pixels(VIEW.x + VIEW.width - 200, VIEW.y, 145, VIEW.height)));
        entries.set(7, new Entry(middle.id(), 3, 0, middle.title(), middle.time(), middle.text(), false));
        paint(entries);
        assertFalse(Arrays.equals(gutter, pixels(VIEW.x, VIEW.y, 52, VIEW.height)));
    }

    @Test void modelSummariesStayVisibleAndLongToolLogsCanBeExpanded() {
        String text = "已经核对正文与公开来源。\n".repeat(7);
        var tool = new Entry("activity:1", 1, 0, "研究进度", "12-31 10:52:30", "工作区 · " + text, false);
        var summary = new Entry("activity:2", 1, 0, "研究进度", "12-31 10:52:31", "公开摘要 · " + text + "已核实。", false);
        paint(List.of(tool, summary));
        assertNotNull(canvas.find("desk_toggle_0"));
        assertNull(canvas.find("desk_toggle_1"));
        int[] original = pixels();
        paint(List.of(tool, new Entry(summary.id(), 1, 0, summary.title(), summary.time(),
                "公开摘要 · " + text + "待核实。", false)));
        assertFalse(Arrays.equals(original, pixels()));
        feed.toggle(0);
        paint(List.of(tool, summary));
        assertNotNull(canvas.find("desk_toggle_0"));
        assertFalse(Arrays.equals(original, pixels()));
    }
}
