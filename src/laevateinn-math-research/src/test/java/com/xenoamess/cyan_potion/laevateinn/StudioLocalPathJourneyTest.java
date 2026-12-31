package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(90)
final class StudioLocalPathJourneyTest {
    @TempDir Path root;

    @Test void oldWorkspaceSelectionOnlyPreparesAReadOnlyScan() throws Exception {
        var source = Files.createDirectory(root.resolve("旧工作区 Læ"));
        Files.createDirectory(source.resolve("papers"));
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("player"), true)) {
            room.nativeEditor();
            room.pdfImportChooser = ignored -> fail("An old workspace must not open the PDF chooser");
            room.directoryChooser = reply -> reply.complete(source, "");
            click(room, "library", "import_legacy");
            choose(room, "form_choose_directory", source);
            click(room, "form_confirm");
            finish(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
            assertTrue(room.report.contains("未发现候选旧稿"), room.report);
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }

    @Test void retainedRulePanelDoesNotSwitchLibrariesUntilConfirmed() throws Exception {
        var home = Files.createDirectory(root.resolve("game"));
        var profile = root.resolve("player");
        var source = Files.createDirectory(root.resolve("私人规范 Læ"));
        Files.writeString(source.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"3":["local-guidance.md"]}}
                """);
        Files.writeString(source.resolve("local-guidance.md"), "Check the boundary cases.");
        var selection = new RuleSelection(home, profile);
        try (var room = new ResearchSession(home, profile, true)) {
            room.nativeEditor();
            room.screen = ResearchSession.Screen.RULE_LIBRARY; // The settings shortcut stays hidden.
            room.directoryChooser = reply -> reply.complete(source, "");
            click(room, "rule_choose");
            choose(room, "form_choose_directory", source);
            assertNull(selection.status().root());
            click(room, "form_confirm");
            finish(room);
            assertEquals(source, selection.status().root(), room.message);
        }
    }

    @Test void zipChoosersPreserveTheSelectedMaterialsAndSeparateLocalConsent() throws Exception {
        StudioReproductionTest.installReproductionRules(root);
        var profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Counting paths", "How many edges?").id(), "stable");
        book.saveDraft(paper.id(), "Counting edges", "A path with one vertex has no edges.");
        try (var room = new ResearchSession(root, profile, false)) {
            room.nativeEditor();
            click(room, "library", "book_0", "paper_tools", "export_zip");
            room.chatText("replace.zip\n仅 PDF");
            Path snapshot = root.resolve("原稿 快照.zip");
            reviewZip(room, LocalFilePicker.Kind.SAVE_ZIP, snapshot);
            assertFalse(Files.exists(snapshot));
            click(room, "form_confirm");
            try (var zip = new ZipFile(snapshot.toFile())) {
                assertNotNull(zip.getEntry("paper/main.pdf"));
                assertNull(zip.getEntry("paper/main.tex"));
            }
            click(room, "verify_zip");
            reviewZip(room, LocalFilePicker.Kind.OPEN_ZIP, snapshot);
            click(room, "form_cancel", "rebuild_zip");
            Path rebuilt = root.resolve("脱敏 副本.zip");
            reviewZip(room, LocalFilePicker.Kind.SAVE_ZIP, rebuilt);
            click(room, "form_cancel");
            assertFalse(Files.exists(rebuilt));
        }
    }

    private static void reviewZip(ResearchSession room, LocalFilePicker.Kind expected, Path file)
            throws InterruptedException {
        room.fileChooser = (kind, reply) -> {
            assertEquals(expected, kind);
            reply.complete(List.of(file), "");
        };
        choose(room, "form_choose_file", file);
        click(room, "form_confirm");
        finish(room);
        assertTrue(room.formOpen(), room.message);
        assertFalse(room.state().path("controls").valueStream()
                .anyMatch(c -> c.path("id").asText().equals("form_choose_file")));
    }

    private static void choose(ResearchSession room, String id, Path picked) {
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        click(room, id);
        room.tick();
        assertTrue(room.formOpen());
        assertFalse(room.state().toString().contains(picked.getFileName().toString()));
    }

    private static void click(ResearchSession room, String... ids) {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).findFirst()
                    .orElseThrow(() -> new AssertionError(id + " " + room.message));
            int x = button.get("x").asInt(), y = button.get("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
        }
    }

    private static void finish(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            Thread.sleep(5);
            room.tick();
        }
    }
}
