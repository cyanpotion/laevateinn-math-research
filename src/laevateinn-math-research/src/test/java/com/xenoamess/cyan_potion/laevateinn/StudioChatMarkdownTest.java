package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatMarkdownTest {
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
        canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private StudioChatMarkdown measure(String value, int width) {
        return StudioChatMarkdown.layout(canvas, value, width);
    }

    private int[] render(String value) {
        canvas.g.clearRect(0, 0, 510, 180);
        measure(value, 510).paint(canvas, 0, 0);
        return canvas.frame.getRGB(0, 0, 510, 180, null, 0, 510);
    }

    @Test void streamedEmphasisShowsTheWordsWithoutMarkdownDelimiters() {
        var complete = render("先填**12 格**");
        assertTrue(Arrays.stream(complete).anyMatch(pixel -> pixel == 0xff143e37));
        assertFalse(Arrays.equals(complete, render("先填12 格")));
        for (String part : List.of("先填**12 格", "先填**12 格*", "先填__12 格__")) {
            assertArrayEquals(complete, render(part));
        }
        assertArrayEquals(render("先填"), render("先填*"));
        assertArrayEquals(render("先填"), render("先填**"));
        assertArrayEquals(render("# 先填12 格"), render("# 先填**12 格**"));
        assertFalse(Arrays.equals(complete, render("先填\\*\\*12 格\\*\\*")));
    }

    @Test void inlineCodeFencedBlocksAndEquationsKeepTheirSource() {
        assertArrayEquals(render("`x**2 + **12 格**`"), render("`x**2 + **12 格**"));
        assertFalse(Arrays.equals(render("`**12 格**`"), render("`12 格`")));
        String code = "    **12 格**\n\n\t# title";
        var fenced = render("```lean\n" + code + "\n```");
        assertArrayEquals(fenced, render("~~~\n" + code));
        assertArrayEquals(fenced, render("```\r\n" + code.replace("\t", "    ") + "\r\n```"));
        assertFalse(Arrays.equals(fenced, render("```\n" + code.stripLeading())));
        assertArrayEquals(render("$x**2 + **12 格**$"), render("\\$x\\*\\*2 + \\*\\*12 格\\*\\*\\$"));
        assertFalse(Arrays.equals(render("\\(x**2 + **12 格**\\)"), render("\\(x**2 + 12 格\\)")));
        assertFalse(Arrays.equals(render("\\[\n**12 格**\n\\]"), render("\\[\n12 格\n\\]")));
        assertArrayEquals(render("x**2"), render("x\\*\\*2"));
    }

    @Test void completeSimpleInlineAndStandaloneEquationsDrawEquivalentSymbols() {
        assertArrayEquals(render("2 × 6 = 12，仍然是 **12 格**。"), render("$2 \\times 6 = 12$，仍然是 **12 格**。"));
        assertArrayEquals(render("**π ≈ 3.14**，α ≤ β"), render("**\\(\\pi \\approx 3.14\\)**，$\\alpha \\leq \\beta$"));
        assertArrayEquals(render("答案 x₁₂² + y⁻¹ ≠ 0"), render("答案 $x_{12}^2 + y^{-1} \\neq 0$"));
        assertArrayEquals(render("x ∈ ℝ，A ∩ B = ∅"), render("$x \\in \\mathbb{R}$，$A \\cap B = \\emptyset$"));
        assertArrayEquals(render("A = {1,2} ⊆ ℕ"), render("\\(A = \\{1,2\\} \\subseteq \\mathbb{N}\\)"));
        for (var display : List.of("$$2 \\times 6 = 12$$", "\\[2 \\times 6 = 12\\]",
                "\\[\n  2 \\times 6 = 12\n\\]", "$$\r\n2 \\times 6 = 12\r\n$$")) {
            assertArrayEquals(render("2 × 6 = 12"), render(display), display);
        }
    }

    @Test void unsupportedCommandsIncompleteExpressionsAndCodeStayLiteral() {
        for (var formula : List.of("\\frac{a}{b} \\times 2", "x \\unknown \\pi", "\\timesx", "x \\alphaX",
                "\\begin{matrix} 2 \\times 3 & b \\end{matrix}", "\\newcommand{\\A}{1}", "\\input{file}",
                "x^{a}", "x^{}", "x_{1", "x^2^3", "x^12", "_4", "(a+b]", "x +", "1.2.3", "x \\times")) {
            assertNull(StudioChatMath.display(formula), formula);
            assertArrayEquals(render("\\$" + formula + "\\$"), render("$" + formula + "$"), formula);
        }
        assertArrayEquals(render("\\$2 \\times 6"), render("$2 \\times 6"));
        assertArrayEquals(render("\\$\\$\n2 \\times 6\nx=12\n\\$\\$"), render("$$\n2 \\times 6\nx=12\n$$"));
        assertArrayEquals(render("\\$\\$\n2 \\times 6"), render("$$\n2 \\times 6"));
        assertArrayEquals(render("\\$20 \\$30"), render("$20 $30"));
        assertArrayEquals(render("\\$x\\$\\$y\\$"), render("$x$$y$"));
        assertFalse(Arrays.equals(render("`$2 \\times 6$`"), render("`2 × 6`")));
        assertFalse(Arrays.equals(render("```\n$2 \\times 6$\n```"), render("```\n2 × 6\n```")));
    }

    @Test void paragraphsListsAndCodeUseDistinctSpacingAndHangingIndentation() {
        int plain = measure("研究", 400).height();
        assertTrue(plain >= 30);
        assertTrue(measure("# 问题", 400).height() > plain);
        assertTrue(measure("一\n\n二", 400).height() > measure("一\n二", 400).height());
        assertArrayEquals(render("一\n\n二"), render("  一 \r\n \r\n\r\n二  "));
        assertArrayEquals(render("一\n二\n三"), render("一\u2028二\u2029三"));
        assertArrayEquals(render("- 逐项核对"), render("* 逐项核对"));
        assertFalse(Arrays.equals(render("1. 逐项核对"), render("2. 逐项核对")));
        var item = measure("2. 对每个元素分别验证条件，确保每一个分支的结论都经过验证。", 170);
        assertTrue(item.height() > 2 * plain);
        item.paint(canvas, 0, 250);
        var gutter = canvas.frame.getRGB(0, 250 + plain + 5, 18, item.height() - plain - 5, null, 0, 18);
        assertTrue(Arrays.stream(gutter).allMatch(pixel -> pixel == 0));
    }

    @Test void layoutBeforeTheFirstFrameKeepsTheCanvasUntouched() {
        var g = canvas.g;
        int expected = measure("**12 格**\n- 继续研究", 250).height();
        canvas.g = null;
        try {
            assertEquals(expected, measure("**12 格**\n- 继续研究", 250).height());
            assertNull(canvas.g);
        } finally {
            canvas.g = g;
        }
    }

    @Test void evenTinyWidthsKeepCombiningMarksEmojiAndSurrogatesTogether() {
        for (String unit : List.of("树", "a\u0301", "𝔽", "👩‍🔬", "🇨🇳")) {
            var one = measure(unit, 0);
            assertEquals(measure(unit, 580).height(), one.height(), unit);
            assertEquals(one.height() * 2, measure(unit + unit, 1).height(), unit);
        }
        assertDoesNotThrow(() -> measure("半个代理项 \ud83d", 60).paint(canvas, 0, 0));
        var longWord = "https://example.invalid/" + "a".repeat(2400);
        assertTrue(measure(longWord, 280).height() > measure(longWord, 640).height());
    }

    @Test void clippingAndGraphicsStateSurviveScrollingPastALongInertMessage() {
        String source = "[资料](https://example.invalid)\n<img src='file:///example'>\n".repeat(100);
        var message = measure(source + "**这里是最后一行**", 260);
        int last = measure("**这里是最后一行**", 260).height();
        var g = canvas.g;
        var visible = new Rectangle(43, 110, 205, last);
        g.setClip(visible);
        g.setColor(Color.MAGENTA);
        var font = g.getFont();
        var transform = g.getTransform();
        message.paint(canvas, 31, visible.y + last - message.height());
        assertEquals(visible, g.getClipBounds());
        assertEquals(Color.MAGENTA, g.getColor());
        assertEquals(font, g.getFont());
        assertEquals(transform, g.getTransform());
        assertTrue(canvas.controls.isEmpty());
        var result = canvas.frame.getRGB(0, 0, 300, 180, null, 0, 300);
        assertTrue(Arrays.stream(result).anyMatch(pixel -> pixel != 0));
        g.setClip(null);
        g.clearRect(0, 0, 300, 180);
        g.setClip(visible);
        measure("**这里是最后一行**", 260).paint(canvas, 31, visible.y);
        assertArrayEquals(result, canvas.frame.getRGB(0, 0, 300, 180, null, 0, 300));
    }
}
