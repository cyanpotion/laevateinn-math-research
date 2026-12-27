package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.awt.Color;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskChannelLayoutTest {
    @ParameterizedTest @EnumSource(StudioExecution.Mode.class)
    void savedChannelAndReaderButtonStayLegibleAfterReopening(StudioExecution.Mode mode, @TempDir Path home)
            throws Exception {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Finite paths", "How many edges can a simple path contain?");
        var paper = notebook.startReviewed(topic, "stable", 10, Notebook.Harness.valueOf(mode.name()));
        notebook.saveDraft(paper.id(), "Finite paths", "Let the graph have n vertices.");
        new StudioExecution(profile).saveAll(mode == StudioExecution.Mode.CODEX
                ? StudioExecution.Mode.DIRECT : StudioExecution.Mode.CODEX);

        try (var s = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0))) {
            s.execute("press", JSON.createObjectNode().put("id", "library"));
            s.execute("press", JSON.createObjectNode().put("id", "book_0"));
            assertEquals(mode, s.activePaperMode);
            assertNotNull(s.pdf);
            var actual = new StudioCanvas();
            var expected = new StudioCanvas();
            actual.g = actual.frame.createGraphics();
            expected.g = expected.frame.createGraphics();
            try {
                StudioDesk.paint(actual, s);
                var reader = actual.find("reader");
                assertNotNull(reader);
                expected.button("reader", "放大阅读", reader.x(), reader.y(), reader.w(), reader.h(), true, false);
                assertRegion(expected, actual, reader.x(), reader.y(), reader.w(), reader.h());
                String channel = StudioDesk.paperChannel(mode);
                expected.text(channel, 1358 - expected.width(channel, 16), 303, 16, new Color(0x143e37));
                assertRegion(expected, actual, 1000, 274, 362, 42);
            } finally {
                actual.g.dispose();
                expected.g.dispose();
            }
            s.execute("press", JSON.createObjectNode().put("id", "reader"));
            assertEquals(ResearchSession.Screen.READER, s.screen);
        }
    }

    private static void assertRegion(StudioCanvas expected, StudioCanvas actual, int x, int y, int w, int h) {
        assertArrayEquals(expected.frame.getRGB(x, y, w, h, null, 0, w),
                actual.frame.getRGB(x, y, w, h, null, 0, w));
    }
}
