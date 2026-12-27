package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
class StudioReproductionTest {
    @TempDir Path root;

    /** Give the session's notebook and the portable rebuild the same isolated game installation. */
    static void installReproductionRules(Path home) throws IOException {
        Path bundled = Path.of("math_research_public");
        if (!Files.isDirectory(bundled)) bundled = Path.of("src/laevateinn-math-research").resolve(bundled);
        var rules = new RuleLoader(bundled).snapshot("reproduction", RuleLoader.Role.COORDINATOR);
        for (String file : rules.paths()) {
            Path copy = home.resolve("math_research_public").resolve(file);
            Files.createDirectories(copy.getParent());
            Files.copy(bundled.resolve(file), copy);
        }
    }

    private static final class Editor implements ResearchSession.Prompt {
        private Consumer<String> next;
        private String text;

        @Override public void request(String title, String initial, Consumer<String> accept) {
            assertNull(next);
            text = initial;
            next = accept;
        }

        void confirm(ResearchSession room, String value) throws InterruptedException {
            var reply = next;
            next = null;
            reply.accept(value);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            while (room.researchInProgress() && System.nanoTime() < until) {
                room.tick();
                Thread.sleep(20);
            }
            assertFalse(room.researchInProgress());
        }
    }

    @Test void requiresExplicitReviewForEachNewBuildAndRecheck() throws Exception {
        installReproductionRules(root);
        try (var room = new ResearchSession(root, root.resolve("profile"), false)) {
            var editor = new Editor();
            room.editor = editor;
            var book = room.notebook;
            var paper = book.start(book.topics().add("Test path", "How many edges?").id(), "stable");
            String body = "A path with one vertex has no edges.";
            room.paper = book.saveDraft(paper.id(), "Counting edges", body);
            room.kind = Notebook.Kind.NOTES;
            room.screen = ResearchSession.Screen.PAPER_TOOLS;
            room.edition = 1;
            Path out = root.resolve("test.zip");
            StudioExport.rebuild(room, root);
            awaitPreview(room, editor, out);
            assertTrue(editor.text.contains(body));
            assertTrue(editor.text.contains("SHA-256"));
            editor.confirm(room, editor.text + " changed");
            assertFalse(Files.exists(out));
            StudioExport.rebuild(room, root);
            awaitPreview(room, editor, out);
            editor.confirm(room, editor.text);
            if (!TexCompiler.available()) {
                assertFalse(Files.exists(out));
                assertTrue(room.report.contains("缺少可用的本机 pdfLaTeX"), room.report);
                assertTrue(room.report.contains("字体映射"));
                return;
            }
            assertTrue(Files.isRegularFile(out), room.report);
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("手录笔记"));
            assertFalse(room.report.contains(out.toString()));
            room.screen = ResearchSession.Screen.PAPER_TOOLS;
            StudioExport.verify(room, root);
            editor.confirm(room, out.toString());
            assertTrue(editor.text.contains("ZIP SHA-256"));
            editor.confirm(room, editor.text);
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("96 DPI 下渲染一致"), room.report);
            assertFalse(room.report.contains("已另存"));
        }
    }

    private static void awaitPreview(ResearchSession room, Editor editor, Path out) throws InterruptedException {
        assertEquals("", editor.text);
        editor.confirm(room, out.toString());
        assertNotNull(editor.next, room.report);
        assertFalse(Files.exists(out));
    }
}
