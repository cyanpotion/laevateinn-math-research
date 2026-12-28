package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.io.IOException;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioTransferPanelTest {
    @Test void researchHandoffKeepsToolDisclosureAndProgressVisibleOnBothChannels() throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            for (var mode : StudioExecution.Mode.values()) {
                String summary = StudioHandoff.researchSummary(mode, 6);
                var rows = StudioTransferPanel.wrap(c.metrics(18), summary);
                assertEquals(2, rows.size(), summary);
                assertTrue(rows.getFirst().contains(StudioDesk.paperChannel(mode)));
                assertTrue(rows.getFirst().contains("工具结果会通过新账号发送给模型"));
                assertTrue(rows.getLast().contains("从第 6 步继续") && rows.getLast().contains("盲核独立重做"));
            }
        } finally {
            c.g.dispose();
        }
    }

    @Test void optionalProofOnlyChangesMaterialsOnAnExplicitLocalClickAndStartsAtPageOne() throws IOException {
        var c = new StudioCanvas();
        String ordinary = "论文材料\n".repeat(25);
        String attached = "本版 Lean 证明与清单\n" + ordinary;
        var preview = new StudioTransferPanel("交接研究", "原账号甲", "接手账号乙",
                StudioHandoff.researchSummary(StudioExecution.Mode.DIRECT, 4), ordinary, true, attached);
        paint(c, preview, "transfer_proof", "transfer_next");
        assertFalse(preview.includesProof());
        assertEquals(ordinary, preview.material());
        var initial = pixels(c, 78, 287, 766, 315);
        var consent = c.find("transfer_confirm");
        preview.turn(1);
        paint(c, preview, "transfer_proof", "transfer_back", "transfer_next");
        preview.toggleProof();
        paint(c, preview, "transfer_proof", "transfer_next");
        assertEquals(consent, c.find("transfer_confirm"));
        assertTrue(preview.includesProof());
        assertEquals(attached, preview.material());
        assertFalse(Arrays.equals(initial, pixels(c, 78, 287, 766, 315)));
        preview.toggleProof();
        paint(c, preview, "transfer_proof", "transfer_next");
        assertArrayEquals(initial, pixels(c, 78, 287, 766, 315));
        var plain = new StudioTransferPanel("交接讨论", "甲", "乙", "讨论", ordinary, false);
        assertThrows(IllegalStateException.class, plain::toggleProof);
    }

    @Test void nativeControlsReplaceTheUnderlyingScreenAndFollowEachPage() throws IOException {
        var c = new StudioCanvas();
        c.area("underneath", 0, 0, 1440, 900, false);
        var preview = new StudioTransferPanel("交接研究", "第 1 位 · 个人", "第 2 位 · 研究室",
                "第一行\n第二行", "本地记录\n".repeat(20_000) + "最后一行 𝛼", true);

        paint(c, preview, "transfer_next");
        var confirm = c.find("transfer_confirm");
        var warning = pixels(c, 78, 605, 766, 48);
        preview.turn(1);
        paint(c, preview, "transfer_back", "transfer_next");
        preview.turn(Integer.MAX_VALUE);
        paint(c, preview, "transfer_back");
        assertEquals(confirm, c.find("transfer_confirm"));
        assertArrayEquals(warning, pixels(c, 78, 605, 766, 48));
        var lastPage = pixels(c, 80, 338, 760, 254);

        preview.turn(Integer.MIN_VALUE);
        paint(c, preview, "transfer_next");
        var single = new StudioTransferPanel("交接讨论", "个人", "研究室", "仅本次讨论", "最后一行 𝛼", false);
        paint(c, single);
        assertArrayEquals(lastPage, pixels(c, 80, 338, 760, 254));
        assertFalse(Arrays.equals(warning, pixels(c, 78, 605, 766, 48)));
        assertTrue(Arrays.stream(pixels(c, 900, 0, 540, 900)).allMatch(pixel -> pixel == 0));
    }

    @Test void overflowSummaryAndBodyEachRemainVisibleWithoutAnExtraBlankPage() throws IOException {
        var c = new StudioCanvas();
        var preview = new StudioTransferPanel("交接讨论", "甲", "乙", "一\n二\n三", "材料\r\n".repeat(10), false);
        paint(c, preview, "transfer_next");
        var first = pixels(c, 80, 338, 760, 254);
        preview.turn(1);
        paint(c, preview, "transfer_back");
        var last = pixels(c, 80, 338, 760, 254);
        assertFalse(Arrays.equals(first, last));
        paint(c, new StudioTransferPanel("交接讨论", "甲", "乙", "一\n二", "三\n" + "材料\n".repeat(9), false));
        assertArrayEquals(first, pixels(c, 80, 338, 760, 254));
        paint(c, new StudioTransferPanel("交接讨论", "甲", "乙", "一\n二", "材料", false));
        assertArrayEquals(last, pixels(c, 80, 338, 760, 254));
    }

    @Test void wrapsWithoutLosingGraphemesWhitespaceOrParagraphs() throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            var metrics = c.metrics(18);
            assertEquals(List.of("  甲", "", "    乙", "丙"),
                    StudioTransferPanel.wrap(metrics, "  甲\r\n\n\t乙\r丙\n"));
            String token = "a\u0301𝛼".repeat(300) + "终";
            var lines = StudioTransferPanel.wrap(metrics, token);
            assertTrue(lines.size() > 1);
            assertEquals(token, String.join("", lines));
            var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
            clusters.setText(token);
            int end = 0;
            for (String line : lines) assertTrue(clusters.isBoundary(end += line.length()));
        } finally {
            c.g.dispose();
        }
    }

    private static int[] pixels(StudioCanvas c, int x, int y, int width, int height) {
        return c.frame.getRGB(x, y, width, height, null, 0, width);
    }

    private static void paint(StudioCanvas c, StudioTransferPanel preview, String... navigation) {
        c.g = c.frame.createGraphics();
        try {
            preview.paint(c);
        } finally {
            c.g.dispose();
        }
        var expected = new HashSet<>(Set.of("transfer_confirm", "transfer_cancel"));
        expected.addAll(List.of(navigation));
        var areas = new ArrayList<Rectangle>();
        for (var control : c.controls) {
            assertTrue(expected.remove(control.id()), control.id());
            assertTrue(control.nativeOnly());
            var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertFalse(areas.stream().anyMatch(rect::intersects));
            areas.add(rect);
            assertEquals(control.id(), c.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
        }
        assertTrue(expected.isEmpty(), expected.toString());
    }
}
