package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PreprintPdfTest {
    private static final List<Author> AUTHORS = List.of(new Author("Example, Alice", "", ""));
    private static final String PRIVATE = "hidden-review@example.invalid";
    @TempDir Path root;

    @Test
    void reviewsOnlyTheSelectedEditionAndUsesTheFullPublicMetadata() throws Exception {
        var first = pdf(false);
        var second = pdf(true);
        var notebook = archive(first, second);
        var review = PreprintPdf.inspect(notebook, "paper", 1, AUTHORS, "On trees", "Abstract", List.of("trees", "graphs"));
        assertTrue(review.clear());
        assertTrue(review.summary().contains("人工核对"));
        assertEquals(first.length, review.size());
        assertEquals(sha256(first), review.sha256());
        assertEquals(review.sha256(), PreprintPdf.digest(notebook, "paper", 1));
        assertEquals(sha256(second), PreprintPdf.digest(notebook, "paper", 2));
        assertFalse(PreprintPdf.inspect(notebook, "paper", 1, AUTHORS).clear());
        assertFalse(PreprintPdf.inspect(notebook, "paper", 1, List.of(), "On trees", "Abstract",
                List.of("trees", "graphs")).clear());
    }

    @Test
    void enteredPropertiesAreComparedEvenWhenTheReleaseIsMissingRequiredFields() throws Exception {
        var notebook = archive(pdf(false));
        var profile = root.resolve("profile");
        var form = PreprintDesk.template(notebook, "paper", 1, root, profile)
                .replace("作者=", "作者=Example, Alice")
                .replace("英文题名=", "英文题名=On trees")
                .replace("摘要=", "摘要=Abstract")
                .replace("关键词=", "关键词=trees；graphs");
        String matched = PreprintDesk.save(notebook, "paper", 1, root, profile, form);
        assertTrue(matched.contains("待补充") && matched.contains("结构检查未发现"), matched);
        assertFalse(matched.contains("逐字对照"));
        String changed = PreprintDesk.template(notebook, "paper", 1, root, profile).replace("graphs", "cycles");
        String warning = PreprintDesk.save(notebook, "paper", 1, root, profile, changed);
        assertTrue(warning.contains("文档属性"), warning);
        assertFalse(warning.contains("cycles"));
    }

    @Test
    void reportsOnlyCategoriesWhenReviewCommentsAndUnconfirmedNamesArePresent() throws Exception {
        var bytes = pdf(true);
        var notebook = archive(bytes);
        var review = PreprintPdf.inspect(notebook, "paper", 1, AUTHORS);
        assertFalse(review.clear());
        assertTrue(review.summary().contains("未确认作者"));
        assertTrue(review.summary().contains("批注"));
        assertFalse(review.toString().contains(PRIVATE));
        assertFalse(review.summary().contains("On trees"));
        assertArrayEquals(bytes, Files.readAllBytes(root.resolve("shelf/book/editions/v001/main.pdf")));
    }

    @Test
    void rejectsMissingMovedAndModifiedArchivesWithoutRevealingPrivateNames() throws Exception {
        var notebook = archive(pdf(false));
        var path = root.resolve("shelf/book/editions/v001/main.pdf");
        Files.write(path, pdf(true));
        var error = assertThrows(IOException.class, () -> PreprintPdf.inspect(notebook, "paper", 1, AUTHORS));
        assertFalse(error.getMessage().contains(root.toString()));
        assertNull(error.getCause());
        assertThrows(IOException.class, () -> PreprintPdf.digest(notebook, "paper", 1));
        Files.move(path, path.resolveSibling("other.pdf"));
        for (int number : List.of(-1, 0, 1, 2)) {
            assertThrows(IOException.class, () -> PreprintPdf.inspect(notebook, "paper", number, AUTHORS));
            assertThrows(IOException.class, () -> PreprintPdf.digest(notebook, "paper", number));
        }
    }

    @Test
    void matchingDigestDoesNotMakeAMalformedPdfReviewable() throws Exception {
        byte[] malformed = PRIVATE.getBytes(UTF_8);
        var notebook = archive(malformed);
        assertEquals(sha256(malformed), PreprintPdf.digest(notebook, "paper", 1));
        var error = assertThrows(IOException.class, () -> PreprintPdf.inspect(notebook, "paper", 1, AUTHORS));
        assertFalse(error.getMessage().contains(PRIVATE));
        assertNull(error.getCause());
    }

    private static byte[] pdf(boolean privateNotes) throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var info = doc.getDocumentInformation();
            info.setAuthor(privateNotes ? PRIVATE : AUTHORS.getFirst().name());
            info.setTitle("On trees");
            info.setSubject("Abstract");
            info.setKeywords("trees, graphs");
            if (privateNotes) {
                var annotation = new PDAnnotationText();
                annotation.setContents(PRIVATE);
                annotation.setHidden(true);
                page.getAnnotations().add(annotation);
            }
            var output = new ByteArrayOutputStream();
            doc.save(output);
            return output.toByteArray();
        }
    }

    // Read-only shelf fixture. No repository or user identity is required for a disclosure report.
    private Notebook archive(byte[]... files) throws Exception {
        var book = root.resolve("shelf/book");
        var versions = new java.util.StringJoiner(",");
        for (int i = 0; i < files.length; i++) {
            var dir = Files.createDirectories(book.resolve("editions/v00" + (i + 1)));
            Files.write(dir.resolve("main.pdf"), files[i]);
            Files.writeString(dir.resolve("main.tex"), "Test");
            versions.add(String.format(java.util.Locale.ROOT, """
                    {"number":%d,"created":"2026-01-01T00:00:00Z","sourceSha256":"%s","pdfSha256":"%s"}
                    """, i + 1, sha256("Test".getBytes(UTF_8)), sha256(files[i])));
        }
        Files.writeString(book.resolve("paper.json"), """
                {"schema":1,"paper_id":"paper","title":"Private shelf","versions":[%s]}
                """.formatted(versions));
        return new Notebook(root, root.resolve("profile"), root.resolve("shelf"));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
