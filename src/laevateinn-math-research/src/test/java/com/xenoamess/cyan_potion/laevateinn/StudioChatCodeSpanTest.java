package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatCodeSpanTest {
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private int[] render(String text) {
        canvas.g.clearRect(0, 0, 640, 300);
        StudioChatMarkdown.layout(canvas, text, 640).paint(canvas, 0, 0);
        return canvas.frame.getRGB(0, 0, 640, 300, null, 0, 640);
    }

    @Test void onlyAnEqualBacktickRunEndsInlineCodeInsideEmphasis() {
        String code = "a``b \\* **c** $x^2$ \\\\";
        assertArrayEquals(render("**看**```" + code + "```** 得 y²**"),
                render("**看`" + code + "` 得 $y^2$**"));
        assertArrayEquals(render("例 ```" + code + "```"), render("例 `" + code));
    }

    @Test void aBacktickSpanAtLineStartDoesNotSwallowTheNextFormulaAsFencedCode() {
        String code = "x`y \\(a^2\\) **z**";
        assertArrayEquals(render("``" + code + "``\nx²"), render("```" + code + "```\n$x^2$"));
    }

    @Test void shorterRunsAndMathMarkersAreLiteralInsideLongFences() {
        String code = "```\n$$\n\\alpha \\* **y**\n$$\n\\[";
        String fenced = "````tex\n" + code + "\n````\n$x^2$";
        assertArrayEquals(render("~~~~\n" + code + "\n~~~~\nx²"), render(fenced));
        assertFalse(Arrays.equals(render(fenced), render(fenced.replace("\\* **y**", "* y"))));
    }
}
