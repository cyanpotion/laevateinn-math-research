package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Version;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPaperToolsTest {
    @TempDir Path home;

    @Test void noManuscriptStillAllowsLocalChecks() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            assertEquals(Set.of("check_library", "literature_watch", "tools_scan", "verify_zip", "chat"), paint(canvas, s));
            s.paper = new Paper("a", "New manuscript", home, List.of());
            s.kind = Notebook.Kind.NOTES;
            s.run = ResearchRun.start("a", 1);
            var expected = Set.of("check_library", "literature_watch", "tools_scan", "project_zip", "verify_zip", "folder",
                    "manuscript", "research_record", "timeline", "paper_rename", "manuscript_back", "reader_close",
                    "reader", "auto_start", "chat");
            assertEquals(expected, paint(canvas, s));
            s.edition = 1;
            assertEquals(expected, paint(canvas, s));
            s.run = ResearchRun.start("another", 1);
            assertEquals(Set.of("check_library", "literature_watch", "tools_scan", "project_zip", "verify_zip", "folder",
                    "paper_rename", "manuscript_back", "chat"), paint(canvas, s));
        }
    }

    @Test @Timeout(90)
    void projectSaveBeforeTheFirstEditionKeepsTheConversationDraftPrivate() throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.nativeEditor();
            s.notebook.start(s.notebook.topics().add("Trees", "How many edges?").id(), "stable");
            press(s, "library");
            assertTrue(s.message.contains("导出论文工程"));
            press(s, "book_0");
            assertTrue(StudioConversationDesk.active(s));
            click(s, "desk_input");
            s.chatText("待发送的插话");
            var composer = s.conversation.current(s).composer;
            var prompts = new ArrayList<PdfFilePicker.FilesReply>();
            s.fileChooser = (kind, reply) -> {
                assertEquals(LocalFilePicker.Kind.SAVE_ZIP, kind);
                prompts.add(reply);
            };
            for (var screen : List.of(ResearchSession.Screen.DESK, ResearchSession.Screen.PAPER_TOOLS)) {
                if (screen == ResearchSession.Screen.PAPER_TOOLS) click(s, "paper_tools");
                assertEquals(screen, s.screen);
                var button = s.state().required("controls").valueStream()
                        .filter(c -> c.path("id").asText().equals("project_zip")).findFirst().orElseThrow();
                assertTrue(button.required("nativeOnly").asBoolean());
                assertThrows(IllegalArgumentException.class, () -> press(s, "project_zip"));
                assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", JsonNodeFactory.instance.objectNode()
                        .put("x", button.required("x").asInt()).put("y", button.required("y").asInt())));
                assertTrue(prompts.isEmpty());
                click(s, "project_zip");
                assertFalse(s.formOpen());
                assertEquals(1, prompts.size());
                prompts.removeFirst().complete(List.of(), "");
                s.tick();
                assertNull(s.pathVisit);
                assertEquals(screen, s.screen);
                assertEquals("待发送的插话", composer.input.text());

                var target = home.resolve("私密工程 " + screen + ".zip");
                click(s, "project_zip");
                assertFalse(s.formOpen());
                assertEquals(1, prompts.size());
                prompts.removeFirst().complete(List.of(target), "");
                s.tick();
                while (!s.progress.isEmpty()) {
                    s.tick();
                    Thread.sleep(5);
                }
                assertEquals(target, s.projectExport.destination(), s.message);
                assertEquals(screen, s.screen);
                assertFalse(s.formOpen());
                assertFalse(s.state().toString().contains("私密工程"));
                try (var zip = new ZipFile(target.toFile())) {
                    String prefix = "paper-" + s.paper.id() + "/private/handoff/";
                    assertNotNull(zip.getEntry(prefix + "README.md"));
                    try (var in = zip.getInputStream(zip.getEntry(prefix + "dialogue.md"))) {
                        assertFalse(new String(in.readAllBytes(), UTF_8).contains("待发送的插话"));
                    }
                }
                assertEquals("待发送的插话", composer.input.text());
                assertTrue(s.run.instructions().isEmpty());
                assertTrue(s.paper.versions().isEmpty());
            }
        }
    }

    @Test @Timeout(20)
    void openingPaperCanInspectItsFolderAndHistoryBeforeTheFirstDraft() throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var paper = s.notebook.start(s.notebook.topics().add("Trees", "How many edges?").id(), "stable");
            for (String id : List.of("library", "book_0", "paper_tools")) press(s, id);
            assertEquals(0, s.edition);
            var canvas = new StudioCanvas();
            canvas.paint(s);
            var folder = canvas.find("folder");
            assertTrue(folder.nativeOnly());
            var opened = new ArrayList<Path>();
            s.fileManager = opened::add;
            assertThrows(IllegalArgumentException.class, () -> press(s, "folder"));
            s.input("ui_click", JsonNodeFactory.instance.objectNode()
                    .put("x", folder.x() + folder.w() / 2).put("y", folder.y() + folder.h() / 2));
            assertEquals(List.of(paper.directory()), opened);

            press(s, "timeline");
            while (!s.progress.isEmpty()) {
                s.tick();
                Thread.sleep(5);
            }
            assertEquals(ResearchSession.Screen.REPORT, s.screen, s.message);
            assertTrue(s.report.contains("开题与初稿"));
            press(s, "report_close");
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, s.screen);
            press(s, "research_record");
            assertEquals(ResearchSession.Screen.RESEARCH, s.screen);
            canvas.paint(s);
            assertNotNull(canvas.find("step_rules"));
            assertEquals(paper.id(), s.run.id());
            assertTrue(s.paper.versions().isEmpty());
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
            var readOnly = Set.of("check_library", "literature_watch", "tools_scan", "project_zip", "export_zip", "folder",
                    "verify_zip", "rebuild_zip", "diff", "paper_rename", "manuscript_back", "chat");
            assertEquals(readOnly, paint(canvas, s));
            s.run = ResearchRun.start("a", 1);
            assertEquals(Set.of("preflight", "citations", "check_library", "literature_watch", "tools_scan",
                    "project_zip", "export_zip", "folder", "verify_zip", "rebuild_zip", "diff", "manuscript",
                    "research_record", "timeline", "paper_rename", "manuscript_back", "reader_close", "reader",
                    "auto_start", "chat"),
                    paint(canvas, s));
            s.edition = 1;
            assertEquals(Set.of("check_library", "literature_watch", "tools_scan", "project_zip", "export_zip", "folder",
                    "newer", "verify_zip", "rebuild_zip", "manuscript", "research_record", "timeline", "paper_rename",
                    "manuscript_back", "reader_close", "reader", "auto_start", "chat"), paint(canvas, s));
            s.edition = 2;
            s.kind = Notebook.Kind.IMPORTED;
            assertEquals(Set.of("assistants", "check_library", "literature_watch", "tools_scan", "project_zip", "export_zip", "folder",
                    "verify_zip", "paper_rename", "manuscript_back", "chat"),
                    paint(canvas, s));
            s.kind = Notebook.Kind.COMPLETED;
            assertEquals(Set.of("check_library", "literature_watch", "tools_scan", "project_zip", "export_zip", "folder",
                    "verify_zip", "rebuild_zip", "diff", "manuscript", "research_record", "timeline", "paper_rename",
                    "manuscript_back", "reader_close", "reader", "chat"), paint(canvas, s));
        }
    }

    @Test void missingImportedCopyKeepsLocalFolderButDisablesUnavailableExport() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var missing = new Version(1, home.resolve("v1.tex"), Optional.empty());
            s.paper = new Paper("a", "Imported paper", home, List.of(missing));
            s.kind = Notebook.Kind.IMPORTED;
            s.edition = 1;
            assertEquals(Set.of("assistants", "check_library", "literature_watch", "tools_scan", "project_zip", "folder", "verify_zip",
                    "paper_rename", "manuscript_back", "chat"),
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
            assertEquals(Set.of("newer", "check_library", "literature_watch", "tools_scan", "folder",
                    "project_zip", "export_zip", "verify_zip", "rebuild_zip", "paper_rename", "manuscript_back", "chat"),
                    paint(new StudioCanvas(), s));
            var original = s.paper;
            press(s, "literature_watch");
            assertEquals(ResearchSession.Screen.LITERATURE_WATCH, s.screen);
            press(s, "watch_back");
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, s.screen);
            assertSame(original, s.paper);
            assertEquals(1, s.edition);
            assertNull(s.run);
            press(s, "newer");
            assertEquals(ResearchSession.Screen.DESK, s.screen);
            assertEquals(2, s.edition);
            assertNull(s.pdf);
            press(s, "paper_tools");
            press(s, "diff");
            assertEquals(ResearchSession.Screen.DIFF, s.screen);
            assertEquals("First archived source", store.readVersion("example", 1));
        }
    }

    private static void press(ResearchSession session, String control) {
        session.execute("press", JsonNodeFactory.instance.objectNode().put("id", control));
    }

    private static void click(ResearchSession session, String id) {
        var button = session.state().required("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        int x = button.required("x").asInt(), y = button.required("y").asInt();
        assertTrue(session.input("ui_click", JsonNodeFactory.instance.objectNode().put("x", x).put("y", y))
                .path("ok").asBoolean(), id);
        session.nativeRelease(x, y);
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
            assertEquals(Set.of("tools_scan", "project_zip", "export_zip", "folder", "rebuild_zip", "verify_zip",
                    "paper_rename", "auto_start", "chat").contains(button.id()), button.nativeOnly(), button.id());
            var rect = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(58, 104, 1324, 753).contains(rect), button.id());
            assertTrue(areas.stream().noneMatch(rect::intersects), button.id());
            areas.add(rect);
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return controls;
    }
}
