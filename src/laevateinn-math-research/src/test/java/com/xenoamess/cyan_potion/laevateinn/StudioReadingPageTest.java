package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import org.junit.jupiter.api.Test;

import java.awt.AlphaComposite;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioReadingPageTest {
    private final StudioReadingPage page = new StudioReadingPage();
    private static final Passage SOURCE = new Passage(3, 2, "For every integer n, n + 1 is an integer.");
    private static final Entry ENTRY = new Entry("自动译文 A", "批注", "本机修订 B");

    @Test void onlyLocalControlsCanNavigateOrEditAndBusyWorkCannotStartAnotherRequest() throws IOException {
        var c = new StudioCanvas();
        var expected = new HashSet<>(Set.of("reading_source", "reading_chinese", "reading_parallel",
                "reading_notes", "reading_edit", "reading_translate", "reading_all", "reading_pdf", "reading_jump"));
        expected.add("reading_next");
        assertEquals(expected, paint(c, SOURCE, null, "source", 0, true, List.of()));
        expected.add("reading_prev");
        assertEquals(expected, paint(c, SOURCE, null, "parallel", 1, true, List.of(2)));
        expected.remove("reading_next");
        assertEquals(expected, paint(c, SOURCE, ENTRY, "chinese", 1999, true, List.of()));
        assertTrue(paint(c, SOURCE, ENTRY, "notes", 1, false, List.of()).isEmpty());
    }

    @Test void parallelReadingStacksInCompactWindowsAndChineseShowsBothVersions() throws IOException {
        var c = new StudioCanvas();
        for (boolean compact : List.of(false, true)) {
            c.compactReader = compact;
            int x = compact ? 85 : 749, y = compact ? 433 : 226;
            paint(c, SOURCE, ENTRY, "parallel", 1, true, List.of());
            var original = pixels(c, 85, 226, 540, 65);
            var correction = pixels(c, x, y, 540, 65);
            assertFalse(Arrays.equals(original, correction));
            paint(c, SOURCE, ENTRY, "chinese", 1, true, List.of());
            assertArrayEquals(correction, pixels(c, 85, 226, 540, 65));
            var automatic = pixels(c, x, y, 540, 65);
            assertFalse(Arrays.equals(automatic, correction));
            paint(c, SOURCE, new Entry(ENTRY.translation(), "", ""), "parallel", 1, true, List.of());
            assertArrayEquals(original, pixels(c, 85, 226, 540, 65));
            assertArrayEquals(automatic, pixels(c, x, y, 540, 65));
        }
    }

    @Test void longRevisionsAndNotesReachTheirLastLineAndResetToTheFirst() throws IOException {
        var c = new StudioCanvas();
        c.compactReader = true;
        var longText = new Entry("原有译文", "看原页\n".repeat(990) + "末注", "公式\n".repeat(2400) + "末行 𝛼");
        var first = paint(c, SOURCE, longText, "chinese", 1, true, List.of());
        assertTrue(first.contains("reading_down"));
        assertFalse(first.contains("reading_up"));
        var original = pixels(c, 85, 226, 540, 115);
        var automatic = pixels(c, 85, 433, 540, 115);
        page.turn(1);
        assertTrue(paint(c, SOURCE, longText, "chinese", 1, true, List.of()).contains("reading_up"));
        page.turn(Integer.MAX_VALUE);
        var last = paint(c, SOURCE, longText, "chinese", 1, true, List.of());
        assertFalse(last.contains("reading_down"));
        assertArrayEquals(automatic, pixels(c, 85, 433, 540, 115));
        var finalLine = pixels(c, 85, 226, 540, 115);
        assertFalse(Arrays.equals(original, finalLine));
        page.reset();
        assertEquals(first, paint(c, SOURCE, longText, "chinese", 1, true, List.of()));
        assertArrayEquals(original, pixels(c, 85, 226, 540, 115));
        paint(c, SOURCE, new Entry("原有译文", "", "末行 𝛼"), "chinese", 1, true, List.of());
        assertArrayEquals(finalLine, pixels(c, 85, 226, 540, 115));

        paint(c, SOURCE, longText, "notes", 1, true, List.of());
        page.turn(Integer.MAX_VALUE);
        assertFalse(paint(c, SOURCE, longText, "notes", 1, true, List.of()).contains("reading_down"));
        var lastNote = pixels(c, 85, 226, 540, 115);
        paint(c, SOURCE, new Entry("", "末注", ""), "notes", 1, true, List.of());
        assertArrayEquals(lastNote, pixels(c, 85, 226, 540, 115));
    }

    @Test void warningsTrackTheDisplayedTextAndLongPageListsStayInsideThePaper() throws IOException {
        var c = new StudioCanvas();
        var source = new Passage(300, 2000, "For every integer n, n > 0 if and only if n is not negative.");
        var unreadable = IntStream.range(1, 300).boxed().toList();
        paint(c, source, new Entry("", "", source.text()), "parallel", 1998, true, List.of());
        var clean = pixels(c, 64, 580, 1312, 32);
        var other = new Entry("1", "批注", "");
        paint(c, source, other, "parallel", 1998, true, unreadable);
        assertFalse(Arrays.equals(clean, pixels(c, 64, 580, 1312, 32)));
        var notice = pixels(c, 1000, 613, 376, 34);
        paint(c, source, other, "parallel", 1998, true, List.of());
        assertFalse(Arrays.equals(notice, pixels(c, 1000, 613, 376, 34)));
        paint(c, source, new Entry("1", "", source.text()), "parallel", 1998, true, List.of());
        assertArrayEquals(clean, pixels(c, 64, 580, 1312, 32));
        paint(c, source, new Entry("1", "", source.text()), "chinese", 1998, true, unreadable);
        assertFalse(Arrays.equals(clean, pixels(c, 64, 580, 1312, 32)));
        for (int[] edge : List.of(pixels(c, 0, 0, 1440, 106), pixels(c, 0, 728, 1440, 172),
                pixels(c, 0, 106, 55, 622), pixels(c, 1380, 106, 60, 622))) {
            assertTrue(Arrays.stream(edge).allMatch(pixel -> pixel == 0));
        }
    }

    private static int[] pixels(StudioCanvas c, int x, int y, int w, int h) {
        return c.frame.getRGB(x, y, w, h, null, 0, w);
    }

    private Set<String> paint(StudioCanvas c, Passage p, Entry entry, String mode, int index, boolean idle,
                              List<Integer> unreadable) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.setComposite(AlphaComposite.Clear);
            c.g.fillRect(0, 0, 1440, 900);
            c.g.setComposite(AlphaComposite.SrcOver);
            c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            c.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            page.paint(c, p, entry, mode, index, 2000, 1999, unreadable, idle);
        } finally {
            c.g.dispose();
        }
        var names = new HashSet<String>();
        var bounds = new ArrayList<Rectangle>();
        for (var item : c.controls) {
            assertTrue(names.add(item.id()));
            assertTrue(item.nativeOnly());
            var rect = new Rectangle(item.x(), item.y(), item.w(), item.h());
            assertTrue(new Rectangle(55, 106, 1325, 622).contains(rect));
            assertFalse(bounds.stream().anyMatch(rect::intersects));
            assertEquals(item.id(), c.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
            bounds.add(rect);
        }
        return names;
    }
}
