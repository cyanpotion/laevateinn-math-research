package com.xenoamess.cyan_potion.laevateinn;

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

final class StudioAssistantsTest {
    @TempDir Path home;
    private static final List<List<String>> PAGES = List.of(
            List.of("prior", "claims", "venues", "auditdesk"),
            List.of("refdesk", "leandesk", "texdesk", "lessonsdesk"),
            List.of("preprints", "letters", "ideas", "meetings"),
            List.of("crosspaper", "bibdesk", "sources", "revisiondesk"));

    @Test void latestEditionShowsFourOrderedReportAndFormPairsPerPage() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.edition = 2;
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("p", 1);
            assertEquals(PAGES.size(), StudioAssistants.PAGES);
            for (int page = 0; page < PAGES.size(); page++) {
                assertPage(canvas, s, page, page, true);
            }
            assertPage(canvas, s, Integer.MIN_VALUE, 0, true);
            assertPage(canvas, s, Integer.MAX_VALUE, 3, true);
        }
    }

    @Test void importedPdfKeepsLocalFormsButHidesThoseRequiringOriginalManuscript() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.edition = 2;
            s.kind = Notebook.Kind.IMPORTED;
            var disabled = Set.of("claims", "refdesk", "leandesk", "texdesk", "revisiondesk");
            for (int page = 0; page < PAGES.size(); page++) {
                assertPage(canvas, s, page, page, true, disabled);
            }
            s.edition = 1;
            for (int page = 0; page < PAGES.size(); page++) assertPage(canvas, s, page, page, false);
        }
    }

    @Test void shelvedManuscriptRetainsSourceBasedChecksAndSupplementaryForms() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.edition = 2;
            s.kind = Notebook.Kind.COMPLETED;
            s.run = ResearchRun.start("p", 7);
            for (int page = 0; page < PAGES.size(); page++) {
                assertPage(canvas, s, page, page, true, Set.of("claims", "leandesk", "texdesk"));
            }
        }
    }

    @Test void missingPdfOnlyBlocksFormsDependingOnArchivedPdf() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = new Paper("p", "未归档 PDF", home, List.of(paper().versions().getFirst()));
            s.edition = 1;
            s.kind = Notebook.Kind.IMPORTED;
            assertPage(canvas, s, 2, 2, true, Set.of("preprints", "letters", "ideas"));
            s.kind = Notebook.Kind.NOTES;
            assertPage(canvas, s, 2, 2, true, Set.of("preprints"));
            assertPage(canvas, s, 1, 1, true, Set.of("texdesk"));
        }
    }

    @Test void earlierEditionsOfferReadOnlyIdeaSearchAndBusyStateHasNoHitTargets() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.paper = paper();
            s.kind = Notebook.Kind.NOTES;
            for (int page = 0; page < PAGES.size(); page++) {
                s.progress = "";
                s.edition = 1;
                assertPage(canvas, s, page, page, false);
                s.progress = "正在处理任务";
                assertTrue(paint(canvas, s, page).isEmpty());
                s.edition = 2;
                assertTrue(paint(canvas, s, page).isEmpty());
            }
        }
    }

    @Test void missingOrUnrecognizedEditionCannotOpenReportsOrForms() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            assertTrue(paint(canvas, s, 0).isEmpty());
            s.paper = new Paper("p", "开题", home, List.of());
            assertTrue(paint(canvas, s, 0).isEmpty());
            s.paper = paper();
            for (int edition : List.of(-1, 0, 3)) {
                s.edition = edition;
                assertTrue(paint(canvas, s, 0).isEmpty());
            }
            s.paper = new Paper("p", "版本缺失", home, List.of(s.paper.versions().getLast()));
            s.edition = 1;
            assertTrue(paint(canvas, s, 0).isEmpty());
        }
    }

    private Paper paper() {
        return new Paper("p", "题名很长的论文".repeat(100), home, List.of(
                new Version(1, home.resolve("one.tex"), Optional.empty()),
                new Version(2, home.resolve("two.tex"), Optional.of(home.resolve("two.pdf")))));
    }

    private static void assertPage(StudioCanvas canvas, ResearchSession s, int requested, int page, boolean editable) {
        assertPage(canvas, s, requested, page, editable, Set.of());
    }

    private static void assertPage(StudioCanvas canvas, ResearchSession s, int requested, int page,
                                   boolean editable, Set<String> disabled) {
        var actual = paint(canvas, s, requested);
        var expected = new HashSet<String>();
        expected.add("excerpt_index");
        int previous = 0;
        for (String key : PAGES.get(page)) {
            expected.add("helper_" + key);
            var report = canvas.find("helper_" + key);
            assertNotNull(report, key);
            assertTrue(report.y() > previous);
            previous = report.y();
            if (editable && !disabled.contains(key)) {
                expected.add("edit_" + key);
                var form = canvas.find("edit_" + key);
                assertNotNull(form, key);
                assertEquals(report.y(), form.y());
                assertTrue(report.x() < form.x());
            } else if (!editable && key.equals("ideas") && s.kind == Notebook.Kind.NOTES) {
                expected.add("edit_ideashistory");
                var history = canvas.find("edit_ideashistory");
                assertNotNull(history);
                assertEquals(report.y(), history.y());
                assertTrue(report.x() < history.x());
            }
        }
        if (page > 0) expected.add("help_prev");
        if (page + 1 < PAGES.size()) expected.add("help_next");
        assertEquals(expected, actual);
    }

    private static HashSet<String> paint(StudioCanvas canvas, ResearchSession s, int page) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioAssistants.paint(canvas, s, page);
        } finally {
            canvas.g.dispose();
        }
        var ids = new HashSet<String>();
        var boxes = new ArrayList<Rectangle>();
        for (var button : canvas.controls) {
            assertTrue(ids.add(button.id()));
            assertEquals(button.id().startsWith("edit_"), button.nativeOnly());
            var box = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(58, 115, 807, 598).contains(box));
            assertTrue(boxes.stream().noneMatch(box::intersects));
            boxes.add(box);
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return ids;
    }
}
