package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Color;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskChannelLayoutTest {
    @ParameterizedTest
    @CsvSource({"DIRECT, Responses direct", "CODEX, Codex"})
    void englishPreviewShowsWhichActionsSupportSteering(StudioExecution.Mode mode, String label) {
        var language = new StudioLanguage();
        assertTrue(language.texts().setLanguage("en"));
        String advice = StudioDesk.manualPreview(language, mode, false, 1);
        String discussion = StudioDesk.manualPreview(language, mode, true, 1);
        assertTrue(advice.contains(label) && advice.contains("No steering"), advice);
        assertTrue(discussion.contains(label) && discussion.contains("no web search"), discussion);
        assertEquals(mode == StudioExecution.Mode.CODEX, discussion.contains("You can steer"), discussion);
    }

    @ParameterizedTest
    @CsvSource({"CODEX, false", "DIRECT, false", "CODEX, true", "DIRECT, true"})
    void savedChannelAndReaderButtonStayLegibleAfterReopening(StudioExecution.Mode mode, boolean changedDefault,
                                                             @TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Finite paths", "How many edges can a simple path contain?");
        var paper = notebook.startReviewed(topic, "stable", 10, Notebook.Harness.valueOf(mode.name()));
        notebook.saveDraft(paper.id(), "Finite paths", "Let the graph have n vertices.");
        if (changedDefault) new StudioExecution(profile).saveAll(mode == StudioExecution.Mode.CODEX
                ? StudioExecution.Mode.DIRECT : StudioExecution.Mode.CODEX);

        try (var s = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0))) {
            s.execute("press", JSON.createObjectNode().put("id", "library"));
            s.execute("press", JSON.createObjectNode().put("id", "book_0"));
            assertEquals(mode, s.activePaperMode);
            if (changedDefault) assertNotEquals(mode, s.execution.mode(StudioExecution.Feature.RESEARCH));
            assertNotNull(s.pdf);
            var actual = new StudioCanvas();
            var expected = new StudioCanvas();
            actual.g = actual.frame.createGraphics();
            expected.g = expected.frame.createGraphics();
            try {
                assertTrue(StudioConversationDesk.active(s));
                s.conversation.paint(actual, s);
                var project = actual.find("project_zip");
                assertNotNull(project);
                assertTrue(project.nativeOnly());
                assertTrue(project.x() + project.w() < 740, "Keep the conversation tab clear");
                assertEquals("project_zip", actual.hit(project.x() + project.w() / 2, project.y() + project.h() / 2));
                expected.button("project_zip", "导出论文工程", project.x(), project.y(), project.w(), project.h(), false, true);
                assertRegion(expected, actual, project.x(), project.y(), project.w(), project.h());
                var reader = actual.find("reader");
                assertNotNull(reader);
                expected.button("reader", "论文 PDF", reader.x(), reader.y(), reader.w(), reader.h(), false, false);
                assertRegion(expected, actual, reader.x(), reader.y(), reader.w(), reader.h());
                assertNotNull(actual.find("auto_start"));
                assertNotNull(actual.find("desk_input"));
                for (String id : new String[]{"discuss", "codex", "note", "target_rate", "pause"}) {
                    assertNull(actual.find(id), id);
                }
                s.execute("press", JSON.createObjectNode().put("id", "reader"));
                assertEquals(ResearchSession.Screen.READER, s.screen);
                s.execute("press", JSON.createObjectNode().put("id", "reader_close"));
                s.execute("press", JSON.createObjectNode().put("id", "paper_tools"));
                s.execute("press", JSON.createObjectNode().put("id", "manuscript"));
                assertTrue(s.manuscriptTools);
                clear(actual);
                StudioDesk.paint(actual, s);
                String channel = StudioDesk.paperChannel(mode);
                expected.text(channel, 1358 - expected.width(channel, 16), 303, 16, new Color(0x143e37));
                assertRegion(expected, actual, 1000, 274, 362, 42);
                for (String id : new String[]{"discuss", "codex", "target_rate"}) {
                    assertNotNull(actual.find(id), id);
                }
                s.execute("press", JSON.createObjectNode().put("id", "research_record"));
                assertEquals(ResearchSession.Screen.RESEARCH, s.screen);
                clear(actual);
                StudioResearch.paint(actual, s);
                for (String id : new String[]{"auto_start", "target_rate", "pause"}) {
                    assertNotNull(actual.find(id), id);
                }
            } finally {
                actual.g.dispose();
                expected.g.dispose();
            }
        }
    }

    private static void clear(StudioCanvas canvas) {
        canvas.controls.clear();
        canvas.g.setBackground(new Color(0, true));
        canvas.g.clearRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
    }

    private static void assertRegion(StudioCanvas expected, StudioCanvas actual, int x, int y, int w, int h) {
        assertArrayEquals(expected.frame.getRGB(x, y, w, h, null, 0, w),
                actual.frame.getRGB(x, y, w, h, null, 0, w));
    }
}
