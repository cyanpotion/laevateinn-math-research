package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Version;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskTest {
    @TempDir Path home;

    @Test void missingImportReplacesReadingProgressWithReadOnlyDiagnosis() throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var pdf = PaperPdf.draft("Finite trees", "Two paths meet at a vertex.");
        var original = Files.write(home.resolve("trees.pdf"), pdf);
        var paper = notebook.importPdf(original);
        var archive = paper.versions().getFirst().pdf().orElseThrow();
        var canvas = new StudioCanvas();
        int[] complete;
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library");
            press(s, "book_0");
            canvas.paint(s);
            assertEquals(1, s.pages);
            assertNotNull(canvas.find("reader"));
            renamePixels(canvas);
            assertNull(canvas.find("check_library"));
            complete = pixels(canvas, 764, 394, 594, 3);
        }
        Files.move(archive, home.resolve("backup.pdf"));
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library");
            press(s, "book_0");
            canvas.paint(s);
            assertEquals(Notebook.Kind.IMPORTED, s.kind);
            assertEquals(0, s.state().path("page").asInt(-1));
            assertEquals(0, s.pages);
            assertFalse(Arrays.equals(complete, pixels(canvas, 764, 394, 594, 3)));
            for (String id : List.of("reader", "reader_page", "previous", "next", "edit")) {
                assertNull(canvas.find(id), id);
            }
            assertNotNull(canvas.find("folder"));
            renamePixels(canvas);
            assertTrue(report(s, "check_library").contains("存档文件缺失"));
            assertTrue(Files.notExists(archive));
            assertArrayEquals(pdf, Files.readAllBytes(original));
            assertArrayEquals(pdf, Files.readAllBytes(paper.directory().resolve("manuscript/main.pdf")));
        }
    }

    @Test void mathematicalTitlesAndQuestionsStayClearOfControlsOnBothEditions() throws IOException {
        var canvas = new StudioCanvas();
        var versions = List.of(new Version(1, home.resolve("v1"), Optional.empty()),
                new Version(2, home.resolve("v2"), Optional.empty()));
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.DESK;
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("p", 3);
            for (int edition : List.of(1, 2)) {
                s.edition = edition;
                s.manuscriptTools = false;
                s.paper = new Paper("p", "Paths", home, versions);
                s.question = "Any shared edges?";
                canvas.paint(s);
                int[] title = pixels(canvas, 64, 106, 660, 51);
                int[] conversationRename = renamePixels(canvas);
                int[] question = pixels(canvas, 88, 260, 800, 100);
                int[] tabs = pixels(canvas, 730, 102, 650, 61);
                int[] status = pixels(canvas, 65, 167, 850, 47);
                int[] graph = pixels(canvas, 920, 180, 465, 680);
                int[] composer = pixels(canvas, 64, 710, 850, 150);
                assertNotNull(canvas.find("desk_step_3"));
                assertNotNull(canvas.find("desk_input"));
                s.manuscriptTools = true;
                canvas.paint(s);
                var controls = List.copyOf(canvas.controls);
                int[] toolbar = pixels(canvas, 730, 115, 670, 55);
                int[] progress = pixels(canvas, 730, 421, 670, 125);
                int[] margin = pixels(canvas, 1358, 170, 82, 250);
                int[] comparison = pixels(canvas, 1205, 213, 153, 42);
                int[] heading = pixels(canvas, 762, 171, 596, 35);
                int[] manuscriptRename = renamePixels(canvas);
                for (String part : List.of("𝔽⌈x⌉♟🌿", "x" + "\u0301".repeat(24))) {
                    String longText = part.repeat(200);
                    s.paper = new Paper("p", longText, home, versions);
                    s.question = longText + "\n验证上界和下界。".repeat(8);
                    s.manuscriptTools = false;
                    canvas.paint(s);
                    assertFalse(Arrays.equals(title, pixels(canvas, 64, 106, 660, 51)));
                    assertArrayEquals(conversationRename, renamePixels(canvas));
                    assertFalse(Arrays.equals(question, pixels(canvas, 88, 260, 800, 100)));
                    assertArrayEquals(tabs, pixels(canvas, 730, 102, 650, 61));
                    assertArrayEquals(status, pixels(canvas, 65, 167, 850, 47));
                    assertArrayEquals(graph, pixels(canvas, 920, 180, 465, 680));
                    assertArrayEquals(composer, pixels(canvas, 64, 710, 850, 150));
                    assertNotNull(canvas.find("desk_toggle_0"));

                    s.manuscriptTools = true;
                    canvas.paint(s);
                    assertFalse(Arrays.equals(heading, pixels(canvas, 762, 171, 596, 35)));
                    assertArrayEquals(manuscriptRename, renamePixels(canvas));
                    assertArrayEquals(toolbar, pixels(canvas, 730, 115, 670, 55));
                    assertArrayEquals(progress, pixels(canvas, 730, 421, 670, 125));
                    assertArrayEquals(margin, pixels(canvas, 1358, 170, 82, 250));
                    if (edition > 1) assertArrayEquals(comparison, pixels(canvas, 1205, 213, 153, 42));
                    assertEquals(controls, canvas.controls);
                }
            }
        }
    }

    private static int[] renamePixels(StudioCanvas canvas) {
        var rename = canvas.find("paper_rename");
        assertNotNull(rename);
        assertTrue(rename.nativeOnly());
        var area = new Rectangle(rename.x(), rename.y(), rename.w(), rename.h());
        assertEquals(rename.id(), canvas.hit((int) area.getCenterX(), (int) area.getCenterY()));
        for (var other : canvas.controls) {
            if (other != rename) assertFalse(area.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
        }
        return pixels(canvas, area.x, area.y, area.width, area.height);
    }

    private static int[] pixels(StudioCanvas canvas, int x, int y, int width, int height) {
        return canvas.frame.getRGB(x, y, width, height, null, 0, width);
    }

    @Test void deskCounterChangesWhenOnlyTheGrantedRoundsDiffer() throws IOException {
        var canvas = new StudioCanvas();
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.DESK;
            s.kind = Notebook.Kind.NOTES;
            s.edition = 1;
            s.paper = new Paper("p", "Paths", home, List.of(new Version(1, home.resolve("v1"), Optional.empty())));
            var sent = ResearchRun.start("p", 4, 1).dispatch("v1", "rules");
            var limit = sent.finish(sent.pending().id(), StepReport.unverified("v1", "未核验"));
            s.run = limit.extend();
            canvas.paint(s);
            var counter = pixels(canvas, 350, 175, 437, 33);
            s.run = limit.extend(3);
            canvas.paint(s);
            assertFalse(Arrays.equals(counter, pixels(canvas, 350, 175, 437, 33)));
            s.run = limit.extend(1);
            canvas.paint(s);
            assertArrayEquals(counter, pixels(canvas, 350, 175, 437, 33));
        }
    }

    @Test void theReviewNodeShowsTheSplitAndInterruptionWithoutCoveringNeighbouringSteps() throws IOException {
        var canvas = new StudioCanvas();
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.DESK;
            s.kind = Notebook.Kind.NOTES;
            s.edition = 1;
            s.paper = new Paper("p", "Paths", home, List.of(new Version(1, home.resolve("v1"), Optional.empty())));
            var sent = ResearchRun.start("p", 5, 1).dispatch("v1", "rules");
            var notes = List.of("private", "private");
            s.run = sent.finish(sent.pending().id(), new StepReport("v1", "private",
                    StepReport.Meaning.BLOCKED, "", notes, List.of()));
            canvas.paint(s);
            var review = canvas.find("desk_step_5");
            var next = canvas.find("desk_step_6");
            int detail = review.y() + review.h() + 1;
            int height = next.y() - detail;
            var original = pixels(canvas, 1000, detail, 350, height);
            var buttons = pixels(canvas, next.x(), next.y(), next.w(), next.h());
            var primary = pixels(canvas, 1205, 105, 175, 57);
            assertNotNull(canvas.find("desk_decide"));
            s.run = sent.finish(sent.pending().id(), new StepReport("v1", "private",
                    StepReport.Meaning.BLOCKED, "", notes, List.of(), 1));
            canvas.paint(s);
            assertTrue(StudioReview.reviewNotice(s.run).contains("答复列出 1 条"));
            assertFalse(Arrays.equals(original, pixels(canvas, 1000, detail, 350, height)));
            assertArrayEquals(buttons, pixels(canvas, next.x(), next.y(), next.w(), next.h()));
            assertArrayEquals(primary, pixels(canvas, 1205, 105, 175, 57));

            var retry = sent.reject(sent.pending().id(), "private").recover().dispatch("v1", "rules");
            s.run = retry.interrupted(retry.pending().id(), "private");
            canvas.paint(s);
            var retryButton = pixels(canvas, 1205, 105, 175, 57);
            assertNotNull(canvas.find("desk_retry"));
            s.run = retry.interrupted(retry.pending().id(), Issue.INVALID_TOOL_CALL.acceptedGap());
            canvas.paint(s);
            String notice = StudioReview.stepNotice(s.run);
            assertTrue(notice.contains("工具调用记录异常") && !notice.contains("private"));
            assertTrue(canvas.width(notice, 16) <= 2 * (318 - 6));
            assertFalse(Arrays.equals(original, pixels(canvas, 1000, detail, 350, height)));
            assertArrayEquals(buttons, pixels(canvas, next.x(), next.y(), next.w(), next.h()));
            assertArrayEquals(retryButton, pixels(canvas, 1205, 105, 175, 57));
        }
    }

    @Test void deskOpensRulesAndBlockerHistoryWithoutDispatchOrRemoteDecision() throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Paths", "Which paths intersect?");
        var paper = notebook.start(card.id(), "stable");
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library");
            press(s, "book_0");
            press(s, "desk_step_0");
            assertEquals(0, s.conversation.current(s).selected);
            press(s, "desk_step_1");
            assertEquals(1, s.conversation.current(s).selected);
            press(s, "paper_tools");
            press(s, "manuscript");
            assertTrue(report(s, "step_rules").contains("第 1 步"));
            assertEquals(ResearchRun.Status.READY, s.run.status());
            assertTrue(s.run.history().isEmpty());
        }
        var sent = notebook.run(paper.id()).orElseThrow().dispatch("v1", "rules");
        var blocked = sent.reject(sent.pending().id(), "private reason");
        notebook.saveRun(paper.id(), blocked);
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "library");
            press(s, "book_0");
            assertTrue(s.state().path("controls").valueStream().anyMatch(c ->
                    c.path("id").asText().equals("desk_retry") && c.path("nativeOnly").asBoolean()));
            assertThrows(IllegalArgumentException.class, () -> press(s, "desk_retry"));
            press(s, "paper_tools");
            String timeline = report(s, "timeline");
            assertTrue(timeline.contains("未受理 1 次"));
            assertFalse(timeline.contains("private reason"));
            press(s, "research_record");
            assertTrue(s.state().path("controls").valueStream().anyMatch(c ->
                    c.path("id").asText().equals("manual_review") && c.path("nativeOnly").asBoolean()));
            assertThrows(IllegalArgumentException.class, () -> press(s, "manual_review"));
            assertEquals(blocked, notebook.run(paper.id()).orElseThrow());
        }
    }

    @Test void decisionsRequireIdleNotesAndHistoricalManuscriptsRemainReadOnly() throws IOException {
        var canvas = new StudioCanvas();
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.DESK;
            s.paper = new Paper("p", "Paths", home, List.of(new Version(1, home.resolve("v1"), Optional.empty()),
                    new Version(2, home.resolve("v2"), Optional.empty())));
            s.edition = 2;
            s.kind = Notebook.Kind.NOTES;
            var sent = ResearchRun.start("p", 7, 1).dispatch("v2", "rules");
            var id = sent.pending().id();
            var limit = sent.finish(id, StepReport.unverified("v2", "missing evidence"));
            var collision = sent.finish(id, new StepReport("v2", "Prior result", StepReport.Meaning.COLLISION,
                    "Prior result", List.of(), List.of(new StepReport.Receipt(
                    StepReport.Check.OVERLAP, "v2", "review", "Section 2"))));
            for (var run : List.of(limit, collision)) {
                s.run = run;
                canvas.paint(s);
                assertEquals("desk_decide", canvas.hit(1240, 132));
                assertTrue(canvas.find("desk_decide").nativeOnly());
                assertNull(canvas.find("manual_review"));
                assertNull(canvas.find("discuss"));
                assertNull(canvas.find("codex"));
                s.screen = ResearchSession.Screen.RESEARCH;
                canvas.paint(s);
                assertTrue(canvas.find("manual_review").nativeOnly());
                s.edition = 1;
                canvas.paint(s);
                assertNull(canvas.find("manual_review"));
                s.screen = ResearchSession.Screen.PAPER_TOOLS;
                canvas.paint(s);
                assertNotNull(canvas.find("timeline"));
                assertNotNull(canvas.find("newer"));
                assertNull(canvas.find("diff"));
                assertNull(canvas.find("preflight"));
                s.screen = ResearchSession.Screen.DESK;
                s.manuscriptTools = true;
                canvas.paint(s);
                assertNull(canvas.find("edit"));
                assertNull(canvas.find("desk_decide"));
                s.manuscriptTools = false;
                s.edition = 2;
                s.progress = "busy";
                canvas.paint(s);
                assertNull(canvas.find("desk_decide"));
                assertNotNull(canvas.find("desk_input"));
                s.input("ui_click", JSON.createObjectNode().put("x", 1240).put("y", 132));
                assertEquals(ResearchSession.Screen.DESK, s.screen);
                assertSame(run, s.run);
                s.screen = ResearchSession.Screen.PAPER_TOOLS;
                canvas.paint(s);
                assertNull(canvas.find("timeline"));
                assertNotNull(canvas.find("diff"));
                s.screen = ResearchSession.Screen.DESK;
                s.progress = "";
            }
            for (var run : List.of(sent, sent.uncertain(id), limit.pause(), limit.stop(), limit.skip())) {
                s.run = run;
                if (run.status() == ResearchRun.Status.SHELVED) s.kind = Notebook.Kind.COMPLETED;
                canvas.paint(s);
                assertNull(canvas.find("desk_decide"));
                assertNotNull(canvas.find("research_record"));
                assertNull(canvas.find("discuss"));
                assertEquals(s.kind == Notebook.Kind.NOTES, canvas.find("desk_input") != null);
                s.screen = ResearchSession.Screen.RESEARCH;
                canvas.paint(s);
                assertNull(canvas.find("manual_review"));
                assertNotNull(canvas.find("timeline"));
                s.screen = ResearchSession.Screen.DESK;
            }
            canvas.paint(s);
            assertNull(canvas.find("edit"));
        }
    }

    private static String report(ResearchSession session, String id) throws InterruptedException {
        var origin = session.screen;
        press(session, id);
        long start = System.nanoTime();
        while (!session.progress.isEmpty() && System.nanoTime() - start < Duration.ofSeconds(10).toNanos()) {
            session.tick();
            Thread.sleep(5);
        }
        assertEquals(ResearchSession.Screen.REPORT, session.screen, session.message);
        String report = session.report;
        press(session, "report_close");
        assertEquals(origin, session.screen);
        return report;
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
