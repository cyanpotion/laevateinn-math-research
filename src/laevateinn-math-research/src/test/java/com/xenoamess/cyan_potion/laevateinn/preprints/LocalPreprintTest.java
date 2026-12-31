package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LocalPreprintTest {
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void prepare() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Trees", "# Abstract\nTrees are connected.\n# Introduction\nOne edge.");
    }

    @Test void previewReadsTheNewestSavedNotesAndNeverReusesAnEarlierAuthorization() throws Exception {
        var initial = LocalPreprint.preview(book, id, 1, profile);
        assertTrue(initial.review().contains("Trees are connected."), initial.review());
        assertTrue(initial.review().contains("待补充"));
        assertTrue(initial.review().contains("纯文本预览"));
        Path target = home.resolve("local.zip");
        initial.export(target);
        try (var zip = new ZipFile(target.toFile())) {
            assertEquals(3, zip.size());
            assertArrayEquals(book.store().readPdf(id, 1), zip.getInputStream(zip.getEntry("main.pdf")).readAllBytes());
            assertEquals(initial.review(), new String(zip.getInputStream(zip.getEntry("review.txt")).readAllBytes(), UTF_8));
            assertArrayEquals(ResearchSupplement.build(book, id, 1).zip(),
                    zip.getInputStream(zip.getEntry("research.zip")).readAllBytes());
        }
        assertThrows(IOException.class, () -> initial.export(target));
        book.saveDraft(id, "Revised trees", "# Abstract\nEvery tree has a leaf.\n# Introduction\nProof.");
        assertThrows(IOException.class, () -> initial.export(home.resolve("stale.zip")));
        assertFalse(Files.exists(home.resolve("stale.zip")));
        assertThrows(IOException.class, () -> LocalPreprint.preview(book, id, 1, profile));
        var fresh = LocalPreprint.preview(book, id, 2, profile);
        assertTrue(fresh.review().contains("Revised trees") && fresh.review().contains("Every tree has a leaf."));
        assertFalse(fresh.review().contains("Trees are connected."));
        assertFalse(Files.exists(profile.resolve("publications")));
        assertFalse(Files.exists(profile.resolve("preprint-drafts")));
    }

    @Test void changingPublicFieldsInvalidatesThePreviewWithoutExposingPrivateAccountDetails() throws Exception {
        var initial = LocalPreprint.preview(book, id, 1, profile);
        String form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("本机账号=", "本机账号=private-local-name")
                .replace("关键词=", "关键词=vertices");
        assertTrue(PreprintDesk.save(book, id, 1, home, profile, form).startsWith("已保存"));
        assertThrows(IOException.class, () -> initial.export(home.resolve("changed.zip")));
        assertFalse(Files.exists(home.resolve("changed.zip")));
        var current = LocalPreprint.preview(book, id, 1, profile);
        assertTrue(current.review().contains("关键词=vertices"));
        for (String secret : new String[]{"private-local-name", home.toString(), "本机账号="}) {
            assertFalse(current.review().contains(secret));
        }
        assertThrows(IOException.class, () -> current.export(profile.resolve("private.zip")));
        assertThrows(IOException.class, () -> PreprintDesk.publication(book, id, 1, profile));
        assertFalse(Files.exists(profile.resolve("publications")));
    }
}
