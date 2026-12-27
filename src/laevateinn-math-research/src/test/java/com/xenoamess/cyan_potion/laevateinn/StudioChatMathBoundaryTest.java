package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatMathBoundaryTest {
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private int[] render(String text) {
        canvas.g.clearRect(0, 0, 510, 180);
        StudioChatMarkdown.layout(canvas, text, 510).paint(canvas, 0, 0);
        return canvas.frame.getRGB(0, 0, 510, 180, null, 0, 510);
    }

    @Test void mathematicalMinusKeepsItsGlyphAndWorksInSignedScripts() {
        assertEquals("−α ≤ x − 1", StudioChatMath.display("−\\alpha \\le x − 1"));
        assertEquals("x₋₂⁻¹", StudioChatMath.display("x_{−2}^{−1}"));
        assertArrayEquals(render("D−a ≤ x⁻¹"), render("$D−a \\le x^{−1}$"));
        for (String invalid : List.of("x−", "−−1", "x^{−}", "x_{−−2}")) {
            assertNull(StudioChatMath.display(invalid), invalid);
            assertArrayEquals(render("\\$" + invalid + "\\$"), render("$" + invalid + "$"), invalid);
        }
    }

    @Test void pairsOfBackslashesStayLiteralBeforeAnOpeningDelimiter() {
        for (String text : List.of("\\\\(x^2\\)", "\\\\[x^2\\]")) {
            // An unfinished dollar expression displays the whole line verbatim.
            assertArrayEquals(render("$" + text), render("\\$" + text), text);
        }
        assertArrayEquals(render("\\\\(x) 和 y²"), render("\\\\(x) 和 $y^2$"));
        assertArrayEquals(render("\\\\x²"), render("\\\\\\(x^2\\)"));
        assertArrayEquals(render("\\\\x²"), render("\\\\$x^2$"));
        assertArrayEquals(render("\\$x²"), render("\\$$x^2$"));
    }

    @Test void escapedBlockEndDoesNotExposeTheNextLineToMarkdown() {
        for (String block : List.of("\\[\nx\\\\]", "$$\nx\\$$")) {
            assertFalse(Arrays.equals(render(block + "\n**y"), render(block + "\n**y**")), block);
        }
    }
}
