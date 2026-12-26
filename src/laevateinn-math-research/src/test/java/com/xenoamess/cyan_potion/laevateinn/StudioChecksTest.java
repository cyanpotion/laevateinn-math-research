package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StudioChecksTest {
    @TempDir Path temp;

    @Test void missingContentDoesNotBecomeAValidationResult() {
        assertTrue(StudioChecks.preflight("").contains("尚无"));
        assertTrue(StudioChecks.citations(null).contains("缺少"));
        assertTrue(StudioChecks.citations("bad\0text").contains("未完成"));
        assertTrue(StudioChecks.library(null).contains("尚未选择"));
        assertFalse(StudioChecks.preflight("\\documentclass{article}\\begin{document}\\end{document}").contains("通过"));
    }

    @Test void preflightShowsLocationsWithoutPrintingManuscriptOrRejectedPaths() {
        String report = StudioChecks.preflight("""
                \\documentclass{article}
                \\begin{document}
                \\input{../SECRET}
                \\ref{SECRET}
                \\write18{SECRET}
                \\end{document}
                """);
        assertTrue(report.contains("第 3 行"));
        assertTrue(report.contains("第 4 行"));
        assertTrue(report.contains("第 5 行"));
        assertTrue(report.contains("未展开宏"));
        assertFalse(report.contains("SECRET"));
    }

    @Test void citationInventorySeparatesRequestsAndPreservesMaterialGaps() {
        String report = StudioChecks.citations("""
                \\cite{first,first,SECRET/path}
                \\nocite{other}
                \\bibitem{first} Confidential
                \\bibitem{first} More
                \\bibitem{other} Item
                \\bibliography{SECRET}
                """);
        assertTrue(report.contains("正文引文键出现 3 次"));
        assertTrue(report.contains("请求 1 次"));
        assertTrue(report.contains("文内书目条目 3 条"));
        assertTrue(report.contains("未找到定义的键  ·  1 处"));
        assertTrue(report.contains("键重复的条目  ·  2 处"));
        assertTrue(report.contains("正文未引用的条目  ·  1 处"));
        assertTrue(report.contains("第 6 行"));
        assertTrue(report.contains("不完整"));
        assertTrue(report.contains("未读取外部 .bib"));
        assertFalse(report.contains("SECRET"));
        assertFalse(report.contains("Confidential"));
        assertFalse(report.contains("通过"));
    }

    @Test void diagnosticListsAreBoundedWithoutLosingTheCount() {
        String report = StudioChecks.citations("\\cite{missing}\n".repeat(100));
        assertTrue(report.contains("100 处"));
        assertTrue(report.contains("第 12 行"));
        assertFalse(report.contains("第 13 行"));
        assertTrue(report.contains("仅列前"));
    }

    @Test void toolsShowMetadataOnlyAndNeverShareCandidatePaths() {
        String text = StudioChecks.tools(temp);
        for (Tool tool : Tool.values()) assertTrue(text.contains(tool.label()));
        assertTrue(text.contains("未运行程序"));
        assertTrue(text.contains("未进行本机形式化检查"));
        assertFalse(text.contains("/"));
        assertFalse(text.contains("\\"));
        assertFalse(text.contains("通过"));
    }

    @Test void libraryGroupsFindingsWithoutLeakingDirectoryNamesOrChangingContent() throws IOException {
        Path collection = temp.resolve("PRIVATE-collection");
        String missing = StudioChecks.library(collection);
        assertTrue(missing.contains("集合不可访问"));
        assertFalse(missing.contains("PRIVATE"));
        assertFalse(Files.exists(collection));
        Files.createDirectory(collection);
        assertTrue(StudioChecks.library(collection).contains("尚无已核实"));
        Files.createDirectory(collection.resolve(".creating-PRIVATE1"));
        Files.createDirectory(collection.resolve(".creating-PRIVATE2"));
        Path manuscript = Files.createDirectory(collection.resolve("paper-PRIVATE")).resolve("paper.json");
        Files.writeString(manuscript, "invalid PRIVATE metadata");
        String report = StudioChecks.library(collection);
        assertTrue(report.contains("2 处  ·  开题临时目录"));
        assertTrue(report.contains("未执行命令"));
        assertFalse(report.contains("PRIVATE"));
        assertFalse(report.contains("通过"));
        assertEquals("invalid PRIVATE metadata", Files.readString(manuscript));
    }
}
