package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioExportTest {
    @TempDir static Path home;
    @TempDir Path output;
    private ResearchSession session;
    private final Dialog dialog = new Dialog();

    private static final class Dialog implements StudioExport.Dialog {
        String title;
        String text;
        ResearchSession.Edit next;

        @Override public void edit(String title, String initial, ResearchSession.Edit accept) {
            assertNull(next);
            this.title = title;
            text = initial;
            next = accept;
        }

        void accept(String value) throws IOException {
            var pending = next;
            next = null;
            pending.accept(value);
        }
    }

    @BeforeAll static void archive() throws IOException {
        var store = new PaperStore(home.resolve("researches"));
        store.create("a", "shelf title");
        store.saveDraft("a", "older manuscript", "%PDF-1.4\n/Author (Example)".getBytes(UTF_8));
        store.saveDraft("a", "newer manuscript", "%PDF-1.4\nnew".getBytes(UTF_8));
        store.saveDraft("a", "source only", null);
        store.saveDraft("a", "% /home/localprivate/projects\n\\author{Private Author}\nDraft", null);
        store.saveDraft("a", "access_token = " + "X".repeat(32), null);
        store.saveDraft("a", "external change fixture", null);
        store.saveDraft("a", "access_token = " + "Y".repeat(32), "%PDF-1.4\nsafe copy".getBytes(UTF_8));
    }

    @BeforeEach void open() throws IOException {
        session = new ResearchSession(home, home.resolve("profile"), false);
        session.paper = session.notebook.store().open("a");
        session.screen = ResearchSession.Screen.DESK;
        session.kind = Notebook.Kind.NOTES;
        session.edition = 1;
    }

    @AfterEach void close() {
        session.close();
    }

    private void click(String id) {
        var button = session.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(session.input("ui_click", point).path("ok").asBoolean(), id);
    }

    @Test void desktopPicksTheFileFirstAndOnlyOffersMaterialsWhenThereIsAChoice() throws IOException {
        session.nativeEditor();
        session.screen = ResearchSession.Screen.PAPER_TOOLS;
        var choices = new ArrayDeque<PdfFilePicker.FilesReply>();
        session.fileChooser = (kind, reply) -> {
            assertEquals(LocalFilePicker.Kind.SAVE_ZIP, kind);
            assertFalse(session.form.showing() || session.picker.showing());
            choices.add(reply);
        };
        click("export_zip");
        choices.remove().complete(List.of(), "");
        session.tick();
        assertFalse(session.form.showing() || session.picker.showing());

        Path target = output.resolve("selected.zip");
        click("export_zip");
        choices.remove().complete(List.of(target), "");
        session.tick();
        assertTrue(session.picker.showing());
        assertFalse(session.form.showing());
        session.picker.key("ESCAPE");
        assertFalse(session.form.showing() || Files.exists(target));

        click("export_zip");
        choices.remove().complete(List.of(target), "");
        session.tick();
        click("choice_2");
        assertFalse(Files.exists(target));
        click("form_confirm");
        assertEquals(ReproductionBundle.preview(session.notebook.store(), "a", 1, Set.of(Material.SOURCE)).receipt(),
                ReproductionBundle.verify(target));

        session.kind = Notebook.Kind.IMPORTED;
        Path pdf = output.resolve("imported.zip");
        click("export_zip");
        choices.remove().complete(List.of(pdf), "");
        session.tick();
        assertFalse(session.picker.showing() || Files.exists(pdf));
        click("form_confirm");
        assertEquals(ReproductionBundle.preview(session.notebook.store(), "a", 1, Set.of(Material.PDF)).receipt(),
                ReproductionBundle.verify(pdf));
    }

    @Test void exactOlderEditionAndDisclosureAreShownBeforeWriting() throws IOException {
        Path target = output.resolve("第 1 稿 æ.zip");
        var expected = ReproductionBundle.preview(session.notebook.store(), "a", 1,
                Set.of(Material.SOURCE, Material.PDF)).receipt();
        StudioExport.request(session, dialog);
        assertTrue(dialog.title.contains("绝对路径"));
        assertEquals("", dialog.text);
        dialog.accept("\"" + target + "\"");
        assertFalse(Files.exists(target));
        assertTrue(dialog.title.contains("署名"));
        assertTrue(dialog.text.contains(ReproductionBundle.DISCLOSURE));
        assertTrue(dialog.text.contains("PDF 属性、附件及历史记录未能核对"));
        assertFalse(dialog.text.contains("Example"));
        assertFalse(dialog.text.contains("older manuscript"));
        assertTrue(dialog.text.contains("第 1 稿"));
        assertTrue(dialog.text.contains(target.toString()));
        assertTrue(dialog.text.contains(expected.archiveSha256()));
        for (var file : expected.manifest().files()) {
            assertTrue(dialog.text.contains(file.path()));
            assertTrue(dialog.text.contains(file.sha256()));
        }
        dialog.accept(dialog.text);
        assertEquals(expected, ReproductionBundle.verify(target));
        assertTrue(session.message.contains("未上传"));
        try (var zip = new ZipFile(target.toFile())) {
            assertEquals("older manuscript", new String(zip.getInputStream(zip.getEntry("paper/main.tex"))
                    .readAllBytes(), UTF_8));
        }
    }

    @Test void optionalSelectionRestrictsThePreviewAndTheActualArchive() throws IOException {
        for (var selection : Material.values()) {
            boolean pdf = selection == Material.PDF;
            Path target = output.resolve(selection + ".zip");
            StudioExport.request(session, dialog);
            assertTrue(dialog.title.contains("仅 PDF"));
            assertTrue(dialog.title.contains("仅源码"));
            dialog.accept(target + (pdf ? "\r\n仅 PDF" : "\n仅源码"));
            assertEquals(pdf, dialog.text.contains("paper/main.pdf"));
            assertEquals(!pdf, dialog.text.contains("paper/main.tex"));
            assertEquals(pdf, dialog.text.contains("PDF 属性、附件及历史记录未能核对"));
            var expected = ReproductionBundle.preview(session.notebook.store(), "a", 1, Set.of(selection)).receipt();
            assertTrue(dialog.text.contains(expected.archiveSha256()));
            dialog.accept(dialog.text);
            assertEquals(expected, ReproductionBundle.verify(target));
            try (var zip = new ZipFile(target.toFile())) {
                assertEquals(pdf, zip.getEntry("paper/main.pdf") != null);
                assertEquals(!pdf, zip.getEntry("paper/main.tex") != null);
            }
        }
    }

    @Test void privateSourceBlocksFullExportButAllowsExplicitPdfOnly() throws IOException {
        session.edition = 7;
        Path target = output.resolve("public.zip");
        for (String selection : Set.of("", "\n仅源码")) {
            StudioExport.request(session, dialog);
            dialog.accept(target + selection);
            assertNull(dialog.next);
            assertTrue(session.message.contains("凭据"));
            assertFalse(session.message.contains("Y".repeat(32)));
            assertFalse(Files.exists(target));
        }
        StudioExport.request(session, dialog);
        dialog.accept(target + "\n仅PDF");
        assertTrue(dialog.text.contains("仅 PDF，无源码"));
        assertFalse(dialog.text.contains("Y".repeat(32)));
        dialog.accept(dialog.text);
        assertEquals(ReproductionBundle.preview(session.notebook.store(), "a", 7, Set.of(Material.PDF)).receipt(),
                ReproductionBundle.verify(target));
    }

    @Test void unknownContradictoryOrUnavailableSelectionsNeverFallBackToBoth() throws IOException {
        Path target = output.resolve("ambiguous.zip");
        for (String selection : Set.of("仅 PFD", "仅 PDF\n仅源码", "仅源码\n仅PDF")) {
            StudioExport.request(session, dialog);
            dialog.accept(target + "\n" + selection);
            assertNull(dialog.next);
            assertTrue(session.message.contains("未导出"));
        }
        session.edition = 3;
        StudioExport.request(session, dialog);
        dialog.accept(target + "\n仅 PDF");
        assertNull(dialog.next);
        assertFalse(Files.exists(target));
    }

    @Test void nameCollisionOrUnportableNameRejectsBeforeApprovalAndRetryUsesTheNewEdition() throws IOException {
        var existing = Files.writeString(output.resolve("ÉTUDE.zip"), "preserve");
        for (var name : Set.of("ÉTUDE.zip", "E\u0301TUDE.zip", "文".repeat(84) + ".zip")) {
            StudioExport.request(session, dialog);
            dialog.accept(output.resolve(name) + "\n仅 PDF");
            assertNull(dialog.next);
            assertTrue(session.message.contains("文件名"));
        }
        assertEquals("preserve", Files.readString(existing));

        session.edition = 2;
        var retry = output.resolve("revised.zip");
        StudioExport.request(session, dialog);
        dialog.accept(retry + "\n仅 PDF");
        var expected = ReproductionBundle.preview(session.notebook.store(), "a", 2, Set.of(Material.PDF)).receipt();
        assertTrue(dialog.text.contains("第 2 稿 · 仅 PDF，无源码"));
        assertTrue(dialog.text.contains(retry.toString()));
        assertTrue(dialog.text.contains(expected.archiveSha256()));
        assertFalse(dialog.text.contains("paper/main.tex"));
        dialog.accept(dialog.text);
        assertEquals(expected, ReproductionBundle.verify(retry));
        assertEquals("preserve", Files.readString(existing));
    }

    @Test void explicitSingleMaterialMustBeAvailableInThatEdition() throws IOException {
        var target = output.resolve("single.zip");
        session.kind = Notebook.Kind.IMPORTED;
        StudioExport.request(session, dialog);
        assertTrue(dialog.title.contains("仅 PDF"));
        dialog.accept(target + "\n仅源码");
        assertNull(dialog.next);
        assertFalse(Files.exists(target));

        StudioExport.request(session, dialog);
        dialog.accept(target + "\n仅 PDF");
        assertTrue(dialog.text.contains("仅 PDF，无源码"));
        dialog.accept(dialog.text);
        assertEquals(ReproductionBundle.preview(session.notebook.store(), "a", 1, Set.of(Material.PDF)).receipt(),
                ReproductionBundle.verify(target));

        session.kind = Notebook.Kind.NOTES;
        session.edition = 3;
        StudioExport.request(session, dialog);
        assertTrue(dialog.title.contains("仅源码"));
        var source = output.resolve("single-source.zip");
        dialog.accept(source + "\n仅源码");
        assertTrue(dialog.text.contains("仅 LaTeX 源码，无 PDF"));
        dialog.accept(dialog.text);
        assertEquals(ReproductionBundle.preview(session.notebook.store(), "a", 3, Set.of(Material.SOURCE)).receipt(),
                ReproductionBundle.verify(source));
    }

    @Test void replacingTheDestinationDirectoryInvalidatesApproval() throws IOException {
        Path dir = Files.createDirectory(output.resolve("before"));
        Path target = dir.resolve("copy.zip");
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        Path moved = Files.move(dir, output.resolve("moved"));
        Files.createDirectory(dir);
        dialog.accept(dialog.text);
        assertTrue(session.message.contains("确认已失效"));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(moved.resolve(target.getFileName())));
    }

    @Test void disclosureIsBoundToTheActualSelectionAndDoesNotQuoteSensitiveDetails() throws IOException {
        session.edition = 4;
        Path target = output.resolve("private.zip");
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        assertTrue(dialog.text.contains("源码含疑似本机路径"));
        assertTrue(dialog.text.contains("源码含疑似身份"));
        assertFalse(dialog.text.contains("localprivate"));
        assertFalse(dialog.text.contains("Private Author"));
        assertFalse(dialog.text.contains("PDF 属性、附件及历史记录未能核对"));
        dialog.accept(dialog.text.replace("源码含疑似身份", "已核对"));
        assertTrue(session.message.contains("未导出"));
        assertFalse(Files.exists(target));
        session.edition = 5;
        StudioExport.request(session, dialog);
        assertNull(dialog.next);
        assertTrue(session.message.contains("凭据"));
        assertFalse(session.message.contains("X".repeat(32)));
        assertFalse(session.message.contains(home.toString()));
    }

    @Test void externalChangesAfterPreviewInvalidateApprovalAndDoNotExposeDetails() throws IOException {
        session.edition = 6;
        Path target = output.resolve("new.zip");
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        Path archive = session.paper.versions().get(session.edition - 1).source();
        byte[] saved = Files.readAllBytes(archive);
        try {
            Files.writeString(archive, "Private revision");
            dialog.accept(dialog.text);
            assertTrue(session.message.contains("确认已失效"));
            assertFalse(session.message.contains(home.toString()));
            assertFalse(session.message.contains("Private"));
            assertFalse(Files.exists(target));
        } finally {
            Files.write(archive, saved);
        }
    }

    @Test void changedVersionInvalidatesEitherPrompt() throws IOException {
        Path target = output.resolve("stale.zip");
        StudioExport.request(session, dialog);
        session.edition = 2;
        dialog.accept(target.toString());
        assertNull(dialog.next);
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        session.edition = 1;
        dialog.accept(dialog.text);
        assertFalse(Files.exists(target));
        assertTrue(session.message.contains("未导出"));
    }

    @Test void editedApprovalAndDestinationRaceNeverOverwrite() throws IOException {
        Path target = output.resolve("safe.zip");
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        dialog.accept(dialog.text + " changed");
        assertFalse(Files.exists(target));
        StudioExport.request(session, dialog);
        dialog.accept(target.toString());
        Files.writeString(target, "already here");
        dialog.accept(dialog.text);
        assertEquals("already here", Files.readString(target));
        assertTrue(session.message.contains("未完成"));
    }

    @Test void onlyNewAbsoluteZipOutsideTheLibraryReachesConfirmation() throws IOException {
        var existing = Files.writeString(output.resolve("exists.zip"), "pending");
        for (String input : Set.of("relative.zip", "\\\\server\\share\\archive.zip", output.resolve("wrong.txt").toString(),
                output.resolve("file\u202e.zip").toString(), output.resolve("x\u2028file.zip").toString(),
                session.paper.directory().resolve("unsafe.zip").toString(), existing.toString())) {
            StudioExport.request(session, dialog);
            dialog.accept(input);
            assertNull(dialog.next);
        }
        assertEquals("pending", Files.readString(existing));
        session.edition = 0;
        StudioExport.request(session, dialog);
        assertNull(dialog.next);
        assertTrue(session.message.contains("存档"));
    }

    @Test void omitsImportedSourcePlaceholderAndMissingPreview() throws IOException {
        session.kind = Notebook.Kind.IMPORTED;
        StudioExport.request(session, dialog);
        dialog.accept(output.resolve("read-only.zip").toString());
        assertTrue(dialog.text.contains("paper/main.pdf"));
        assertFalse(dialog.text.contains("paper/main.tex"));
        assertTrue(dialog.text.contains("仅 PDF，无源码"));
        dialog.accept(dialog.text);
        session.kind = Notebook.Kind.NOTES;
        session.edition = 3;
        StudioExport.request(session, dialog);
        dialog.accept(output.resolve("source-only.zip").toString());
        assertTrue(dialog.text.contains("paper/main.tex"));
        assertFalse(dialog.text.contains("paper/main.pdf"));
        assertTrue(dialog.text.contains("仅 LaTeX 源码，无 PDF"));
    }
}
