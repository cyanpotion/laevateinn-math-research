package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.Loader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class SourceIdentityTest {
    private static final String SITE = "https://journal.example.org/trees";
    private static final String FILE = "https://archive.example.edu/trees.pdf?download=1";
    private static final String TITLE = "On finite trees";
    private static final String ENTRY = "Smith. " + TITLE + ". 2024.";
    private static final String BODY = "See [1].\n# References\n[1] " + ENTRY + " ";

    @TempDir Path home;

    private static PublicPreprint downloaded(String url, byte[] pdf) throws Exception {
        return PublicPreprint.fetch(url, () -> true,
                (request, _) -> DmtcsSourceTest.response(request, "application/pdf", pdf),
                Duration.ofSeconds(2)).orElseThrow();
    }

    @Test void matchingPublicReceiptPromotesReadingCopyButNeverBeforeByteVerification() throws Exception {
        Path profile = home.resolve("profile");
        Notebook notebook = new Notebook(home, profile);
        String paper = notebook.start(notebook.topics().add("Trees", "A question on trees").id(), "stable").id();
        notebook.saveDraft(paper, "Original", BODY + FILE);
        Path workspace = Files.createDirectories(notebook.store().open(paper).directory().resolve("private/workspace/sources"));
        byte[] pdf = DmtcsPdfTest.article(TITLE);
        Path path = Files.write(workspace.resolve("trees.pdf"), pdf);
        Files.writeString(workspace.resolve("trees.pdf.url"), FILE);
        assertEquals(1, SourceDesk.collectWorkspace(notebook, paper, 1, profile));
        assertTrue(SourceDesk.template(notebook, paper, 1, home, profile).contains(FILE));
        assertTrue(SourceDesk.matchQuote(notebook, paper, 1, profile, FILE, TITLE).isEmpty());
        assertFalse(SourceDesk.registerPublic(notebook, paper, 1, profile, FILE, "sha256-" + SourceDesk.hash(pdf), pdf));
        assertTrue(SourceDesk.registerPublic(notebook, paper, 1, profile, FILE, downloaded(FILE, pdf)));
        Files.delete(path);
        notebook = new Notebook(home, profile);
        assertFalse(SourceDesk.template(notebook, paper, 1, home, profile).contains("出处待核"));
        assertEquals("sha256:" + SourceDesk.hash(pdf) + "#page=1",
                SourceDesk.matchQuote(notebook, paper, 1, profile, FILE, TITLE).orElseThrow());
    }

    @Test void titleAuthorAndDateMustAgreeIfTheAlternateHasNoIdentifier() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var pdf = Loader.loadPDF(PublicPreprintTest.stamped("2401.12345v2", TITLE + "\nSmith 2024"))) {
            pdf.getDocumentInformation().setTitle(TITLE);
            pdf.save(bytes);
        }
        byte[] snapshot = bytes.toByteArray();
        var file = downloaded(FILE, snapshot);
        assertTrue(SourceIdentity.sameWork(SITE, ENTRY, FILE, file, snapshot));
        assertFalse(SourceIdentity.sameWork(SITE, ENTRY.replace("Smith", "Jones"), FILE, file, snapshot));
        assertFalse(SourceIdentity.sameWork(SITE, ENTRY.replace("2024", "2023"), FILE, file, snapshot));
        assertFalse(SourceIdentity.sameWork(SITE, ENTRY.replace("trees", "treesets"), FILE, file, snapshot));
        assertFalse(SourceIdentity.sameWork("https://arxiv.org/abs/2401.12345v3", ENTRY, FILE, file, snapshot));
    }
}
