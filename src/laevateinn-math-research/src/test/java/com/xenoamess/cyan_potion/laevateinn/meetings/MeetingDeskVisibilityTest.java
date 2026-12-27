package com.xenoamess.cyan_potion.laevateinn.meetings;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class MeetingDeskVisibilityTest {
    private static final Path HOME = Path.of(".");
    @TempDir Path profile;
    private Notebook book;

    @BeforeEach void open() throws Exception {
        var shelf = profile.resolve("shelf");
        Path paper = shelf.resolve("paper-one");
        var source = "A finite graph.".getBytes(UTF_8);
        Files.write(Files.createDirectories(paper.resolve("editions/v001")).resolve("main.tex"), source);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"one","title":"Graphs","versions":[
                 {"number":1,"created":"2026-01-01T00:00:00Z","sourceSha256":"%s"}]}
                """.formatted(hash));
        book = new Notebook(HOME, profile, shelf);
        save(edit().replace("议题=", "议题=边数非负").replace("位置=", "位置=引理一"));
    }

    private String edit() throws IOException {
        return MeetingDesk.template(book, "one", 1, HOME, profile);
    }

    private void save(String form) throws IOException {
        MeetingDesk.save(book, "one", 1, HOME, profile, form);
    }

    @Test void restoredBlankReplyCannotExposeTheOtherSeatOrCreateAgreement() throws Exception {
        for (String comment : List.of("边数为有限集合基数", "计数非负")) {
            save(edit().replace("立场=待核", "立场=支持").replace("批注=", "批注=" + comment)
                    .replace("复核=", "复核=检查空图"));
        }
        Path file = MeetingFile.read(book, "one", 1, profile).path();
        String original = Files.readString(file);
        for (String field : List.of("计数非负", "检查空图")) {
            String broken = original.replace(field, "\u00a0\u202f");
            assertNotEquals(original, broken);
            Files.writeString(file, broken);
            var error = assertThrows(IOException.class, () -> MeetingDesk.report(book, "one", 1, HOME, profile));
            assertFalse(error.getMessage().contains("边数为有限集合基数"));
            assertThrows(IOException.class, () -> MeetingDesk.excerpt(book, "one", 1, HOME, profile));
            assertThrows(IOException.class, this::edit);
            assertEquals(broken, Files.readString(file));
        }
        Files.writeString(file, original);
        assertTrue(MeetingDesk.report(book, "one", 1, HOME, profile).contains("意见一致"));
    }

    @Test void closingWithoutAVisibleFollowUpCannotBypassTheLiveOpinionCheck() throws Exception {
        String form = edit().replace("操作=批注", "操作=归档");
        for (String empty : List.of("\u00a0", "\u202f\ufe0f")) {
            assertThrows(IOException.class, () -> save(form.replace("复核=", "复核=" + empty)));
        }
        save(form.replace("复核=", "复核=另查 n\u00a0≥ 0"));
        var report = MeetingDesk.report(book, "one", 1, HOME, profile);
        assertTrue(report.contains("另查 n\u00a0≥ 0"));
        assertFalse(report.contains("意见一致"));
    }
}
