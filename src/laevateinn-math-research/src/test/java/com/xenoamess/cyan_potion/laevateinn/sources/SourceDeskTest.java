package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class SourceDeskTest {
    @TempDir Path home;
    private Path profile;
    private Path pdf;
    private Path paper;
    private Notebook book;

    @BeforeEach void setup() throws Exception {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = home.resolve("researches/paper-example");
        manuscript(1);
        pdf = home.resolve("private file Lævateinn 前作.pdf");
        createPdf(pdf, 3);
    }

    private void manuscript(int editions) throws Exception {
        StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= editions; i++) {
            var dir = Files.createDirectories(paper.resolve("editions/v00" + i));
            var source = Files.writeString(dir.resolve("main.tex"), "Local edition " + i);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source)));
            if (i != 1) rows.append(',');
            rows.append("""
                    {"number":%d,"created":"2026-12-01T12:30:00Z","sourceSha256":"%s","pdfSha256":null}
                    """.formatted(i, sha));
        }
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"example","title":"Local","versions":[%s]}
                """.formatted(rows));
    }

    private static void createPdf(Path path, int pages) throws IOException {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) doc.addPage(new PDPage());
            doc.save(path.toFile());
        }
    }

    private String form() throws IOException {
        return SourceDesk.template(book, "example", 1, home, profile)
                .replace("\n编号=\n", "\n编号=S1\n")
                .replace("\n题名=\n", "\n题名=Private title\n")
                .replace("\n来源=\n", "\n来源=Publisher 2026\n")
                .replace("\n版本=\n", "\n版本=v2\n")
                .replace("\n用途=\n", "\n用途=Lemma 1\n")
                .replace("\n页码=\n", "\n页码=2-3\n")
                .replace("\nPDF=\n", "\nPDF=\"" + pdf + "\"\n");
    }

    private String save(String form) throws IOException {
        return SourceDesk.save(book, "example", 1, home, profile, form);
    }

    private String report() throws IOException {
        return SourceDesk.report(book, "example", 1, home, profile);
    }

    private static String confirm(String warning) {
        assertTrue(warning.contains("确认码="), warning);
        return "\n" + warning.substring(warning.indexOf("确认码="));
    }

    @Test void onlyRegisteredPdfRecheckedWithNoPathOrMetadataOnReport() throws Exception {
        byte[] original = Files.readAllBytes(pdf);
        assertTrue(report().contains("还没有资料"));
        String entry = form();
        assertFalse(Files.exists(profile.resolve("sources")));
        assertTrue(save(entry).contains("已登记 S1"));
        assertTrue(save(entry).contains("未变化"));
        String result = report();
        assertTrue(result.contains("内容一致"));
        assertTrue(result.contains("第 2-3 页，共 3 页"));
        assertFalse(result.contains("Private title"));
        assertFalse(result.contains("private file"));
        assertFalse(result.contains("Publisher"));
        String local = SourceDesk.template(book, "example", 1, home, profile);
        assertTrue(local.contains("Private title · Publisher 2026 · v2 · Lemma 1"));
        assertFalse(local.contains(pdf.toString()));
        assertArrayEquals(original, Files.readAllBytes(pdf));
        assertFalse(Files.exists(paper.resolve("references")));
    }

    @Test void movedFileNeverRescannedAndRebindingNeedsTheExactMatchingConfirmation() throws Exception {
        save(form());
        Path moved = Files.move(pdf, home.resolve("moved.pdf"));
        assertTrue(report().contains("原位置不可读"));
        String rebind = "操作=登记\n编号=S1\nPDF=" + moved;
        String prompt = save(rebind);
        assertTrue(prompt.contains("位置已变"));
        assertTrue(prompt.contains("内容一致"));
        assertTrue(save(rebind + "\n版本=v3" + confirm(prompt)).contains("仍保留"));
        assertTrue(report().contains("原位置不可读"));
        assertTrue(save(rebind + confirm(prompt)).contains("已登记"));
        assertTrue(report().contains("内容一致"));
    }

    @Test void changedPdfDoesNotSilentlyResetItsPreviousDigest() throws Exception {
        save(form());
        createPdf(pdf, 4);
        assertTrue(report().contains("内容已变"));
        String update = "操作=登记\n编号=S1";
        String prompt = save(update);
        assertTrue(prompt.contains("PDF 内容已变"));
        createPdf(pdf, 5);
        assertTrue(save(update + confirm(prompt)).contains("仍保留"));
        assertTrue(report().contains("内容已变"));
        String next = save(update);
        assertTrue(save(update + confirm(next)).contains("已登记"));
        assertTrue(report().contains("共 5 页"));
    }

    @Test void invalidFormOrPdfCannotOverwriteOrLeakSensitivePath() throws Exception {
        String valid = form();
        save(valid);
        for (String invalid : new String[]{"0", "4", "3-2", "1-4", "5-6", "2.5"}) {
            assertThrows(IOException.class, () -> save(valid.replace("页码=2-3", "页码=" + invalid)));
        }
        assertThrows(IOException.class, () -> save(valid + "\nPDF=" + pdf));
        assertThrows(IOException.class, () -> save(valid.replace("S1", "../outside")));
        Path fake = Files.writeString(home.resolve("credential.pdf"), "not pdf bytes");
        for (String path : new String[]{fake.toString(), "relative.pdf", "\\\\invalid-server\\share\\a.pdf",
                "https://example.invalid/a.pdf", home.resolve("..").resolve("untrusted.pdf").toString()}) {
            var error = assertThrows(IOException.class, () -> save(valid.replace(pdf.toString(), path)));
            assertFalse(error.getMessage().contains(path));
            assertNull(error.getCause());
        }
        assertTrue(report().contains("内容一致"));
    }

    @Test void missingFileCanBeUnregisteredWithoutOpeningOrDeletingItsReplacement() throws Exception {
        save(form());
        Files.writeString(pdf, "replacement");
        String remove = "操作=移除\n编号=S1";
        var prompt = save(remove);
        assertTrue(save(remove + confirm(prompt)).contains("已移除"));
        assertEquals("replacement", Files.readString(pdf));
        assertTrue(report().contains("还没有资料"));
    }

    @Test void alteredRegistryCannotRedirectTheNextInspection() throws Exception {
        save(form());
        Path index;
        try (var files = Files.list(profile.resolve("sources"))) {
            index = files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        String json = Files.readString(index);
        assertTrue(json.contains("private file"));
        Files.writeString(index, json.replace("private file", "other file"));
        assertThrows(IOException.class, this::report);
        assertThrows(IOException.class, () -> save("操作=移除\n编号=S1"));
    }

    @Test void sourceIdentifiersCannotContainSignedLinksOrLocalPaths() throws Exception {
        String entry = form();
        for (String invalid : new String[]{pdf.toString(), "https://example.invalid/p?token=example"}) {
            var error = assertThrows(IOException.class, () -> save(entry.replace("Publisher 2026", invalid)));
            assertFalse(error.getMessage().contains(invalid));
        }
        assertTrue(report().contains("还没有资料"));
    }

    @Test void versionProfileAndArchiveIntegrityAreChecked() throws Exception {
        save(form());
        manuscript(2);
        assertTrue(report().contains("S1"));
        assertTrue(SourceDesk.report(book, "example", 2, home, profile).contains("还没有资料"));
        assertTrue(SourceDesk.report(book, "example", 1, home, home.resolve("another")).contains("还没有资料"));
        assertThrows(IOException.class, () -> save("操作=移除\n编号=S1"));
        assertThrows(IOException.class, () -> SourceDesk.report(book, "example", 0, home, profile));
        Files.writeString(paper.resolve("editions/v001/main.tex"), "changed");
        var error = assertThrows(IOException.class, this::report);
        assertFalse(error.getMessage().contains(home.toString()));
    }
}
