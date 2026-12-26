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
}
