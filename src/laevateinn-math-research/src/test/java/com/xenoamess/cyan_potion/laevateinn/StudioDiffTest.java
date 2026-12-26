package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDiffTest {
    @Test void twoAdjacentManuscriptsKeepOriginalLineNumbersAfterAnInsertion() {
        var view = new StudioDiff("Theorem\nProof\nA = 3\nQED\nNotes\n",
                "Abstract\nTheorem\nProof\nA = 4\nQED\n");
        assertEquals(List.of(
                new StudioDiff.Row(0, "", 1, "Abstract"),
                new StudioDiff.Row(3, "A = 3", 4, "A = 4"),
                new StudioDiff.Row(5, "Notes", 0, "")), view.pageRows(0));
    }

    @Test void repeatedLabelsAndBlankLinesSurviveAlignment() {
        var view = new StudioDiff("A\n\nB\nB\nC", "A\nB\nB\nD\nC");
        assertEquals(List.of(new StudioDiff.Row(2, "", 0, ""), new StudioDiff.Row(0, "", 4, "D")),
                view.pageRows(0));
        assertEquals(List.of(new StudioDiff.Row(0, "", 1, "")), new StudioDiff("", "\n").pageRows(0));
        assertEquals(List.of(new StudioDiff.Row(1, "A ", 1, "A")), new StudioDiff("A ", "A").pageRows(0));
    }

    @Test void unchangedSourceAndLineEndingOnlyChangesNeedNoPageTurn() throws IOException {
        var canvas = new StudioCanvas();
        for (String value : List.of("A\nB\n", "A\r\nB\r\n", "A\nB")) {
            var view = new StudioDiff("A\nB\n", value);
            assertEquals(1, view.pages());
            assertTrue(view.pageRows(0).isEmpty());
            assertEquals(Set.of("diff_close"), paint(canvas, view, 0));
        }
    }

    @Test void longLinesWrapOnCodePointBoundariesAndKeepTheirLineNumbers() {
        String original = "a".repeat(49) + "𝛑\t".repeat(173);
        String replacement = "line with 𝑥";
        var view = new StudioDiff(original, replacement);
        var parts = IntStream.range(0, view.pages()).boxed().flatMap(p -> view.pageRows(p).stream()).toList();
        assertTrue(parts.size() > 1);
        assertTrue(parts.stream().allMatch(r -> r.oldLine() == 1
                && !Character.isHighSurrogate(r.oldText().charAt(r.oldText().length() - 1))));
        assertTrue(parts.stream().skip(1).allMatch(r -> r.newLine() == 0));
        assertEquals(original, parts.stream().map(StudioDiff.Row::oldText).collect(Collectors.joining()));
        assertEquals(replacement, parts.getFirst().newText());
    }

    @Test void readableColumnsWrapEnglishWordsAndLeaveTheAdjacentGutterClear() throws IOException {
        String text = "Two copies fit into an n by (n + 1) rectangle. The total is n(n + 1)/2.";
        var view = new StudioDiff(text, "");
        var rows = view.pageRows(0);
        assertTrue(rows.stream().allMatch(row -> row.oldText().length() <= 37 && row.oldLine() == 1));
        assertTrue(rows.get(1).oldText().startsWith("rectangle."));
        assertEquals(text, rows.stream().map(StudioDiff.Row::oldText).collect(Collectors.joining()));
        var canvas = new StudioCanvas();
        paint(canvas, new StudioDiff("W".repeat(100), ""), 0);
        for (int y = 214; y < 300; y++) {
            assertEquals(0, canvas.frame.getRGB(713, y));
        }
    }

    @Test void largeChangedRegionUsesBoundedAlignmentAndPreservesInteriorMatches() {
        String interior = "same\n".repeat(60_000);
        var view = new StudioDiff("removed\n" + interior + "end", "added\n" + interior + "after");
        assertEquals(List.of(new StudioDiff.Row(1, "removed", 1, "added"),
                new StudioDiff.Row(60002, "end", 60002, "after")), view.pageRows(0));
        assertEquals(1, new StudioDiff("\n".repeat(200_000), "x").pages());
        assertEquals(1, new StudioDiff("x".repeat(4_000_001), "y").pages());
    }

    @Test void navigationIsLimitedToExistingPagesAndCurrentBounds() throws IOException {
        var canvas = new StudioCanvas();
        var view = new StudioDiff("", "Lemma\n".repeat(29));
        assertEquals(3, view.pages());
        assertEquals(Set.of("diff_close", "diff_next"), paint(canvas, view, -1));
        assertEquals(Set.of("diff_close", "diff_prev", "diff_next"), paint(canvas, view, 1));
        assertEquals(Set.of("diff_close", "diff_prev"), paint(canvas, view, Integer.MAX_VALUE));
        assertEquals(29, view.pageRows(2).getFirst().newLine());
    }

    private static Set<String> paint(StudioCanvas canvas, StudioDiff view, int page) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            view.paint(canvas, page);
        } finally {
            canvas.g.dispose();
        }
        var names = new HashSet<String>();
        for (var c : canvas.controls) {
            assertTrue(names.add(c.id()));
            assertFalse(c.nativeOnly());
            assertTrue(new Rectangle(48, 100, 1344, 638).contains(c.x(), c.y(), c.w(), c.h()));
            assertEquals(c.id(), canvas.hit(c.x() + c.w() / 2, c.y() + c.h() / 2));
        }
        return names;
    }
}
