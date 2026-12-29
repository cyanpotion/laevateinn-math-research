package com.xenoamess.cyan_potion.laevateinn.zenodo;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ZenodoDisclosureTest {
    @Test void directAuthorConstructionCannotSmuggleAdditionalLinesOrInvisibleDirectionChanges() {
        for (String marker : List.of("\n", "\r", "\t", "\u0000", "\u0085", "\u2028", "\u2029", "\u202e", "\uD800")) {
            var name = assertThrows(IllegalArgumentException.class,
                    () -> new ZenodoClient.Author("Test, A" + marker + "Other", "", ""));
            var affiliation = assertThrows(IllegalArgumentException.class,
                    () -> new ZenodoClient.Author("Test, A", "Sample" + marker + "Lab", ""));
            assertThrows(IllegalArgumentException.class,
                    () -> new ZenodoClient.Author("Test, A", "", marker + "0000-0002-1694-233X"));
            assertFalse(name.getMessage().contains("Other"));
            assertFalse(affiliation.getMessage().contains("Sample"));
        }
        var author = new ZenodoClient.Author("  García-López, Zoë  ", " 数学研究所; Lab Ⅱ ", null);
        assertEquals("García-López, Zoë", author.name());
        assertEquals("数学研究所; Lab Ⅱ", author.affiliation());
        assertEquals("", author.orcid());
    }

    @Test void localPreviewAcceptsOnlyTheSelectedAuthorAndRejectsComments(@TempDir Path home) throws IOException {
        var fields = new ZenodoClient.Metadata("Trees", "A study.", "Editing only.",
                List.of(new ZenodoClient.Author("Example, Alice", "", "")),
                List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
        Path file = home.resolve("private-filename.pdf");
        try (var client = new ZenodoClient(ZenodoClient.Site.SANDBOX, "mock".toCharArray(),
                (request, limit) -> fail("Preview must not contact any service"))) {
            var unreadable = assertThrows(IOException.class, () -> client.prepare("paper", "v1", file, fields));
            assertFalse(unreadable.toString().contains("private"));
            assertNull(unreadable.getCause());
            write(file, "Example, Alice", false);
            assertTrue(client.prepare("paper", "v1", file, fields).size() > 0);
            for (boolean comment : new boolean[]{false, true}) {
                write(file, comment ? "Example, Alice" : "private-author", comment);
                var failure = assertThrows(IOException.class, () -> client.prepare("paper", "v1", file, fields));
                assertTrue(failure.getMessage().contains(comment ? "批注" : "作者"));
                assertFalse(failure.toString().contains("private"));
                assertNull(failure.getCause());
            }
        }
    }

    private static void write(Path file, String author, boolean comment) throws IOException {
        try (var doc = new PDDocument()) {
            // A private annotation on the last page must still block a long preprint.
            if (comment) {
                for (int i = 0; i < 300; i++) doc.addPage(new PDPage());
            }
            var page = new PDPage();
            doc.addPage(page);
            doc.getDocumentInformation().setAuthor(author);
            if (comment) {
                var note = new PDAnnotationText();
                note.setContents("private-review");
                page.getAnnotations().add(note);
            }
            try (var output = Files.newOutputStream(file)) {
                doc.save(output);
            }
        }
    }
}
