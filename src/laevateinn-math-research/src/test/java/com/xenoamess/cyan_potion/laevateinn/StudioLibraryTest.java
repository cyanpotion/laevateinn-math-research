package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Kind;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioLibraryTest {
    private static Paper book(String id) {
        return new Paper(id, "同名手稿", Path.of("unread"), List.of());
    }

    @Test void numbersSeparateIdenticalTitlesAcrossPagesAndSharedIdPrefixes() {
        var books = List.of(book("abcdef-2"), book("abcdef-1"), book("other"), book("b"), book("b-1"),
                book("b"), book("ABCDEF-3"));
        var codes = IntStream.range(0, books.size()).mapToObj(i -> StudioLibrary.shortId(books, i)).toList();
        assertEquals(books.size(), Set.copyOf(codes).size());
        assertEquals("#other", codes.get(2));
        assertEquals(codes.getFirst(), StudioLibrary.shortId(books.reversed(), books.size() - 1));
        assertTrue(codes.getFirst().startsWith("#abcdef"));
    }

    @Test void longTitlesKeepUnicodeBoundariesAndShowTheEndingOnHover() {
        var g = new BufferedImage(512, 128, BufferedImage.TYPE_INT_ARGB).createGraphics();
        try {
            var cover = g.getFontMetrics(new Font(Font.SERIF, Font.BOLD, 17));
            var caption = g.getFontMetrics(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
            for (String unit : List.of("研究中的引理", "𝛼𝜑𝑨", "extremelylongword", "alpha \n\t ")) {
                String title = unit.repeat(30_000) + "结论 𝛢";
                var rows = StudioLibrary.titleLines(g, title);
                assertEquals(4, rows.size());
                assertTrue(rows.getLast().endsWith("…"));
                assertTrue(rows.stream().allMatch(line -> cover.stringWidth(line) <= 122 && valid(line)));
                String detail = StudioLibrary.caption(caption, "#abcdef", title);
                assertTrue(detail.startsWith("#abcdef"));
                assertTrue(detail.endsWith("结论 𝛢"));
                assertTrue(caption.stringWidth(detail) <= 740 && valid(detail));
            }
            assertEquals(List.of("短题"), StudioLibrary.titleLines(g, "  短题 "));
        } finally {
            g.dispose();
        }
    }

    private static boolean valid(String text) {
        return text.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff || Character.isISOControl(cp));
    }

    @Test void labelsDistinguishUnwrittenImportedOngoingAndShelvedWork() {
        assertTrue(StudioLibrary.progress(Kind.NOTES, 0).contains("未存稿"));
        assertTrue(StudioLibrary.progress(Kind.NOTES, 2).contains("草稿"));
        assertTrue(StudioLibrary.progress(Kind.IMPORTED, 1).contains("只读"));
        assertTrue(StudioLibrary.progress(Kind.COMPLETED, 2).contains("已上架"));
        assertTrue(StudioLibrary.progress(Kind.COMPLETED, 0).contains("仅材料"));
    }

    @Test void hoveringAndPagingKeepImportAndBookHitTargets(@TempDir Path root) throws IOException {
        try (var session = new ResearchSession(root, root.resolve("profile"), false)) {
            session.papers = IntStream.range(0, 7).mapToObj(i -> book("shared" + i)).toList();
            session.kinds = List.of(Kind.NOTES, Kind.NOTES, Kind.IMPORTED, Kind.COMPLETED,
                    Kind.NOTES, Kind.COMPLETED, Kind.IMPORTED);
            session.hovered = "book_0";
            var canvas = new StudioCanvas();
            assertEquals(Set.of("import", "import_legacy", "bookshelf_open", "next", "book_0", "book_1", "book_2", "book_3",
                            "book_4", "book_5"),
                    paint(canvas, session));
            assertEquals("book_0", canvas.hit(135, 207));
            session.shelf = 1;
            session.hovered = "book_6";
            assertEquals(Set.of("import", "import_legacy", "bookshelf_open", "previous", "book_6"), paint(canvas, session));
            assertEquals("book_6", canvas.hit(135, 212));
        }
    }

    @Test void displayNameReachesCoverHoverDeskAndReaderForBothKinds(@TempDir Path root) throws IOException {
        for (Kind kind : List.of(Kind.IMPORTED, Kind.NOTES)) {
            Path home = Files.createDirectory(root.resolve(kind.name()));
            Path profile = home.resolve("profile");
            var notebook = new Notebook(home, profile);
            Paper paper;
            if (kind == Kind.IMPORTED) {
                paper = notebook.importPdf(Files.write(home.resolve("sample.pdf"), PaperPdf.draft("Paths", "A path.")));
            } else {
                var card = notebook.topics().add("Paths", "How many edges?");
                paper = notebook.saveDraft(notebook.start(card.id(), "stable").id(), "Paths", "A path.");
            }
            var original = displayedTitles(home, profile, kind);
            StudioPaperNames.rename(notebook.store(), paper, paper.title(), "我的读书笔记");
            var renamed = displayedTitles(home, profile, kind);
            for (int i = 0; i < original.size(); i++) {
                assertFalse(Arrays.equals(original.get(i), renamed.get(i)), kind + " unchanged title region " + i);
            }
        }
    }

    private static List<int[]> displayedTitles(Path root, Path profile, Kind kind) throws IOException {
        try (var s = new ResearchSession(root, profile, false)) {
            var canvas = new StudioCanvas();
            press(s, "library");
            s.hovered = "book_0";
            canvas.paint(s);
            int[] cover = canvas.frame.getRGB(161, 260, 126, 74, null, 0, 126);
            int[] caption = canvas.frame.getRGB(92, 696, 740, 26, null, 0, 740);
            assertNull(canvas.find("paper_rename"));
            press(s, "book_0");
            canvas.paint(s);
            assertEquals(kind, s.kind);
            int[] desk = kind == Kind.IMPORTED ? canvas.frame.getRGB(762, 171, 500, 74, null, 0, 500)
                    : canvas.frame.getRGB(64, 106, 370, 51, null, 0, 370);
            assertLocalRename(canvas, s);
            press(s, "reader");
            canvas.paint(s);
            assertEquals(ResearchSession.Screen.READER, s.screen);
            assertLocalRename(canvas, s);
            // Imported PDFs show their title below the button. Research drafts use the PDF tab header.
            assertEquals(kind == Kind.NOTES, StudioDeskPdf.active(s));
            int[] reader = kind == Kind.IMPORTED ? canvas.frame.getRGB(60, 143, 110, 47, null, 0, 110)
                    : canvas.frame.getRGB(64, 106, 570, 51, null, 0, 570);
            return List.of(cover, caption, desk, reader);
        }
    }

    private static void assertLocalRename(StudioCanvas canvas, ResearchSession s) {
        var button = canvas.find("paper_rename");
        assertNotNull(button);
        assertTrue(button.nativeOnly());
        assertEquals("paper_rename", canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        assertThrows(IllegalArgumentException.class, () -> press(s, "paper_rename"));
    }

    @Test void unreadableShelfKeepsImportAndRebuildButOnlyPaperToolsOfferTheCheck(@TempDir Path root)
            throws Exception {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            var card = s.notebook.topics().add("Paths", "Count the paths.");
            var paper = s.notebook.start(card.id(), "stable");
            Path state = paper.directory().resolve("research/workflow/state.json");
            Files.writeString(state, "invalid");
            press(s, "library");
            assertEquals(1, s.unavailable);
            assertFalse(s.message.contains("导出原稿快照"));
            assertTrue(s.papers.isEmpty());
            var canvas = new StudioCanvas();
            assertEquals(Set.of("verify_zip", "import", "import_legacy", "bookshelf_open"), paint(canvas, s));
            assertTrue(canvas.find("verify_zip").nativeOnly());
            assertEquals("verify_zip", canvas.hit(520, 151));
            assertNull(canvas.find("check_library"));
            assertThrows(IllegalArgumentException.class, () -> press(s, "check_library"));
            assertThrows(IllegalArgumentException.class, () -> press(s, "legacy_import"));
            assertThrows(IllegalArgumentException.class, () -> press(s, "import_legacy"));

            var another = s.notebook.topics().add("Stars", "Count leaves.");
            s.notebook.start(another.id(), "stable");
            press(s, "library");
            press(s, "book_0");
            press(s, "paper_tools");
            press(s, "check_library");
            long start = System.nanoTime();
            while (!s.progress.isEmpty() && System.nanoTime() - start < Duration.ofSeconds(15).toNanos()) {
                s.tick();
                Thread.sleep(5);
            }
            assertEquals(ResearchSession.Screen.REPORT, s.screen);
            assertTrue(s.report.contains("只读自检"));
            press(s, "report_close");
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, s.screen);
            assertEquals("invalid", Files.readString(state));
        }
    }

    @Test void sourceOnlyAndManuallySkippedShelfEntryDoesNotInventPdfPagesOrVerification(@TempDir Path root)
            throws IOException {
        try (var s = new ResearchSession(root, root.resolve("profile"), false)) {
            var card = s.notebook.topics().add("Triangles", "Count the edges.");
            var id = s.notebook.start(card.id(), "stable", 10).id();
            var paper = s.notebook.store().saveDraft(id, "Each triangle has three sides.", null);
            var run = s.notebook.run(id).orElseThrow();
            for (int step = 1; step <= 7; step++) {
                for (int i = 0; i < run.limit(); i++) {
                    var sent = run.dispatch("v1", "rules");
                    run = sent.finish(sent.pending().id(), StepReport.unverified("v1", "No evidence."));
                }
                run = LegacySkip.skip(run);
            }
            s.notebook.saveRun(id, run);
            press(s, "library");
            assertEquals(List.of(Kind.COMPLETED), s.kinds);
            assertTrue(s.message.contains("工具 → 导出原稿快照"));
            var canvas = new StudioCanvas();
            assertFalse(paint(canvas, s).contains("last_page"));
            assertTrue(canvas.find("shelf_knowledge").nativeOnly());
            assertEquals("shelf_knowledge", canvas.hit(268, 151));
            assertNull(canvas.find("check_library"));
            assertFalse(paint(canvas, s).contains("verify_zip"));
            assertTrue(StudioLibrary.hint(Kind.COMPLETED, paper).contains("源文件"));
            assertTrue(StudioLibrary.hint(Kind.COMPLETED, paper).contains("研究历程"));
            press(s, "book_0");
            assertEquals(0, s.pages);
            press(s, "library");
            var summary = StudioLibrary.position(s, s.papers.getFirst());
            assertTrue(summary.contains("第 1 版"));
            assertTrue(summary.contains("无 PDF"));
            assertFalse(summary.contains("页"));
            assertTrue(summary.contains("已跳过第 1、2、3、4、5、6、7 步，仍未核验"));
            assertEquals("", StudioLibrary.position(s, book("other")));
        }
    }

    @Test void shelfReopensLastReadEditionAndDistinguishesItFromTheLatest(@TempDir Path root) throws IOException {
        Path profile = root.resolve("profile");
        try (var s = new ResearchSession(root, profile, false)) {
            var card = s.notebook.topics().add("A line", "How many edges join consecutive vertices?");
            var paper = s.notebook.start(card.id(), "stable");
            s.notebook.saveDraft(paper.id(), 0, "A line", "Conjecture. There are n edges.");
            s.notebook.saveDraft(paper.id(), 1, "A line", "There are n minus one edges.");
            press(s, "library");
            press(s, "book_0");
            press(s, "reader");
            press(s, "older");
            assertEquals(1, s.edition);
        }
        try (var s = new ResearchSession(root, profile, false)) {
            press(s, "library");
            press(s, "last_page");
            assertEquals(ResearchSession.Screen.READER, s.screen);
            assertEquals(1, s.edition);
            press(s, "library");
            var book = s.papers.getFirst();
            var notice = StudioLibrary.position(s, book);
            assertTrue(notice.contains("第 1 版"));
            assertTrue(notice.contains("第 1 / 1 页"));
            assertTrue(notice.contains("已有第 2 版"));
            s.language.texts().setLanguage("en");
            assertEquals("v1   ·   Page 1 / 1   ·   Latest v2", StudioLibrary.position(s, book));
            s.language.texts().setLanguage("zh-CN");
            assertEquals(notice, StudioLibrary.position(s, book));
            assertEquals("", StudioLibrary.position(s, new Paper(book.id(), book.title(),
                    root.resolve("other-shelf"), book.versions())));
            press(s, "book_0");
            assertEquals(1, s.edition);
            press(s, "newer");
            assertEquals(2, s.edition);
            assertFalse(StudioLibrary.position(s, book).contains("已有"));
        }
    }

    private static void press(ResearchSession s, String id) {
        assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static Set<String> paint(StudioCanvas canvas, ResearchSession session) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioLibrary.paint(canvas, session);
            assertNull(canvas.find("paper_rename"));
            for (var id : List.of("import", "import_legacy")) {
                var button = canvas.find(id);
                assertNotNull(button, id);
                assertTrue(button.nativeOnly(), id);
                assertEquals(id, canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
                assertTrue(button.x() + button.w() <= 834);
                assertTrue(button.y() + button.h() < 190);
            }
            var documents = canvas.find("import");
            assertTrue(documents.x() + documents.w() < canvas.find("import_legacy").x());
            for (var id : List.of("last_page", "verify_zip", "shelf_knowledge")) {
                var other = canvas.find(id);
                if (other != null) assertTrue(other.x() + other.w() < documents.x(), id);
            }
            return canvas.controls.stream().map(StudioCanvas.Control::id).collect(Collectors.toSet());
        } finally {
            canvas.g.dispose();
        }
    }
}
