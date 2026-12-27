package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioChecksRecoveryTest {
    private static final String SOURCE = "PRIVATE source";
    private static final String PDF = "%PDF-1.7\nPRIVATE preview";
    private static final String BUILD = "{\"edition\":1}";
    @TempDir Path temp;

    private static String digest(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
    }

    // A partial backup has only the archived source and the working PDF, with no build record.
    private static void partialBackup(Path paper) throws Exception {
        Path archived = Files.createDirectories(paper.resolve("editions/v001"));
        Path working = Files.createDirectory(paper.resolve("manuscript"));
        Files.writeString(archived.resolve("main.tex"), SOURCE);
        Files.writeString(working.resolve("main.pdf"), PDF);
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"PRIVATE title","versions":[
                  {"number":1,"created":"2026-01-01T00:00:00Z","sourceSha256":"%s",
                   "pdfSha256":"%s","buildSha256":"%s"}]}
                """.formatted(paper.getFileName(), digest(SOURCE), digest(PDF), digest(BUILD)));
    }

    @Test void swappedSurvivingFilesGiveDifferentAdviceAfterMovingAndReopeningTheShelf() throws Exception {
        Path shelf = temp.resolve("迁移前 PRIVATE");
        Path paper = shelf.resolve("PRIVATE-paper");
        partialBackup(paper);
        String before = StudioChecks.library(shelf);

        Path restored = Files.move(shelf, temp.resolve("新书架 æ PRIVATE"));
        Path copy = restored.resolve(paper.getFileName());
        Path archived = copy.resolve("editions/v001");
        Path working = copy.resolve("manuscript");
        assertEquals(before, StudioChecks.library(restored));
        Files.move(archived.resolve("main.tex"), working.resolve("main.tex"));
        Files.move(working.resolve("main.pdf"), archived.resolve("main.pdf"));
        String after = StudioChecks.library(restored);
        assertNotEquals(before, after, after);
        assertTrue(before.contains("源码  ·  最新存档与登记摘要相符"), before);
        assertTrue(before.contains("PDF  ·  工作文件与最新登记摘要相符"), before);
        assertTrue(after.contains("PDF  ·  最新存档与登记摘要相符"), after);
        assertTrue(after.contains("源码  ·  工作文件与最新登记摘要相符"), after);
        assertTrue(after.contains("PDF  ·  工作稿缺失"), after);
        assertFalse(after.contains("PRIVATE"));
        assertTrue(Files.notExists(archived.resolve("main.tex")));
        assertTrue(Files.notExists(working.resolve("main.pdf")));

        Files.copy(working.resolve("main.tex"), archived.resolve("main.tex"));
        Files.copy(archived.resolve("main.pdf"), working.resolve("main.pdf"));
        Files.writeString(archived.resolve("build.json"), BUILD);
        String repaired = StudioChecks.library(restored);
        assertTrue(repaired.contains("摘要相符的存档 1 版"), repaired);
        assertFalse(repaired.contains("恢复比对"));
        assertFalse(repaired.contains("缺损存档"));
        Files.writeString(archived.resolve("build.json"), "PRIVATE change");
        String changed = StudioChecks.library(restored);
        assertTrue(changed.contains("构建记录  ·  存档内容与登记摘要不符"), changed);
        assertFalse(changed.contains("PRIVATE"));
    }

    @Test void missingSourcePdfAndBuildFilesAreCountedByKindWithoutPaths() throws Exception {
        Path shelf = temp.resolve("PRIVATE");
        partialBackup(shelf.resolve("PRIVATE-A"));
        partialBackup(shelf.resolve("PRIVATE-B"));
        String report = StudioChecks.library(shelf);
        assertTrue(report.contains("2 处  ·  PDF  ·  存档文件缺失"), report);
        assertTrue(report.contains("2 处  ·  构建记录  ·  存档文件缺失"), report);
        assertTrue(report.contains("2 处  ·  源码  ·  工作稿缺失"), report);
        assertFalse(report.contains("PRIVATE"));
        assertFalse(report.contains("v001"));
        assertFalse(report.contains("main."));
    }
}
