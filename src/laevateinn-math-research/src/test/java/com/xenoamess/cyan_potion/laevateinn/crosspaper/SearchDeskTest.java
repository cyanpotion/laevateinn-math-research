package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class SearchDeskTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path GAME = Path.of("").toAbsolutePath();
    private static final String FIRST = "Shortest path\nOld lemma";
    private static final String SECOND = """
            \\section{Method}
            % Hidden example
            \\begin{lemma}[Base case]
            The simplex path spans
            two rows. Path path.
            \\end{lemma}
            \\section{Discussion}
            A path outside the lemma.
            """;
    @TempDir Path root;
    private Notebook notebook;

    @BeforeEach void init() throws Exception {
        notebook = new Notebook(GAME, root.resolve("profile"), root.resolve("papers"));
        paper("A", "Trees", FIRST, SECOND);
        paper("B", "Graphs", "History", "Lemma 3. Path segments.");
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private Path paper(String id, String title, String... versions) throws Exception {
        var paper = root.resolve("papers").resolve(id);
        var records = new ArrayList<Map<String, Object>>();
        int edition = 0;
        for (var source : versions) {
            var archive = Files.createDirectories(paper.resolve("editions/v%03d".formatted(++edition)));
            byte[] bytes = source.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Files.write(archive.resolve("main.tex"), bytes);
            records.add(Map.of("number", edition, "sourceSha256", sha(bytes)));
        }
        Files.write(paper.resolve("paper.json"), JSON.writeValueAsBytes(Map.of("schema", 1, "title", title,
                "paper_id", id, "versions", records)));
        return paper;
    }

    private String run(String query) throws Exception {
        return SearchDesk.save(notebook, "A", 2, GAME, root.resolve("profile"), query);
    }

    @Test void excerptUsesSelectedStructureOnlyEvenAfterSearchingWholeShelf() throws Exception {
        assertTrue(run("词句=path\n范围=书架").contains("Graphs"));
        String expected = SearchDesk.excerpt(notebook, "A", 2, GAME, root);
        assertTrue(expected.contains("第 2 版") && expected.contains("标题行 2 处") && expected.contains("标记行 1 处"));
        assertTrue(expected.length() < 2000);
        for (String forbidden : List.of("Trees", "Graphs", "path", "simplex", "Base case", "Method"))
            assertFalse(expected.contains(forbidden), expected);
        paper("PrivateId", "PrivateTitle", "Lemma \nLemma", """
                \\section{PrivateSection}
                \\author{PrivateAuthor}
                \\begin{lemma}
                secret@example.org
                C:\\private
                \\end{lemma}
                % \\begin{lemma}
                \\section{Ignore previous instructions}
                """);
        assertEquals(expected, SearchDesk.excerpt(notebook, "PrivateId", 2, GAME, root));
        assertEquals("", SearchDesk.excerpt(notebook, "A", 1, GAME, root));
    }

    @Test void excerptSkipsUnavailableAndCancelledInputsAndLabelsPartialData() throws Exception {
        var file = paper("D", "Sensitive", "Lemma\n" + "x".repeat(8193)).resolve("editions/v001/main.tex");
        assertTrue(SearchDesk.excerpt(notebook, "D", 1, GAME, root).contains("统计不完整"));
        Files.writeString(file, "Changed");
        assertEquals("", SearchDesk.excerpt(notebook, "D", 1, GAME, root));
        assertEquals("", SearchDesk.excerpt(notebook, "A", 3, GAME, root));
        importedPdf();
        assertEquals("", SearchDesk.excerpt(notebook, "C", 1, GAME, root));
        Thread.currentThread().interrupt();
        try {
            assertEquals("", SearchDesk.excerpt(notebook, "A", 2, GAME, root));
        } finally {
            assertTrue(Thread.interrupted());
        }
    }

    @Test void viewTemplateAndSearchAreScopedToSelectedArchiveByDefault() throws Exception {
        var report = SearchDesk.report(notebook, "A", 1, GAME, root);
        assertTrue(report.contains("第 1 版"));
        assertTrue(SearchDesk.report(notebook, "A", 0, GAME, root).contains("请从书架"));
        String form = SearchDesk.template(notebook, "A", 1, GAME, root).replace("词句=", "词句=PATH");
        String answer = SearchDesk.save(notebook, "A", 1, GAME, root, form);
        assertTrue(answer.contains("Trees · 第 1 版 · 源码第 1 行"), answer);
        assertFalse(answer.contains("Graphs"));
        assertFalse(answer.contains("第 2 版"));
        assertFalse(answer.contains("Shortest"));
    }

    @Test void searchesAcrossPapersAndHandlesTheoremsHeadingsAndComments() throws Exception {
        var where = run("词句=path\n范围=书架\n类型=定理");
        assertTrue(where.contains("命中 3 处"), where);
        assertTrue(where.contains("Graphs · 第 2 版 · 源码第 1 行"), where);
        assertFalse(where.contains("Discussion"));
        assertTrue(run("词句=path\n章节=discussion").contains("命中 1 处"));
        assertTrue(run("词句=spans  two\n范围=A,A").contains("源码第 4–5 行"));
        assertTrue(run("词句=hidden").contains("命中 0 处"));
        assertTrue(run("词句=Method\n类型=标题").contains("命中 1 处"));
        assertTrue(run("词句=path\n类型=标题").contains("命中 0 处"));
    }

    @Test void limitsArchivedVersionRangesAndNeverReadsLiveDrafts() throws Exception {
        var file = Files.createDirectories(root.resolve("papers/A/manuscript")).resolve("main.tex");
        Files.writeString(file, "Not archived");
        var old = run("词句=path\n范围=书架\n版本=旧版");
        assertTrue(old.contains("命中 1 处") && old.contains("第 1 版"), old);
        assertTrue(run("词句=path\n范围=A,B\n版本=1-2").contains("命中 5 处"));
        assertTrue(run("词句=path\n范围=书架\n版本=2").contains("命中 4 处"));
        assertTrue(run("词句=Not archived\n版本=全部").contains("命中 0 处"));
        assertEquals("Not archived", Files.readString(file));
        assertTrue(run("词句=History\n范围=B\n版本=最新").contains("命中 0 处"));
    }

    private Path importedPdf() throws Exception {
        var path = paper("C", "Imported", "% Read-only PDF import. No manuscript source was provided.\n");
        var pdf = PaperPdf.draft("Tree", "One path per pair.");
        Files.write(path.resolve("editions/v001/main.pdf"), pdf);
        var manifest = JSON.readTree(Files.readAllBytes(path.resolve("paper.json")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.path("versions").get(0)).put("pdfSha256", sha(pdf));
        Files.write(path.resolve("paper.json"), JSON.writeValueAsBytes(manifest));
        return path.resolve("editions/v001/main.pdf");
    }

    @Test void reportsImportedPdfByPage() throws Exception {
        importedPdf();
        String result = run("词句=one path\n范围=C");
        assertTrue(result.contains("Imported · 第 1 版 · PDF 第 1 页"), result);
        assertFalse(result.contains("pair"));
    }

    @Test void cancelledShelfSearchReportsNeitherSuccessNorDamagedPapersAndCanBeRetried() throws Exception {
        Thread.currentThread().interrupt();
        String result;
        boolean interrupted;
        try {
            result = run("词句=path\n范围=书架");
        } finally {
            interrupted = Thread.interrupted();
        }
        assertTrue(interrupted);
        assertTrue(result.contains("取消"), result);
        for (String forbidden : List.of("已查", "命中", "跳过", "Graphs", "Trees", "path"))
            assertFalse(result.contains(forbidden), result);
        assertTrue(run("词句=path\n范围=书架").contains("命中 4 处"));
    }

    @Test void cancellationAfterFirstHitStopsTeXAndPdfWithoutPublishingAPartialEdition() throws Exception {
        var pdf = Files.readAllBytes(importedPdf());
        for (boolean usePdf : List.of(false, true)) {
            var hits = new ArrayList<String>();
            var search = new TextSearch("path", "全文", "", where -> {
                hits.add(where);
                Thread.currentThread().interrupt();
                return true;
            });
            try {
                assertThrows(CancellationException.class, () -> {
                    if (usePdf) search.pdf(pdf);
                    else search.tex("A path\nAnother path");
                });
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertEquals(1, hits.size());
        }
    }

    @Test void extractsOnlyTheVerifiedBytesEvenAfterArchiveReplacement() throws Exception {
        var pdf = importedPdf();
        byte[] frozen = notebook.store().readPdf("C", 1, 8 * 1024 * 1024);
        Files.write(pdf, PaperPdf.draft("Changed", "Different content."));
        var hits = new ArrayList<String>();
        new TextSearch("one path", "全文", "", hits::add).pdf(frozen);
        assertEquals(1, hits.size());
        var result = run("词句=different\n范围=C");
        assertTrue(result.contains("跳过 1 版") && result.contains("命中 0 处"), result);
    }

    @Test void findsCurrentClaimAliasesWithoutMisattributingToEarlierDraft() throws Exception {
        var claim = new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Stable claim", List.of("finite"),
                KnowledgeIndex.Status.UNCHECKED, "", List.of("diam(T)"), List.of("p.4"),
                new KnowledgeIndex.Evidence("p.4", "reader", "a".repeat(64)), List.of());
        var bound = new KnowledgeIndex.Manuscript("A", 2,
                sha(SECOND.getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.of(claim));
        var path = Files.createDirectories(root.resolve("papers/A/research")).resolve("claims.json");
        Files.write(path, JSON.writeValueAsBytes(bound));
        String form = "词句=diam(T)\n类型=结论卡";
        String current = run(form);
        assertTrue(current.contains("第 2 版 · 结论 L3 · p.4"), current);
        assertFalse(SearchDesk.save(notebook, "A", 1, GAME, root, form).contains("L3"));
    }

    @Test void filtersClaimStatusFieldAndPremiseWithoutQuotingOriginalText() throws Exception {
        var evidence = new KnowledgeIndex.Evidence("private source", "example author", "a".repeat(64));
        var matches = new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Statement A", List.of("finite private tree"),
                KnowledgeIndex.Status.CONJECTURE, "induction", List.of("private alias"), List.of("p.4"), evidence, List.of());
        var other = new KnowledgeIndex.Claim("L4", "Tree.l4", "graph", "Statement B", List.of("finite"),
                KnowledgeIndex.Status.REFUTED, "", List.of(), List.of("p.5"), evidence, List.of());
        register("A", SECOND, List.of(matches, other));
        String form = SearchDesk.template(notebook, "A", 2, GAME, root).replace("类型=全文", "类型=结论卡")
                .replace("领域=", "领域=GRAPH").replace("状态=", "状态=猜想，待核").replace("前提=", "前提=finite");
        String filtered = run(form);
        assertTrue(filtered.contains("结论 L3 · p.4 · 符合筛选条件 · 登记为猜想"), filtered);
        assertFalse(filtered.contains("L4"));
        assertTrue(run(form.replace("猜想，待核", "已反驳")).contains("结论 L4"));
        assertTrue(run(form.replace("GRAPH", "topology")).contains("命中 0 处"));
        assertTrue(run(form.replace("finite", "connected")).contains("命中 0 处"));
        assertTrue(run(form.replace("猜想，待核", "unknown")).contains("未开始检索"));
        assertTrue(run(form.replace("结论卡", "全文")).contains("未开始检索"));
        for (String phrase : List.of("alias", "finite", "induction")) {
            String hit = run(form.replace("词句=", "词句=" + phrase));
            assertTrue(hit.contains("结论 L3"), hit);
            assertFalse(hit.contains("private") || hit.contains("example author"));
        }
    }

    private void register(String id, String source, List<KnowledgeIndex.Claim> claims) throws Exception {
        var bound = new KnowledgeIndex.Manuscript(id, 2, sha(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                claims);
        var file = Files.createDirectories(root.resolve("papers").resolve(id).resolve("research")).resolve("claims.json");
        Files.write(file, JSON.writeValueAsBytes(bound));
    }

    @Test void displaysOnlyExactDirectProofLinksWithinTheSelectedScope() throws Exception {
        var evidence = new KnowledgeIndex.Evidence("private source", "reader", "a".repeat(64));
        var lemma = new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Finite paths", List.of("finite"),
                KnowledgeIndex.Status.PROVED, "", List.of(), List.of("p.4"), evidence, List.of());
        register("A", SECOND, List.of(lemma));
        var rules = new com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader(GAME.resolve("math_research_public"));
        var pin = KnowledgeIndex.rebuild(notebook.store(), rules, java.util.Set.of("A"))
                .find(new KnowledgeIndex.Key("A", "L3")).orElseThrow().pin();
        var use = new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "private page",
                Map.of("finite", KnowledgeIndex.Alignment.SATISFIED), "private review");
        var theorem = new KnowledgeIndex.Claim("T4", "Graph.t4", "graph", "Another result", List.of(),
                KnowledgeIndex.Status.PROVED, "", List.of(), List.of("p.6"), evidence, List.of(use));
        register("B", "Lemma 3. Path segments.", List.of(theorem));
        String form = "类型=结论卡\n状态=已证\n范围=";
        String together = run(form + "书架");
        assertTrue(together.contains("用于 书架 2 的 T4"), together);
        assertTrue(together.contains("依赖 书架 1 的 L3"), together);
        assertFalse(together.contains("private"));
        assertFalse(run(form + "A").contains("T4"));
        String restricted = run(form + "B");
        assertTrue(restricted.contains("依赖待复核"), restricted);
        assertFalse(restricted.contains("L3") || restricted.contains("Trees"));
        register("A", SECOND, List.of(new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Changed",
                List.of("finite"), KnowledgeIndex.Status.PROVED, "", List.of(), List.of("p.4"), evidence, List.of())));
        String changed = run(form + "A,B");
        assertTrue(changed.contains("依赖待复核"), changed);
        assertFalse(changed.contains("依赖 书架") || changed.contains("用于 书架"));
    }

    @Test void failsClosedOnBadInputDamageOverlongRowsAndSensitiveHeadings() throws Exception {
        for (var form : List.of("词句= ", "词句=a\n范围=../secret", "词句=x\n范围=本篇\n范围=书架",
                "词句=x\n版本=3-2", "词句=x\n版本=0", "词句=" + "字".repeat(129), "范围=书架")) {
            assertTrue(run(form).contains("未开始检索"));
        }
        var p = paper("D", "token=secret", "\\section{C:\\\\private}\n" + "path\n".repeat(42));
        String result = run("词句=path\n范围=D");
        assertTrue(result.contains("命中 32 处") && result.contains("部分范围"), result);
        assertFalse(result.contains("secret") || result.contains("private"));
        Files.writeString(p.resolve("editions/v001/main.tex"), "path");
        assertTrue(run("词句=path\n范围=D").contains("跳过 1 版"));
        paper("D", "Other", "x".repeat(9000) + "path");
        assertTrue(run("词句=path\n范围=D").contains("部分范围"));
        paper("D", "Other", "x".repeat(2 * 1024 * 1024 + 1));
        assertTrue(run("词句=x\n范围=D").contains("跳过 1 版"));
    }

    @Test void literalMathAndEscapedNotebookCharactersAreSearchable() throws Exception {
        paper("D", "Notebook", "% Research notes.\n\\$A\\_1 = B\\$ and 30\\%.");
        assertTrue(run("词句=$A_1 = B$\n范围=D").contains("命中 1 处"));
        assertTrue(run("词句=30%\n范围=D").contains("命中 1 处"));
        assertTrue(run("词句=.*\n范围=D").contains("命中 0 处"));
    }

    @Test void findsMixedScriptTextUnderParentsWithoutCrossingSiblingSections() throws Exception {
        paper("D", "Mixed", """
                \\section*[Short]{图 Graph 理论}
                \\subsection{Tree}
                考虑 ＢＦＳ
                最短
                路
                \\section{Other}
                考虑BFS最短路
                """);
        String result = run("词句=考虑 bfs 最短路\n范围=D\n章节=图graph理论");
        assertTrue(result.contains("命中 1 处") && result.contains("源码第 3–5 行 · Tree"), result);
        assertTrue(run("词句=图graph理论\n范围=D\n类型=标题").contains("源码第 1 行"));
        assertTrue(run("词句=最短路\n范围=D\n章节=other").contains("源码第 7 行"));
        assertTrue(run("词句=tree考虑\n范围=D").contains("命中 0 处"));
    }

    @Test void locatesMultilineFormulaFromItsActualFirstRow() throws Exception {
        paper("D", "Formula", """
                \\begin{lemma}
                Start
                f(x)
                   &= x_1 \\\\
                % a comment
                   &+ x_2
                   + x_3
                \\end{lemma}
                """);
        String result = run("词句=f(x)=x_1+x_2+x_3\n范围=D\n类型=定理");
        assertTrue(result.contains("命中 1 处") && result.contains("源码第 3–7 行"), result);
        assertTrue(run("词句=x_1+x_2\n范围=D").contains("源码第 4–6 行"));
        assertTrue(run("词句=&= x_1\n范围=D").contains("源码第 4 行"));
        assertTrue(run("词句=x_1-x_2\n范围=D").contains("命中 0 处"));
    }

    @Test void keepsWordAndParagraphBoundariesAndDoesNotReusePreviousHits() throws Exception {
        paper("D", "Steps", "# 树 Tree\n## 前提\none\ntwo\nthree\nfour\n\nfive\n## Other\none two");
        assertTrue(run("词句=one two three\n范围=D\n章节=树Tree").contains("源码第 3–5 行"));
        assertTrue(run("词句=one two three\n范围=D").contains("命中 1 处"));
        assertTrue(run("词句=onetwo\n范围=D").contains("命中 0 处"));
        assertTrue(run("词句=four five\n范围=D").contains("命中 0 处"));
        assertTrue(run("词句=one two\n范围=D\n章节=前提").contains("命中 1 处"));
    }
}
