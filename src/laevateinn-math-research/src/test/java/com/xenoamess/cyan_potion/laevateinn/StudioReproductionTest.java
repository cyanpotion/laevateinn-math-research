package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
            awaitIdle(room);
        }
    }

    private static void awaitIdle(ResearchSession room) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (room.researchInProgress() && System.nanoTime() < until) {
            room.tick();
            Thread.sleep(20);
        }
        assertFalse(room.researchInProgress());
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void reviewArchive(ResearchSession room, Path archive) throws InterruptedException {
        room.fileChooser = (kind, reply) -> {
            assertEquals(LocalFilePicker.Kind.OPEN_ZIP, kind);
            assertFalse(room.form.showing());
            reply.complete(List.of(archive), "");
        };
        click(room, "verify_zip");
        room.tick();
        awaitIdle(room);
        assertTrue(room.formOpen(), room.report);
        assertFalse(room.state().toString().contains(archive.getFileName().toString()));
    }

    @Test void emptyShelfRequiresLocalConsentAndRejectsAnOriginalSnapshot() throws Exception {
        installReproductionRules(root);
        var sender = new Notebook(root, root.resolve("author"), root.resolve("original"));
        sender.store().create("paths", "Counting paths");
        sender.store().saveDraft("paths", "A path with one vertex has no edges.", null);
        var bundle = ReproductionBundle.preview(sender.store(), "paths", 1, Set.of(ReproductionBundle.Material.SOURCE));
        Path archive = root.resolve("原稿 快照.zip");
        bundle.export(archive, new ReproductionBundle.Approval(bundle.receipt().archiveSha256(), true));
        try (var room = new ResearchSession(root, root.resolve("recipient"), false)) {
            room.nativeEditor();
            click(room, "library");
            assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", "verify_zip")));
            reviewArchive(room, archive);
            click(room, "form_cancel");
            assertFalse(room.researchInProgress());
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            reviewArchive(room, archive);
            click(room, "form_confirm");
            awaitIdle(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("原稿快照无法重编"), room.report);
            click(room, "report_close");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
            assertEquals(bundle.receipt().archiveSha256(), LocalReproduction.archiveDigest(archive));
        }
    }

    @Test void emptyShelfVerifiesAReceivedArchiveAfterTheAuthorLibraryIsDisconnected() throws Exception {
        assumeTrue(TexCompiler.available());
        installReproductionRules(root);
        Path source = root.resolve("original");
        var sender = new Notebook(root, root.resolve("author"), source);
        var id = sender.start(sender.topics().add("Test path", "How many edges?").id(), "stable").id();
        sender.saveDraft(id, "Counting edges", "A path with one vertex has no edges.");
        Path archive = root.resolve("收到的 脱敏包.zip");
        LocalReproduction.export(sender, id, root, LocalReproduction.preview(sender, id, 1, root), archive);
        String digest = LocalReproduction.archiveDigest(archive);
        Files.move(source, root.resolve("offline"));
        try (var room = new ResearchSession(root, root.resolve("recipient"), false)) {
            room.nativeEditor();
            click(room, "library");
            reviewArchive(room, archive);
            click(room, "form_confirm");
            awaitIdle(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen);
            assertTrue(room.report.contains("96 DPI 下渲染一致"), room.report);
            assertTrue(room.report.contains(digest));
            assertFalse(room.report.contains(archive.toString()));
            click(room, "report_close");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertNull(room.paper);
            assertTrue(room.notebook.store().list().isEmpty());
            assertEquals(digest, LocalReproduction.archiveDigest(archive));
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
