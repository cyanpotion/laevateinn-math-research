package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewRevisionTest {
    @TempDir Path home;

    // Assemble ordinary frozen files directly. Reading a review must work without a Git repository.
    private Notebook archived(String id, String... pairs) throws Exception {
        var root = Files.createDirectories(home.resolve("researches").resolve(id));
        var json = new JsonMapper();
        var manifest = json.createObjectNode().put("schema", 1).put("paper_id", id).put("title", "Same title");
        var rows = manifest.putArray("versions");
        var working = Files.createDirectories(root.resolve("manuscript"));
        for (int i = 0; i < pairs.length; i += 2) {
            int n = i / 2 + 1;
            var dir = Files.createDirectories(root.resolve(String.format(Locale.ROOT, "editions/v%03d", n)));
            var row = rows.addObject().put("number", n).put("created", "2026-01-01T00:00:00Z");
            for (int j = 0; j < 2; j++) {
                String field = j == 0 ? "sourceSha256" : "pdfSha256";
                String file = j == 0 ? "main.tex" : "main.pdf";
                String content = pairs[i + j];
                if (content == null) {
                    row.putNull(field);
                } else {
                    Files.writeString(dir.resolve(file), content);
                    Files.writeString(working.resolve(file), content);
                    row.put(field, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(UTF_8))));
                }
            }
        }
        Files.write(root.resolve("paper.json"), json.writeValueAsBytes(manifest));
        return new Notebook(home, home.resolve("profile"));
    }

    @Test
    void bindsIdentityEditionAndBothMaterialsEvenIfTitlesAndTextMatch() throws Exception {
        var book = archived("left", "text", "pdf", "text", "pdf");
        archived("right", "text", "pdf");
        String first = ReviewRevision.revision(book, "left", 1);
        String latest = ReviewRevision.current(book, "left", 2);
        assertEquals(latest, ReviewRevision.revision(book, "left", 2));
        assertNotEquals(first, latest);
        assertNotEquals(first, ReviewRevision.revision(book, "right", 1));
        assertThrows(IOException.class, () -> ReviewRevision.current(book, "left", 1));
        assertThrows(IOException.class, () -> ReviewRevision.revision(book, "left", 0));
        assertThrows(IOException.class, () -> ReviewRevision.revision(book, "left", 3));
        assertThrows(IOException.class, () -> ReviewRevision.revision(book, "../left", 1));
        assertThrows(IOException.class, () -> ReviewRevision.compare(book, "left", 2, 1));
        archived("left", "text", "other PDF");
        assertNotEquals(first, ReviewRevision.revision(book, "left", 1));
        archived("left", "other text", "pdf");
        assertNotEquals(first, ReviewRevision.revision(book, "left", 1));
    }

    @Test
    void refusesDamagedArchivesAndDoesNotRevealPaths() throws Exception {
        var book = archived("paper", "private source", "private pdf");
        var dir = home.resolve("researches/paper/editions/v001");
        Files.writeString(dir.resolve("main.pdf"), "different");
        var failure = assertThrows(IOException.class, () -> ReviewRevision.revision(book, "paper", 1));
        assertFalse(failure.getMessage().contains(home.toString()));
        assertFalse(failure.getMessage().contains("private"));
        Files.delete(dir.resolve("main.pdf"));
        assertThrows(IOException.class, () -> ReviewRevision.revision(book, "paper", 1));
        Files.writeString(dir.resolve("main.pdf"), "private pdf");
        Files.writeString(dir.resolve("main.tex"), "different");
        assertThrows(IOException.class, () -> ReviewRevision.revision(book, "paper", 1));
    }

    @Test
    void externalWorkingEditsPreventRegistrationButNotHistoricalReading() throws Exception {
        var book = archived("paper", "text", "pdf");
        var working = home.resolve("researches/paper/manuscript");
        String key = ReviewRevision.current(book, "paper", 1);
        Files.writeString(working.resolve("main.tex"), "new text");
        assertThrows(IOException.class, () -> ReviewRevision.current(book, "paper", 1));
        Files.writeString(working.resolve("main.tex"), "text");
        Files.writeString(working.resolve("main.pdf"), "new preview");
        assertThrows(IOException.class, () -> ReviewRevision.current(book, "paper", 1));
        assertEquals(key, ReviewRevision.revision(book, "paper", 1));
    }

    @Test
    void comparisonFlagsWhatNeedsRecheckingWithoutQuotingArchive() throws Exception {
        var book = archived("paper", "secret", "pdf", "secret", "other pdf", "new secret", null);
        assertTrue(ReviewRevision.compare(book, "paper", 1, 1).contains("独立审阅"));
        assertTrue(ReviewRevision.compare(book, "paper", 1, 2).contains("排版"));
        String text = ReviewRevision.compare(book, "paper", 2, 3);
        assertTrue(text.contains("本机形式化"));
        assertTrue(text.contains("未附 PDF"));
        assertFalse(text.contains("secret"));
        assertEquals(ReviewRevision.revision(book, "paper", 3), ReviewRevision.current(book, "paper", 3));
    }
}
