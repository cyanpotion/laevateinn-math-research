package com.xenoamess.cyan_potion.laevateinn;

import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioMarkdownMathTest {
    private static final Parser PARSER = Parser.builder().extensions(List.of(TablesExtension.create())).build();

    private static StudioMarkdownMath protect(String text) {
        var math = StudioMarkdownMath.protect(text);
        assertEquals(text, math.restore(math.source()));
        return math;
    }

    @Test void onlyDisplayReducesCompleteSupportedFormulas() {
        var math = protect("**\\(\\alpha \\leq \\beta\\)**，$x_{12}^2$，$$2 \\times 6$$ 和 \\[y^{-1}\\]");
        assertEquals("**α ≤ β**，x₁₂²，2 × 6 和 y⁻¹", math.display(math.source()));
        var bold = assertInstanceOf(StrongEmphasis.class, PARSER.parse(math.source()).getFirstChild().getFirstChild());
        var text = assertInstanceOf(Text.class, bold.getFirstChild()).getLiteral();
        assertEquals("\\(\\alpha \\leq \\beta\\)", math.restore(text));
        assertEquals("α ≤ β", math.display(text));
    }

    @Test void unsupportedMathSurvivesEmphasisEntitiesEscapesAndTablePipes() {
        String formula = "$\\frac{a|b}{**x**} \\{1\\} &amp;$";
        var math = protect("| 计算 | 值 |\n|---|---|\n| " + formula + " | $x^2$ |");
        var table = assertInstanceOf(TableBlock.class, PARSER.parse(math.source()).getFirstChild());
        var first = table.getLastChild().getFirstChild().getFirstChild();
        assertEquals(formula, math.display(assertInstanceOf(Text.class, first.getFirstChild()).getLiteral()));
        assertEquals("x²", math.display(assertInstanceOf(Text.class, first.getNext().getFirstChild()).getLiteral()));
        assertNull(first.getNext().getNext());
    }

    @Test void codeDoesNotShareDelimitersWithSurroundingMath() {
        var math = protect("`$5` 和 $x^2$，`\\(y_1\\)`\n\n~~~tex\n$$\n2 \\times 6\n~~~\n\n$y_1$");
        var paragraph = PARSER.parse(math.source()).getFirstChild();
        assertEquals("$5", math.restore(assertInstanceOf(Code.class, paragraph.getFirstChild()).getLiteral()));
        assertEquals(" 和 x²，", math.display(assertInstanceOf(Text.class, paragraph.getFirstChild().getNext()).getLiteral()));
        assertEquals("\\(y_1\\)", math.restore(assertInstanceOf(Code.class, paragraph.getLastChild()).getLiteral()));
        var code = assertInstanceOf(FencedCodeBlock.class, paragraph.getNext());
        assertEquals("$$\n2 \\times 6\n", math.restore(code.getLiteral()));
        assertEquals("y₁", math.display(assertInstanceOf(Text.class, code.getNext().getFirstChild()).getLiteral()));
    }

    @Test void priceRangesAndEscapesDoNotConsumeFollowingMathOrProse() {
        var math = protect("$20 $30，$5.50–$9，$20 and $x^2$，\\$x^2\\$，\\\\(z_1\\\\)，$x$$y$");
        assertEquals("$20 $30，$5.50–$9，$20 and x²，\\$x^2\\$，\\\\(z_1\\\\)，$x$$y$", math.display(math.source()));
        var prices = protect("$5 **含税**，$15 **含运费**");
        var paragraph = PARSER.parse(prices.source()).getFirstChild();
        assertInstanceOf(StrongEmphasis.class, paragraph.getFirstChild().getNext());
        assertInstanceOf(StrongEmphasis.class, paragraph.getLastChild());
    }

    @Test void compactPriceCellsDoNotConsumeThePipeOrTheNextFormula() {
        var math = protect("| 价格 | 数量 |\n|---|---|\n|$5|$x^2$|");
        var table = assertInstanceOf(TableBlock.class, PARSER.parse(math.source()).getFirstChild());
        var first = table.getLastChild().getFirstChild().getFirstChild();
        assertEquals("$5", math.display(assertInstanceOf(Text.class, first.getFirstChild()).getLiteral()));
        assertEquals("x²", math.display(assertInstanceOf(Text.class, first.getNext().getFirstChild()).getLiteral()));
    }

    @Test void anEscapedDollarIsNotAJoinedDelimiterAndSpacedExpressionsRemainReadable() {
        var math = protect("\\$$x_1$，$ x_1 $，$ \\alpha \\leq \\beta $");
        var text = PARSER.parse(math.source()).getFirstChild().getFirstChild();
        assertEquals("$x₁，x₁，α ≤ β", math.display(assertInstanceOf(Text.class, text).getLiteral()));
    }

    @Test void onlySingleExpressionDisplaysCollapseAndCommonMarkStillSeesLineBreaks() {
        for (String line : List.of("\r", "\n", "\r\n")) {
            var math = protect("$$" + line + "  x^2" + line + "$$  " + line + "\\(y_1\\)" + line + "末");
            var first = PARSER.parse(math.source()).getFirstChild().getFirstChild();
            assertEquals("x²", math.display(assertInstanceOf(Text.class, first).getLiteral()));
            assertInstanceOf(HardLineBreak.class, first.getNext());
            assertInstanceOf(SoftLineBreak.class, first.getNext().getNext().getNext());
            String several = "\\[" + line + "x^2" + line + "**z**" + line + "\\]";
            var multi = protect(several);
            assertEquals(several, multi.display(multi.source()));
        }
    }

    @Test void streamingFragmentsStayLiteralEvenWhenTheyHaveMarkdownPunctuation() {
        for (String raw : List.of("$x_1 + **y**", "\\(x_1 + **y**", "$$\nx_1 + **y**", "\\[\nx_1 + **y**")) {
            for (int i = 0; i <= raw.length(); i++) {
                String part = raw.substring(0, i);
                var math = protect(part);
                assertEquals(part, math.display(math.source()));
            }
            var math = protect(raw);
            var only = PARSER.parse(math.source()).getFirstChild().getFirstChild();
            assertNull(only.getNext());
            assertEquals(raw, math.display(assertInstanceOf(Text.class, only).getLiteral()));
        }
    }

    @Test void literalPrivateUseAndEarlierMarkersCannotAliasAnotherFormula() {
        String old = protect("$x^2$").source();
        String literal = old + "\ue0000\ue001 &#xe000;0&#xe001; 𝑥👩‍🔬 ";
        var math = protect(literal + "$y_1$");
        assertEquals(literal + "y₁", math.display(math.source()));
        var first = PARSER.parse(math.source()).getFirstChild().getFirstChild();
        assertEquals(old + "\ue0000\ue001 \ue0000\ue001 𝑥👩‍🔬 y₁",
                math.display(assertInstanceOf(Text.class, first).getLiteral()));
    }

    @Test void ordinaryEscapesStayWithCommonMarkIncludingTheSlashBeforeABacktick() {
        String sample = "\\[q]\n\\`b`";
        for (String raw : List.of(sample, "\\[q](/file)\n\\`b`", "\\[q]: /file\n\\&ouml;",
                "\\(普通文字) **正文**", "\\(普通文字 \\`b`", "\\[\n下一行\n**正文**", "$20 **含税** \\&")) {
            assertEquals(raw, protect(raw).source());
        }
        var first = PARSER.parse(protect(sample).source()).getFirstChild().getFirstChild();
        assertEquals("[q]", assertInstanceOf(Text.class, first).getLiteral());
        assertInstanceOf(SoftLineBreak.class, first.getNext());
        assertEquals("`b`", assertInstanceOf(Text.class, first.getNext().getNext()).getLiteral());
    }

    @Test void anUnfinishedExpressionDoesNotCaptureLaterMarkdownOrAnotherOpener() {
        for (String fragment : List.of("\\[\nx_1 + **y**", "\\(x_1 + **y**", "$$\nx_1 + **y**")) {
            var math = protect(fragment + "\n**正文** $y_1$");
            var first = PARSER.parse(math.source()).getFirstChild().getFirstChild();
            assertEquals(fragment, math.display(assertInstanceOf(Text.class, first).getLiteral()));
            var line = assertInstanceOf(SoftLineBreak.class, first.getNext());
            var bold = assertInstanceOf(StrongEmphasis.class, line.getNext());
            assertEquals(" y₁", math.display(assertInstanceOf(Text.class, bold.getNext()).getLiteral()));
        }
        var math = protect("\\[q] 后接 \\[x^2\\] 和 \\(q) 后接 \\(y_1\\)");
        assertEquals("\\[q] 后接 x² 和 \\(q) 后接 y₁", math.display(math.source()));
        var hard = protect("\\(x_1  \n下一行");
        assertInstanceOf(HardLineBreak.class, PARSER.parse(hard.source()).getFirstChild().getFirstChild().getNext());
    }

    @Test void partialMarkerNeverConsumesTheNextIntactFormula() {
        var math = protect("$x^2$");
        String token = math.source();
        for (int i = 0; i < token.length(); i++) {
            String fragment = token.substring(0, i);
            assertEquals(fragment + "x²", math.display(fragment + token));
            assertEquals(fragment + " … $x^2$", math.restore(fragment + " … " + token));
        }
    }

    @Test @Timeout(10) void longRunsAndUnmatchedOpenersDoNotRescanTheRemainder() {
        String raw = "$5 ".repeat(60_000) + "\\(".repeat(60_000) + "\n" + "$x^2$ ".repeat(12_000);
        var math = protect(raw);
        assertEquals(raw.replace("$x^2$", "x²"), math.display(math.source()));
    }
}
