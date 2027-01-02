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

    @Test void noteFollowsTheCurrentLanguageWithoutRecreatingTheDiff() throws IOException {
        var canvas = new StudioCanvas();
        var changed = new StudioDiff("a", "b");
        var identical = new StudioDiff("a", "a");
        var newline = new StudioDiff("a", "a\n");
        assertTrue(changed.note(canvas).startsWith("只列变更行"));
        canvas.language.texts().setLanguage("en");
        assertTrue(changed.note(canvas).startsWith("Changed lines only"));
        assertEquals("The two source files are identical.", identical.note(canvas));
        assertTrue(newline.note(canvas).startsWith("Only line endings"));
        canvas.language.texts().setLanguage("zh-CN");
        assertEquals("两版源码完全相同", identical.note(canvas));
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

    @Test void pageBreakCannotDetachTheChangedAccentFromItsMathVariable() {
        String prefix = "a".repeat(37 * 13 - 1) + "x";
        String original = prefix + "\u0302\u0301 and y";
        String revised = prefix + "\u0307 and y";
        var view = new StudioDiff("Head\n" + original + "\nBoundary\nOld",
                "Inserted\nHead\n" + revised + "\nBoundary\nNew");
        assertTrue(view.pages() > 1);
        var rows = IntStream.range(0, view.pages()).boxed().flatMap(page -> view.pageRows(page).stream()).toList();
        assertEquals(new StudioDiff.Row(0, "", 1, "Inserted"), rows.getFirst());
        assertEquals(new StudioDiff.Row(4, "Old", 5, "New"), rows.getLast());
        var parts = rows.subList(1, rows.size() - 1);
        assertTrue(parts.stream().allMatch(r -> r.oldLine() == 2 && r.newLine() == 3));
        assertEquals(original, parts.stream().map(StudioDiff.Row::oldText).collect(Collectors.joining()));
        assertEquals(revised, parts.stream().map(StudioDiff.Row::newText).collect(Collectors.joining()));
        assertTrue(parts.stream().anyMatch(r -> r.oldText().contains("x\u0302\u0301")
                && r.newText().contains("x\u0307")));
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

    @Test void movingAPragraphDoesNotTurnTheUnchangedManuscriptIntoThousandsOfReplacements() {
        String body = IntStream.rangeClosed(1, 1500).mapToObj(n -> "Lemma " + n + "\n")
                .collect(Collectors.joining());
        String paragraph = "Moved proof\nx = y\n";
        for (boolean reversed : List.of(false, true)) {
            String previous = reversed ? body + paragraph : paragraph + body;
            String current = reversed ? paragraph + body : body + paragraph;
            var diff = new StudioDiff("Start\n" + previous + "End", "Start\n" + current + "End");
            assertEquals(1, diff.pages());
            int old = reversed ? 1502 : 2;
            int next = reversed ? 2 : 1502;
            var rows = diff.pageRows(0);
            assertEquals(4, rows.size());
            assertTrue(rows.containsAll(List.of(
                    new StudioDiff.Row(old, "Moved proof", 0, ""),
                    new StudioDiff.Row(old + 1, "x = y", 0, ""),
                    new StudioDiff.Row(0, "", next, "Moved proof"),
                    new StudioDiff.Row(0, "", next + 1, "x = y"))));
        }
    }

    @Test void separateEquationEditsLeaveTheUnchangedMiddleUnshadedAcrossWrappedRows() throws IOException {
        var canvas = new StudioCanvas();
        String middle = "a".repeat(110);
        var diff = new StudioDiff("1+" + middle + "≤2", "3+" + middle + "≤4");
        paint(canvas, diff, 0);
        int last = diff.pageRows(0).size() - 1;
        assertTrue(last >= 2);
        for (int color : List.of(0xf2b398, 0x94d4b1)) {
            assertFalse(pixels(canvas, color, 214, 30).isEmpty());
            assertTrue(pixels(canvas, color, 245, 30).isEmpty());
            assertFalse(pixels(canvas, color, 214 + last * 31, 30).isEmpty());
        }
    }

    @Test void oneSymbolEquationStillGetsAVisibleReplacementHighlight() throws IOException {
        var canvas = new StudioCanvas();
        var diff = new StudioDiff("≤", "≥");
        paint(canvas, diff, 0);
        assertFalse(pixels(canvas, 0xf2b398, 214, 30).isEmpty());
        assertFalse(pixels(canvas, 0x94d4b1, 214, 30).isEmpty());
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

    @Test void aSingleChangedMathSymbolIsVisibleAfterAFullPageAndATab() throws IOException {
        var canvas = new StudioCanvas();
        String prefix = "p".repeat(37 * 14) + "\t0 ";
        var diff = new StudioDiff(prefix + "< n", prefix + "= n");
        paint(canvas, diff, 0);
        assertTrue(pixels(canvas, 0xf2b398, 214, 14 * 31).isEmpty());
        assertTrue(pixels(canvas, 0x94d4b1, 214, 14 * 31).isEmpty());
        paint(canvas, diff, 1);
        var changed = pixels(canvas, 0xf2b398, 214, 30);
        assertTrue(changed.width > 5 && changed.width < 24, changed.toString());
        assertTrue(changed.x >= 185 + 4 * 10 && changed.x < 185 + 4 * 17, changed.toString());
        changed.translate(730 - 76, 0);
        assertEquals(changed, pixels(canvas, 0x94d4b1, 214, 30));
    }

    @Test void insertingAQuantifierDoesNotHighlightTheWholeReflowedParagraph() throws IOException {
        var canvas = new StudioCanvas();
        String suffix = " pairs are adjacent in the following finite graph.".repeat(4);
        var diff = new StudioDiff("Then" + suffix, "Then all" + suffix);
        paint(canvas, diff, 0);
        assertTrue(pixels(canvas, 0xf2b398, 214, 14 * 31).isEmpty());
        var changed = pixels(canvas, 0x94d4b1, 214, 14 * 31);
        assertTrue(changed.width >= 34 && changed.width < 82, changed.toString());
        assertTrue(changed.y + changed.height <= 245);
        assertEquals("Then all" + suffix, diff.pageRows(0).stream()
                .map(StudioDiff.Row::newText).collect(Collectors.joining()));
    }

    @Test void overlayChangesHighlightTheBaseAndDoNotSplitMathematicalLetters() throws IOException {
        var canvas = new StudioCanvas();
        var diff = new StudioDiff("Let 𝑥\u0302 be fixed.", "Let 𝑥\u0307 be fixed.");
        paint(canvas, diff, 0);
        var before = pixels(canvas, 0xf2b398, 214, 30);
        var after = pixels(canvas, 0x94d4b1, 214, 30);
        assertTrue(before.width > 0 && before.width < 45, before.toString());
        assertTrue(after.width > 0 && after.width < 45, after.toString());
    }

    private static Rectangle pixels(StudioCanvas canvas, int color, int top, int height) {
        var bounds = new Rectangle(0, 0, -1, -1);
        for (int y = top; y < top + height; y++) {
            for (int x = 76; x < 1364; x++) {
                if (canvas.frame.getRGB(x, y) == (0xff000000 | color)) bounds.add(x, y);
            }
        }
        return bounds;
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
