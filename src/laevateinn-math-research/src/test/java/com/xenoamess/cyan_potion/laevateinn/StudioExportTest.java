package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipFile;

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
