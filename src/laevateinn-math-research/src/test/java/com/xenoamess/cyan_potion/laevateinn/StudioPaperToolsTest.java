package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Version;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioPaperToolsTest {
    @TempDir Path home;

    @Test void noManuscriptStillAllowsOpeningLiteratureWatchAndLocalChecks() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var expected = Set.of("literature_watch", "check_library", "tools_scan", "verify_zip");
            assertEquals(expected, paint(canvas, s));
            s.paper = new Paper("a", "New manuscript", home, List.of());
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("a", 1);
            assertEquals(expected, paint(canvas, s));
            s.edition = 1;
            assertEquals(expected, paint(canvas, s));
        }
    }

    @Test void onlyEditableCurrentDraftExposesSourceChecks() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var first = new Version(1, home.resolve("v1.tex"), Optional.empty());
            var second = new Version(2, home.resolve("v2.tex"), Optional.of(home.resolve("v2.pdf")));
            s.paper = new Paper("a", "P".repeat(250), home, List.of(first, second));
            s.kind = Notebook.Kind.NOTES;
            s.edition = 2;
            var readOnly = Set.of("literature_watch", "check_library", "tools_scan", "export_zip", "folder",
                    "verify_zip", "rebuild_zip");
            assertEquals(readOnly, paint(canvas, s));
            s.run = ResearchRun.start("a", 1);
            assertEquals(Set.of("literature_watch", "preflight", "citations", "check_library", "tools_scan",
                    "export_zip", "folder", "verify_zip", "rebuild_zip"), paint(canvas, s));
            s.edition = 1;
            assertEquals(Set.of("literature_watch", "check_library", "tools_scan", "export_zip", "folder",
                    "newer", "verify_zip", "rebuild_zip"), paint(canvas, s));
            s.edition = 2;
            for (var kind : List.of(Notebook.Kind.IMPORTED, Notebook.Kind.COMPLETED)) {
                s.kind = kind;
                assertEquals(kind == Notebook.Kind.IMPORTED ? Set.of("literature_watch", "assistants", "check_library",
                        "tools_scan", "export_zip", "folder", "verify_zip") : readOnly, paint(canvas, s));
            }
        }
    }

    @Test void missingImportedCopyKeepsLocalFolderButDisablesUnavailableExport() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var missing = new Version(1, home.resolve("v1.tex"), Optional.empty());
            s.paper = new Paper("a", "Imported paper", home, List.of(missing));
            s.kind = Notebook.Kind.IMPORTED;
            s.edition = 1;
            assertEquals(Set.of("literature_watch", "assistants", "check_library", "tools_scan", "folder", "verify_zip"),
                    paint(canvas, s));
        }
    }

    @Test void sourceOnlyHistoryCanReturnToTheNewerEditionWithoutAnActiveWorkflow() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var store = s.notebook.store();
            store.create("example", "Source only");
            store.saveDraft("example", "First archived source", null);
            store.saveDraft("example", "Second archived source", null);
            for (String control : List.of("library", "book_0", "older", "paper_tools")) press(s, control);
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, s.screen);
            assertEquals(1, s.edition);
            assertNull(s.pdf);
            assertNull(s.run);
            assertEquals(Set.of("literature_watch", "newer", "check_library", "tools_scan", "folder",
                    "export_zip", "verify_zip", "rebuild_zip"), paint(new StudioCanvas(), s));
            var original = s.paper;
            press(s, "literature_watch");
            assertEquals(ResearchSession.Screen.LITERATURE_WATCH, s.screen);
            assertTrue(s.watchFromPaper());
            assertThrows(IllegalArgumentException.class, () -> press(s, "watch_check"));
            press(s, "watch_back");
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, s.screen);
            assertSame(original, s.paper);
            assertEquals(1, s.edition);
            assertNull(s.run);
            press(s, "newer");
            assertEquals(ResearchSession.Screen.DESK, s.screen);
            assertEquals(2, s.edition);
            assertNull(s.pdf);
            assertEquals("First archived source", store.readVersion("example", 1));
        }
    }

    private static void press(ResearchSession session, String control) {
        session.execute("press", JsonNodeFactory.instance.objectNode().put("id", control));
    }

    private static Set<String> paint(StudioCanvas canvas, ResearchSession s) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioPaperTools.paint(canvas, s);
        } finally {
            canvas.g.dispose();
        }
        var controls = new HashSet<String>();
        var areas = new ArrayList<Rectangle>();
        for (var button : canvas.controls) {
            assertTrue(controls.add(button.id()));
            if (button.id().equals("literature_watch")) assertFalse(button.nativeOnly());
            assertEquals(Set.of("tools_scan", "export_zip", "folder", "rebuild_zip", "verify_zip").contains(button.id()), button.nativeOnly());
            var rect = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(58, 115, 807, 598).contains(rect));
            assertTrue(areas.stream().noneMatch(rect::intersects));
            areas.add(rect);
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return controls;
    }
}
