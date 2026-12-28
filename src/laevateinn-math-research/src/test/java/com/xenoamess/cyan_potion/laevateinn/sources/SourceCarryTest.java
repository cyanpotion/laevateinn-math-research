package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceCarryTest {
    private static final String DOI = "https://doi.org/10.1234/trees";
    private static final String TREES = "Example. Trees. 2025. " + DOI;
    private static final String PATHS = "Example. Paths. 2024. https://example.org/paths";
    private static final String ORIGINAL = "See [1].\n# References\n[1] " + TREES;
    private static final String REVISED = "See [1] and [2].\n# References\n[1] " + PATHS + "\n[2] " + TREES;
    @TempDir Path home;
    private Notebook book;
    private String paper;
    private Path profile, pdf;

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = start("Trees");
        pdf = home.resolve("Local source.pdf");
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : List.of("A tree is connected.", "Private middle page.", "A tree has no cycles.")) {
                var page = new PDPage();
                doc.addPage(page);
                try (var content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(font, 12);
                    content.newLineAtOffset(72, 720);
                    content.showText(line);
                    content.endText();
                }
            }
            doc.save(pdf.toFile());
        }
    }

    private String start(String topic) throws IOException {
        return book.start(book.topics().add(topic, "Question on " + topic).id(), "stable").id();
    }

    private void register(int edition, String id, String origin, String version, String pages, Path path)
            throws IOException {
        String result = SourceDesk.save(book, paper, edition, home, profile, """
                操作=登记
                编号=%s
                题名=Local title
                来源=%s
                版本=%s
                页码=%s
                PDF=%s
                """.formatted(id, origin, version, pages, path));
        assertTrue(result.contains("已登记 " + id), result);
    }

    private void first() throws IOException {
        book.saveDraft(paper, "Original", ORIGINAL);
        register(1, "S1", "doi:10.1234/TREES", "v1", "1", pdf);
    }

    private int carry() throws IOException {
        return SourceDesk.carryUnchanged(book, paper, 2, profile);
    }

    @Test void renumberingKeepsOnlyTheSameDocumentsRegisteredPagesWithoutChangingGit() throws IOException {
        first();
        register(1, "S3", DOI, "v1", "3", pdf);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 1, profile));
        book.saveDraft(paper, "Revised", REVISED);
        var root = book.store().open(paper).directory();
        var head = root.resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        byte[] source = Files.readAllBytes(pdf);
        assertEquals(2, carry());
        book = new Notebook(home, profile);
        assertEquals(0, carry());
        assertEquals(Availability.READY, SourceDesk.probe(book, paper, 2, profile, DOI));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, DOI, "A tree is connected.")
                .orElseThrow().endsWith("#page=1"));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, DOI, "A tree has no cycles.")
                .orElseThrow().endsWith("#page=3"));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, DOI, "Private middle page.").isEmpty());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(book, paper, 2, profile, DOI, "Private middle page.", 2));
        assertEquals(commit, Files.readString(head));
        assertFalse(Files.exists(root.resolve("references")));
        assertArrayEquals(source, Files.readAllBytes(pdf));
        assertFalse(SourceDesk.excerpt(book, paper, 2, home, profile).contains("Local title"));
    }

    @Test void changedOrRepeatedRowsAndAmbiguousFilesDoNotBlockUnrelatedRegistrations() throws IOException {
        String prefix = REVISED + "\n[3] Other. Notes. 2024. https://example.org/notes"
                + "\n[4] Other. Draft. 2023. https://example.org/draft"
                + "\n[5] Other. Paper. 2024. https://example.org/paper";
        book.saveDraft(paper, "Original", prefix + "\n[6] " + PATHS);
        register(1, "S1", DOI, "v1", "1-2", pdf);
        register(1, "S2", "https://example.org/paths", "v1", "1", pdf);
        register(1, "S3", "https://example.org/notes", "v1", "1", pdf);
        register(1, "S4", "https://example.org/draft", "v1", "1", pdf);
        register(1, "S5", "https://example.org/paper", "v1", "1", pdf);
        register(1, "S6", "https://example.org/paper", "v2", "2", pdf);
        book.saveDraft(paper, "Revised", prefix.replace("Draft. 2023", "Draft. 2024")
                + "\n[6] Other. Notes. 2024. https://EXAMPLE.ORG/notes");
        assertEquals(1, carry());
        String report = SourceDesk.report(book, paper, 2, home, profile);
        assertTrue(report.contains("S1 · 登记时 PDF 第 1-2 页"), report);
        for (String name : List.of("paths", "notes", "draft", "paper")) {
            assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, "https://example.org/" + name));
        }
    }

    @Test void aMissingFileCannotResolveAmbiguityAndChangedMetadataOrBytesInvalidateThePointer() throws IOException {
        first();
        var other = Files.copy(pdf, home.resolve("Other.pdf"));
        register(1, "S2", DOI, "v1", "2", other);
        book.saveDraft(paper, "Revised", REVISED);
        Files.delete(other);
        assertEquals(0, carry());
        // The player can still explicitly choose a specific original.
        String form = "操作=沿用\n编号=S1";
        String prompt = SourceDesk.save(book, paper, 2, home, profile, form);
        assertTrue(prompt.contains("尚未沿用"));
        String code = prompt.lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(SourceDesk.save(book, paper, 2, home, profile, form + "\n" + code).contains("已沿用 S1"));
        book.saveDraft(paper, "Third", REVISED + "\n");
        var stamp = Files.getLastModifiedTime(pdf);
        Files.setLastModifiedTime(pdf, FileTime.fromMillis(stamp.toMillis() - 10_000));
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 3, profile));
        byte[] bytes = Files.readAllBytes(pdf);
        bytes[bytes.length - 1] ^= 1;
        Files.write(pdf, bytes);
        Files.setLastModifiedTime(pdf, stamp);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 3, profile));
        Files.delete(pdf);
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 3, profile));
    }

    @Test void aManualRegistrationOrAnExplicitRemovalBlocksAllAutomaticAdditions() throws IOException {
        first();
        book.saveDraft(paper, "Revised", REVISED);
        register(2, "S2", "https://example.org/paths", "v1", "3", pdf);
        assertEquals(0, carry());
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, DOI));
        String remove = "操作=移除\n编号=S2";
        String prompt = SourceDesk.save(book, paper, 2, home, profile, remove);
        String code = prompt.lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        assertTrue(SourceDesk.save(book, paper, 2, home, profile, remove + "\n" + code).contains("已移除"));
        book = new Notebook(home, profile);
        assertEquals(0, carry());
        assertTrue(SourceDesk.excerpt(book, paper, 2, home, profile).isEmpty());
    }

    @Test void neverSearchOtherPapersProfilesOrNonAdjacentEditions() throws IOException {
        first();
        book.saveDraft(paper, "Revised", REVISED);
        var other = start("Paths");
        book.saveDraft(other, "Original", ORIGINAL);
        book.saveDraft(other, "Revised", REVISED);
        assertEquals(0, SourceDesk.carryUnchanged(book, other, 2, profile));
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 2, home.resolve("another")));
        assertFalse(Files.exists(home.resolve("another")));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, this::carry);
        } finally {
            Thread.interrupted();
        }
        book.saveDraft(paper, "Third", REVISED + "\n");
        assertEquals(0, carry());
        assertEquals(0, SourceDesk.carryUnchanged(book, paper, 3, profile));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 3, profile, DOI));
    }
}
