package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.texdesk.TexDesk;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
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

    @Test void reportsIdentifyTheEscapedArchiveEvenWhenAnotherTexCopyExists() throws IOException {
        Path profile = temp.resolve("profile");
        var notebook = new Notebook(temp, profile);
        var card = notebook.topics().add("Trees", "How many leaves?");
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, "Trees", "See \\cite{PRIVATE} and \\ref{PRIVATE}.");
        String manual = "\\documentclass{article}\n\\begin{document}\n"
                + "See \\cite{OTHER} and \\ref{OTHER}.\n\\end{document}\n";
        String marker = TexDesk.template(notebook, id, 1, temp, profile).lines().findFirst().orElseThrow();
        assertTrue(TexDesk.save(notebook, id, 1, temp, profile, marker + "\n" + manual).contains("本地 Git"));
        String archive = notebook.store().readVersion(id, 1);
        for (String report : List.of(StudioChecks.preflight(archive), StudioChecks.citations(archive))) {
            assertTrue(report.contains("笔记导出"));
            assertTrue(report.contains("纯文本"));
            assertTrue(report.contains("未读取 PDF"));
            assertTrue(report.contains("另存的手写源码"));
            assertFalse(report.contains("PRIVATE"));
            assertFalse(report.contains("OTHER"));
        }
        assertTrue(StudioChecks.citations(archive).contains("文字引用仍需人工核对"));
        assertTrue(StudioChecks.citations(manual).contains("正文引文键出现 1 次"));
        assertTrue(StudioChecks.preflight(manual).contains("第 3 行"));
        assertFalse(StudioChecks.preflight(manual).contains("笔记导出"));
    }

    @Test void importedPdfMarkerCannotGenerateSourceFindingsOrCitationCounts() throws IOException {
        var notebook = new Notebook(temp, temp.resolve("profile"));
        Path pdf = Files.write(temp.resolve("sample.pdf"), PaperPdf.draft("Example", "A printed reference."));
        String source = notebook.store().readVersion(notebook.importPdf(pdf).id(), 1);
        for (String report : List.of(StudioChecks.preflight(source), StudioChecks.citations(source))) {
            assertTrue(report.contains("缺少原稿源码"));
            assertTrue(report.contains("未解析 PDF 正文"));
            assertFalse(report.contains("第 1 行"));
            assertFalse(report.contains("正文引文键出现"));
        }
        assertTrue(StudioChecks.citations(source + "\\cite{example}").contains("正文引文键出现 1 次"));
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
        assertTrue(report.contains("标签与交叉引用  ·  1 处"));
        assertTrue(report.contains("分章、插图或路径  ·  1 处"));
        assertTrue(report.contains("外部操作风险  ·  1 处"));
        assertFalse(report.contains("SECRET"));
    }

    @Test void preflightReportsAllTwoHundredAndFiftyErrorsWithoutALimitWarning() {
        String report = StudioChecks.preflight("\\documentclass{article}\n\\begin{document}\n"
                + "} % ignored\n".repeat(250) + "\\end{document}");
        assertFalse(report.contains("本次预检未完成"));
        assertTrue(report.contains("正文结构与公式  ·  250 处"));
        for (int line = 3; line <= 252; line++) {
            assertTrue(report.contains("第 " + line + " 行  缺少配对的左花括号。"));
        }
    }

    @Test void truncatedPreflightWarnsBeforeShowingAnyPerLineFindings() {
        String report = StudioChecks.preflight("}\n" + "{".repeat(2_000));
        assertTrue(report.contains("本次预检未完成"));
        assertTrue(report.contains("第 2 行") && report.contains("嵌套过深"));
        assertTrue(report.contains("正文结构与公式  ·  1 处"));
        assertTrue(report.indexOf("本次预检未完成") < report.indexOf("第 1 行"));
    }

    @Test void mixedManuscriptDistinguishesLexicalHitsFromGeneratedReferencesAndExternalSources() {
        String source = """
                \\documentclass{article}
                \\newcommand{\\PRIVATEunused}{\\cite{PRIVATEstatic}}
                \\begin{document}
                See \\cite{\\PRIVATEkey} and \\cite{PRIVATEknown}.
                \\input{PRIVATEchapter}
                \\addbibresource{PRIVATE.bib}
                \\bibitem{PRIVATEknown} Personal reference
                \\bibitem{PRIVATEkey} Personal reference
                \\end{document}
                \\cite{PRIVATEafter}
                """;
        String citations = StudioChecks.citations(source);
        assertTrue(citations.contains("正文引文键出现 2 次"), citations);
        assertTrue(citations.contains("唯一对应 1 处，定义重名 0 处，未找到定义 1 处"));
        assertTrue(citations.contains("动态或嵌套引用键"));
        assertTrue(citations.contains("漏计") && citations.contains("多计"));
        assertTrue(citations.contains("未展开宏"));
        assertTrue(citations.contains("不能证明文献支持"));
        assertTrue(citations.contains("主稿中未匹配正文引文键的条目  ·  1 处"));
        assertFalse(citations.contains("正文未引用的条目"));
        assertTrue(citations.indexOf("不完整") < citations.indexOf("正文引文键出现"));
        assertFalse(citations.contains("第 10 行"));
        String preflight = StudioChecks.preflight(source);
        assertTrue(preflight.contains("第 10 行"));
        assertTrue(preflight.contains("未加载分章、插图或外部书目"));
        assertTrue(preflight.contains("请核对完整工程"));
        for (String report : List.of(citations, preflight)) {
            assertFalse(report.contains("PRIVATE"));
            assertFalse(report.contains("Personal reference"));
            assertFalse(report.contains("通过"));
        }
    }

    @Test void fullyMatchedKeysAndAGlobalBibliographyRequestStillNeedIndependentReview() {
        String report = StudioChecks.citations("\\cite{ref}\\nocite{*}\\bibitem{ref} A");
        assertTrue(report.contains("唯一对应 1 处"));
        assertTrue(report.contains("单独列入书目的请求 1 次"));
        assertTrue(report.contains("全部书目"));
        assertTrue(report.contains("不能证明文献支持"));
        assertTrue(report.contains("不能替代独立盲核"));
        assertFalse(report.contains("部分语法或文件引用未解析"));
    }

    @Test void desktopPairsRepeatedCitationsWithInlineDefinitionsWithoutShowingKeys() throws Exception {
        Path profile = temp.resolve("profile");
        var notebook = new Notebook(temp, profile);
        String id = notebook.start(notebook.topics().add("Trees", "Count the leaves.").id(), "stable").id();
        String source = """
                \\cite{PRIVATE,PRIVATE}
                \\cite{double,private}
                \\nocite{other}
                \\bibitem{PRIVATE} Confidential
                \\bibitem{double} First
                \\bibitem{double} Second
                """;
        notebook.store().saveDraft(id, source, PaperPdf.draft("Trees", "A synthetic draft."));
        try (var s = new ResearchSession(temp, profile, false)) {
            for (String button : List.of("library", "book_0", "paper_tools", "citations")) {
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean(), button);
            }
            long start = System.nanoTime();
            while (!s.progress.isEmpty() && System.nanoTime() - start < Duration.ofSeconds(10).toNanos()) {
                s.tick();
                Thread.sleep(5);
            }
            assertEquals(ResearchSession.Screen.REPORT, s.screen, s.message);
            assertTrue(s.report.contains("正文引文键共 3 种"));
            assertTrue(s.report.contains("唯一对应 2 处，定义重名 1 处，未找到定义 1 处"));
            assertTrue(s.report.contains("第 1 行第 7 列 → 第 4 行第 10 列"));
            assertTrue(s.report.contains("第 1 行第 15 列 → 第 4 行第 10 列"));
            assertTrue(s.report.contains("同键 2 条，首处在第 5 行"));
            assertTrue(s.report.contains("单列书目请求  第 3 行"));
            assertFalse(s.report.contains("PRIVATE"));
            assertFalse(s.report.contains("Confidential"));
            assertEquals(source, notebook.store().readVersion(id, 1));
        }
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
        assertTrue(report.contains("主稿中未匹配正文引文键的条目  ·  1 处"));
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
        assertFalse(text.contains("Python"));
        assertTrue(text.contains("未运行程序"));
        assertTrue(text.contains("未进行本机形式化检查"));
        assertTrue(text.contains("受限证明草案可用可信工具链原生检查"));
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
