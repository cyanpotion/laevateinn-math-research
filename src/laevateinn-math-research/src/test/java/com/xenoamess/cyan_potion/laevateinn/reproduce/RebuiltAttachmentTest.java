package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preprints.ResearchSupplement;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class RebuiltAttachmentTest {
    private static final Notebook.Draft DRAFT = new Notebook.Draft("Counting edges", "A triangle has three edges.");
    @TempDir Path home;

    private Notebook archive(byte[] pdf) throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        book.store().create("test", "Private title");
        book.store().saveDraft("test", ArticleSource.write(DRAFT.title(), DRAFT.body()), pdf);
        return book;
    }

    private static byte[] article(String text) throws IOException {
        try (var doc = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var page = new PDPage();
            doc.addPage(page);
            try (var stream = new PDPageContentStream(doc, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                stream.newLineAtOffset(50, 600);
                stream.showText(text);
                stream.endText();
            }
            // pdfTeX supplies two equal 16-byte identifiers, retained by the metadata cleanup.
            var identifier = new COSString(new byte[16]);
            identifier.setForceHexForm(true);
            var ids = new COSArray();
            ids.add(identifier);
            ids.add(identifier);
            doc.getDocument().setDocumentID(ids);
            doc.save(bytes);
            // Two adjacent PDF names are legal. A whole-file path regex sees " /Type/" here.
            String pdf = bytes.toString(ISO_8859_1);
            assertTrue(pdf.contains("/Type /XRef"));
            return pdf.replace("/Type /XRef", " /Type/XRef").getBytes(ISO_8859_1);
        }
    }

    private Path rebuild(int edition, Notebook.Draft draft, byte[] pdf) throws IOException {
        var pack = new RebuiltZip(edition, "a".repeat(64), "MiKTeX-pdflatex", draft, pdf);
        Path file = home.resolve("reproduction.zip");
        try (var stream = Files.newOutputStream(file)) {
            pack.write(stream);
        }
        return file;
    }

    private static byte[] included(ResearchSupplement supplement) throws IOException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(supplement.zip()), UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals("data/reproduction.zip")) return zip.readAllBytes();
            }
        }
        throw new AssertionError("Missing reproduction ZIP");
    }

    @Test void onlyTheTwoRebuiltFileIdentifiersMayChangeAndTheOriginalZipIsKept() throws IOException {
        var original = article(DRAFT.body());
        var book = archive(original);
        var path = rebuild(1, DRAFT, original);
        var before = ResearchSupplement.build(book, "test", 1, List.of(path));
        assertArrayEquals(Files.readAllBytes(path), included(before));
        String prior = RebuiltZip.fileDigest(path);
        var time = Files.getLastModifiedTime(path);
        long size = Files.size(path);

        String id = "1".repeat(32);
        String changed = new String(original, ISO_8859_1).replaceFirst(
                "/ID \\[<[0-9A-F]{32}> <[0-9A-F]{32}>]", "/ID [<" + id + "> <" + id + ">]");
        rebuild(1, DRAFT, changed.getBytes(ISO_8859_1));
        Files.setLastModifiedTime(path, time);
        assertEquals(size, Files.size(path));
        assertThrows(IOException.class, () -> RebuiltAttachment.verify(path, prior, 1,
                book.store().readVersion("test", 1), original));
        var after = ResearchSupplement.forPublication(book, "test", 1, List.of(path), Optional.empty());
        assertNotEquals(before.sha256(), after.sha256());
        assertArrayEquals(Files.readAllBytes(path), included(after));
        assertTrue(after.description().contains(RebuiltZip.fileDigest(path)));
    }

    @Test void rejectOtherEditionsDifferentInputsAndAppendedPayloadsEvenWithAValidManifest() throws IOException {
        var pdf = article(DRAFT.body());
        var book = archive(pdf);
        var path = rebuild(2, DRAFT, pdf);
        rejected(book, path);
        rebuild(1, new Notebook.Draft("A different paper", DRAFT.body()), pdf);
        rejected(book, path);
        rebuild(1, DRAFT, article("This text is from another edition."));
        rejected(book, path);
        var modified = new String(pdf, ISO_8859_1).replace(" /Type/XRef", "/Type /XRef");
        rebuild(1, DRAFT, modified.getBytes(ISO_8859_1));
        rejected(book, path);
        rebuild(1, DRAFT, pdf);
        Files.writeString(path, "extra", java.nio.file.StandardOpenOption.APPEND);
        rejected(book, path);
    }

    @Test void evenIdenticalArchivedPdfBytesNeedAnAnonymousTextLayer() throws IOException {
        var pdf = article("private@example.invalid");
        rejected(archive(pdf), rebuild(1, DRAFT, pdf));
    }

    @Test void ordinaryArchivesStillUseThePublicDataCheck() throws IOException {
        var book = archive(article(DRAFT.body()));
        var path = home.resolve("reproduction.zip");
        for (String value : List.of("x,y\n1,2\n", "x,y\ntoken=private")) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
                SnapshotZip.put(zip, "manifest.json", "{\"schema\":2,\"edition\":3}".getBytes(UTF_8));
                SnapshotZip.put(zip, "items.csv", value.getBytes(UTF_8));
            }
            if (value.contains("token")) rejected(book, path);
            else assertArrayEquals(Files.readAllBytes(path),
                    included(ResearchSupplement.build(book, "test", 1, List.of(path))));
        }
    }

    private void rejected(Notebook book, Path path) {
        var error = assertThrows(IOException.class, () -> ResearchSupplement.build(book, "test", 1, List.of(path)));
        assertFalse(error.getMessage().contains("private"));
        assertFalse(error.getMessage().contains(home.toString()));
        assertNull(error.getCause());
    }
}
