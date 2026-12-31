package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    @Test void excerptCountsLongRowsAndSkipsUnavailableOrCancelledInputs() throws Exception {
        var file = paper("D", "Sensitive", "Lemma\nLemma " + "x".repeat(8193)).resolve("editions/v001/main.tex");
        assertTrue(SearchDesk.excerpt(notebook, "D", 1, GAME, root).contains("起始标记行 2 处"));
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

    @Test void excludingCurrentPaperSkipsEverySelfEdition() throws Exception {
        paper("A", "Trees", java.util.Collections.nCopies(61, "path").toArray(String[]::new));
        String form = SearchDesk.template(notebook, "A", 61, GAME, root);
        assertTrue(form.contains("其他论文"));
        String others = SearchDesk.save(notebook, "A", 61, GAME, root, form.replace("范围=本篇", "范围=其他论文")
                .replace("版本=所选", "版本=全部").replace("词句=", "词句=path"));
        assertTrue(others.contains("已查 2 版，命中 1 处") && others.contains("Graphs"), others);
        assertFalse(others.contains("Trees") || others.contains("部分范围"), others);
        assertTrue(run("词句=path\n范围=书架").contains("Trees"));
    }

    @Test void longUnicodeHeadingsAndRowsRemainSearchableThroughTheLastSymbol() throws Exception {
        String operator = "𝑥";
        String heading = operator.repeat(2049);
        paper("D", "Terms", "\\section{" + heading + "}\n" + operator.repeat(8191) + "β");
        String query = "词句=𝑥β\n范围=D\n章节=" + heading;
        String result = run(query);
        assertTrue(result.contains("源码第 2 行") && !result.contains("部分范围"), result);
        assertTrue(run(query + operator).contains("命中 0 处"));
        paper("D", "Terms", "\\section{" + heading + "}\n" + operator.repeat(8192) + "β");
        String over = run(query);
        assertTrue(over.contains("源码第 2 行") && !over.contains("部分范围"), over);
    }

    @Test void handlesAlignmentBeforeUnicodeRelationsAndKeepsLiteralOperatorDistinct() throws Exception {
        paper("D", "Relations", """
                𝑥
                &≠ 𝑦 \\\\
                &∈ S
                """);
        String result = run("词句=𝑥≠𝑦∈S\n范围=D");
        assertTrue(result.contains("源码第 1–3 行"), result);
        assertTrue(run("词句=𝑥=𝑦∈S\n范围=D").contains("命中 0 处"));
        assertTrue(run("词句=&≠ 𝑦\n范围=D").contains("源码第 2 行"));
    }

    @Test void everyOccurrenceHasAnExactLinkBeyondTheFirstThirtyTwoRows() throws Exception {
        paper("D", "Terms", "path\n".repeat(32) + "unrelated");
        String result = run("词句=path\n范围=D");
        assertTrue(result.contains("命中 32 处") && !result.contains("部分范围"), result);
        paper("D", "Terms", "path\n".repeat(33));
        String over = run("词句=path\n范围=D");
        assertTrue(over.contains("命中 33 处") && !over.contains("部分范围"), over);
        assertTrue(over.contains("源码第 33 行"), over);
        var shelf = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=path\n范围=D");
        assertEquals(33, shelf.labels().size());
        assertTrue(shelf.labels().getLast().startsWith("〔33〕"));
        assertTrue(shelf.read(32).endsWith("33　path"));
    }

    @Test void reachesTheOldestEditionBeyondSixtyVersionsAndTwentyFourMiB() throws Exception {
        var versions = new String[61];
        java.util.Arrays.fill(versions, "%" + "x".repeat(420_000));
        versions[0] = "Lemma " + "x".repeat(2 * 1024 * 1024) + "\nLast marker";
        paper("D", "Large", versions);
        var shelf = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=Last marker\n范围=D\n版本=全部");
        assertTrue(shelf.report().contains("已查 61 版，命中 1 处"), shelf.report());
        assertTrue(shelf.labels().getFirst().contains("第 1 版 · 源码第 2 行"));
        assertTrue(shelf.read(0).endsWith("2　Last marker"));
        assertTrue(SearchDesk.report(notebook, "D", 1, GAME, root).contains("稿源共 2 行"));
        assertTrue(SearchDesk.excerpt(notebook, "D", 1, GAME, root).contains("起始标记行 1 处"));
    }

    @Test void longOverlappingPhraseKeepsItsExactStartAfterManyShortRows() throws Exception {
        paper("D", "Formula", "x+\n".repeat(4096) + "y");
        String result = run("词句=" + "x+".repeat(2048) + "y\n范围=D");
        assertTrue(result.contains("命中 1 处") && result.contains("源码第 2049–4097 行"), result);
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
        return importedPdf(PaperPdf.draft("Tree", "One path per pair."));
    }

    private Path importedPdf(byte[] pdf) throws Exception {
        var path = paper("C", "Imported", "% Read-only PDF import. No manuscript source was provided.\n");
        Files.write(path.resolve("editions/v001/main.pdf"), pdf);
        var manifest = JSON.readTree(Files.readAllBytes(path.resolve("paper.json")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.path("versions").get(0)).put("pdfSha256", sha(pdf));
        Files.write(path.resolve("paper.json"), JSON.writeValueAsBytes(manifest));
        return path.resolve("editions/v001/main.pdf");
    }

    private static byte[] pdfPages(String... pages) throws IOException {
        try (var doc = new PDDocument()) {
            doc.getDocumentInformation().setTitle("Path segments");
            for (String line : pages) {
                var page = new PDPage();
                doc.addPage(page);
                if (line == null) continue; // A blank page without a content stream.
                try (var out = new PDPageContentStream(doc, page)) {
                    if (line.isEmpty()) {
                        var scan = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
                        out.drawImage(LosslessFactory.createFromImage(doc, scan), 10, 10);
                        continue;
                    }
                    out.beginText();
                    out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                    out.newLineAtOffset(45, 750);
                    out.showText(line);
                    out.endText();
                }
            }
            var bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            return bytes.toByteArray();
        }
    }

    @Test void matchingMetadataOnAnImageOnlyPdfCannotSupplyASecondSource() throws Exception {
        var scan = pdfPages("");
        var archived = importedPdf(scan);
        var view = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=path segments\n范围=B,C");
        assertTrue(view.report().contains("已查 1 版，命中 1 处") && view.report().contains("跳过 1 版"), view.report());
        assertTrue(view.read(0).contains("Lemma 3. Path segments."));
        assertFalse(view.multiplePapers());
        assertTrue(view.otherPapers(0).isEmpty());
        assertEquals("", SearchDesk.excerpt(notebook, "C", 1, GAME, root));
        assertFalse(Files.exists(root.resolve("papers/C/research/claims.json")));
        assertArrayEquals(scan, Files.readAllBytes(archived));
    }

    @Test void onlyPagesWithoutTextCausePartialCoverageAndPageNumbersArePreserved() throws Exception {
        for (String first : new String[]{null, "", "x".repeat(8193)}) {
            importedPdf(pdfPages(first, "Path segments in the text layer."));
            var papers = List.of(notebook.store().open("B"), notebook.store().open("C"));
            var view = SearchDesk.shelfResults(notebook, papers, "词句=path segments\n范围=书架");
            assertTrue(view.report().contains("已查 2 版，命中 2 处"), view.report());
            assertEquals(first == null || first.isEmpty(), view.report().contains("部分范围"), view.report());
            assertTrue(view.multiplePapers());
            assertEquals(List.of(1), view.otherPapers(0));
            assertTrue(view.labels().get(1).contains("PDF 第 2 页 第 1 行"), view.report());
            assertTrue(view.read(1).contains("Path segments in the text layer."));
            assertTrue(view.read(0).contains("Lemma 3. Path segments."));
        }
    }

    @Test void scansDensePagesAndReopensTheLastRowOfALongLargeBook() throws Exception {
        var pages = new String[301];
        java.util.Arrays.fill(pages, "x".repeat(1700));
        pages[0] = "x".repeat(50_000) + "needle";
        pages[300] = "last needle";
        byte[] pdf;
        try (var doc = org.apache.pdfbox.Loader.loadPDF(pdfPages(pages))) {
            var payload = doc.getDocument().createCOSStream();
            try (var out = payload.createOutputStream()) {
                out.write(new byte[8 * 1024 * 1024]);
            }
            doc.getDocumentCatalog().getCOSObject().setItem(org.apache.pdfbox.cos.COSName.getPDFName("Payload"), payload);
            var bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            pdf = bytes.toByteArray();
        }
        assertTrue(pdf.length > 8 * 1024 * 1024);
        importedPdf(pdf);
        var shelf = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=needle\n范围=C");
        assertTrue(shelf.report().contains("已查 1 版，命中 2 处"), shelf.report());
        assertFalse(shelf.report().contains("部分范围"));
        assertTrue(shelf.labels().getFirst().contains("PDF 第 1 页 第 1 行"));
        assertTrue(shelf.read(0).endsWith("1　" + pages[0]));
        assertTrue(shelf.labels().getLast().contains("PDF 第 301 页 第 1 行"));
        assertTrue(shelf.read(1).endsWith("1　last needle"));
        assertEquals(List.of("last needle"), TextSearch.readRows(pdf, 301, 1, 1));
        assertThrows(IOException.class, () -> TextSearch.readRows(pdf, 302, 1, 1));
        assertThrows(IOException.class, () -> TextSearch.readRows(pdf, 301, 1, 2));
        assertThrows(IOException.class, () -> TextSearch.readRows(pdf, 301, 0, 1));
    }

    @Test void reportsImportedPdfByPage() throws Exception {
        var pdf = importedPdf();
        String result = run("词句=one path\n范围=C");
        assertTrue(result.contains("Imported · 第 1 版 · PDF 第 1 页"), result);
        assertFalse(result.contains("pair"));
        var view = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=one path\n范围=C");
        assertEquals(1, view.labels().size());
        assertFalse(view.report().contains("pair"));
        assertTrue(view.read(0).contains("One path per pair."));
        assertThrows(java.io.IOException.class, () -> view.read(1));
        Files.write(pdf, PaperPdf.draft("Tree", "A different manuscript."));
        assertThrows(java.io.IOException.class, () -> view.read(0));
    }

    @Test void sameEditionReplacementCannotRedirectAnOldLinkToNewContent() throws Exception {
        var view = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=spans two\n范围=A");
        assertEquals(1, view.labels().size());
        var text = view.read(0);
        assertTrue(text.contains("4　The simplex path spans\n5　two rows. Path path."), text);
        assertFalse(text.contains("outside the lemma"));
        paper("A", "Trees", FIRST, SECOND.replace("simplex", "altered"));
        assertThrows(java.io.IOException.class, () -> view.read(0));
    }

    @Test void sourceKeepsEverySupplementarySymbolAndTheLastMatchedLine() throws Exception {
        String note = "% " + "𝑥".repeat(7_000) + "\n";
        paper("C", "Symbols", "First\n" + note.repeat(2) + "last");
        var view = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=first last\n范围=C");
        String complete = view.read(0);
        assertTrue(complete.endsWith("4　last"));
        paper("C", "Symbols", "First\n" + note.repeat(4) + "last");
        view = SearchDesk.shelfResults(notebook, notebook.store().list(), "词句=first last\n范围=C");
        String full = view.read(0);
        assertEquals(28_000, full.codePoints().filter(c -> c == "𝑥".codePointAt(0)).count());
        assertTrue(full.endsWith("6　last"));
        assertFalse(full.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE));
        assertFalse(view.report().contains("𝑥"));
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

    @Test void claimSearchRequiresCurrentApprovalsButTextSearchDoesNotReadRules() throws Exception {
        Path home = Files.createDirectory(root.resolve("local-game"));
        Path profile = root.resolve("profile");
        Path bundled = Files.createDirectory(home.resolve("math_research_public"));
        Path local = Files.createDirectory(root.resolve("private-library"));
        String protocol = "docs/research/ITERATION_PROTOCOL.md";
        String storage = "docs/research/Research_Storage.md";
        for (Path folder : List.of(bundled, local)) {
            Files.createDirectories(folder.resolve("docs/research"));
            Files.writeString(folder.resolve("rules.json"), """
                    {"name":"math_research_public","format":1,"common":[],"steps":{"1":["%s","%s"]}}
                    """.formatted(protocol, storage));
            Files.writeString(folder.resolve(protocol), "Local notes\nCompare the prior proof");
            Files.writeString(folder.resolve(storage), "Local notes\nCheck the saved evidence");
        }
        notebook = new Notebook(home, profile, root.resolve("papers"));
        register("A", SECOND, List.of(new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Stable claim",
                List.of("finite"), KnowledgeIndex.Status.UNCHECKED, "", List.of("diam(T)"), List.of("p.4"),
                new KnowledgeIndex.Evidence("p.4", "reader", "a".repeat(64)), List.of())));
        String query = "词句=diam(T)\n类型=结论卡";
        String hit = "结论 L3 · p.4";
        assertTrue(SearchDesk.save(notebook, "A", 2, home, profile, query).contains(hit));
        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(local);
        choice.approve(choice.preview(protocol, "2"));
        String missing = SearchDesk.save(notebook, "A", 2, home, profile, query);
        assertTrue(missing.contains("摘录核准") && !missing.contains(hit), missing);
        assertTrue(SearchDesk.save(notebook, "A", 2, home, profile, "词句=simplex").contains("源码第"));
        choice.approve(choice.preview(storage, "2"));
        String current = SearchDesk.save(notebook, "A", 2, home, profile, query);
        assertTrue(current.contains(hit), current);
        Files.writeString(local.resolve(storage), "Changed notes\nCheck the saved evidence");
        String sameExcerpt = SearchDesk.save(notebook, "A", 2, home, profile, query);
        assertTrue(sameExcerpt.contains(hit) && !sameExcerpt.contains("摘录核准"), sameExcerpt);
        Files.writeString(local.resolve(storage), "Changed notes\nRecheck the saved evidence");
        String changed = SearchDesk.save(notebook, "A", 2, home, profile, query);
        assertTrue(changed.contains("摘录核准") && !changed.contains(hit), changed);
        String text = SearchDesk.save(notebook, "A", 2, home, profile, "词句=simplex");
        assertTrue(text.contains("源码第"), text);
        String output = missing + current + sameExcerpt + changed + text
                + SearchDesk.excerpt(notebook, "A", 2, home, profile);
        for (String hidden : List.of("private-library", "Local notes", "Changed notes",
                "Compare the prior proof", "Check the saved evidence", "Recheck the saved evidence", protocol, storage))
            assertFalse(output.contains(hidden), output);
        choice.useBundled();
        assertTrue(SearchDesk.save(notebook, "A", 2, home, profile, query).contains(hit));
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

    @Test void displayLabelsCannotMergeDifferentClaimKeysOrTheirProofLinks() throws Exception {
        String prefix = "a".repeat(26);
        var evidence = new KnowledgeIndex.Evidence("private", "reader", "a".repeat(64));
        var lemmas = List.of(prefix + "x", prefix + "y").stream().map(id ->
                new KnowledgeIndex.Claim(id, "", "graph", "Finite paths", List.of(), KnowledgeIndex.Status.PROVED,
                        "", List.of(), List.of("p.4"), evidence, List.of())).toList();
        register("A", SECOND, lemmas);
        String form = "类型=结论卡\n状态=已证";
        String local = run(form);
        assertTrue(local.contains("命中 2 处"), local);
        assertEquals(2, local.lines().filter(line -> line.contains("结论 " + prefix + "…")).distinct().count());

        var rules = new com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader(GAME.resolve("math_research_public"));
        var index = KnowledgeIndex.rebuild(notebook.store(), rules, java.util.Set.of("A"));
        var uses = new ArrayList<KnowledgeIndex.Use>();
        for (var lemma : lemmas) {
            var pin = index.find(new KnowledgeIndex.Key("A", lemma.id())).orElseThrow().pin();
            uses.add(new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "p.5", Map.of(), "private"));
            uses.add(new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "p.6", Map.of(), "private"));
        }
        var theorems = List.of("secret1", "secret2").stream().map(id ->
                new KnowledgeIndex.Claim(id, "", "graph", "Another result", List.of(), KnowledgeIndex.Status.PROVED,
                        "", List.of(), List.of("p.7"), evidence, uses)).toList();
        register("B", "Lemma 3. Path segments.", theorems);
        String result = run(form + "\n范围=书架");
        assertTrue(result.contains("命中 4 处"), result);
        assertFalse(result.contains("secret") || result.contains("private") || result.contains(prefix + "x")
                || result.contains(prefix + "y"), result);
        var rows = result.lines().filter(line -> line.startsWith("书架 ")).toList();
        assertEquals(4, rows.stream().distinct().count(), result);
        for (String row : rows) {
            String[] fields = row.split(" · ");
            String claimLabel = fields[3].substring("结论 ".length());
            // Two sites of the same proof count as one edge. Both directions reuse the displayed label.
            String ref = fields[0] + " 的 " + claimLabel;
            assertEquals(2, result.split(java.util.regex.Pattern.quote(ref), -1).length - 1, result);
        }
    }

    @Test void hiddenClaimNamesStayDistinctBeyondThirtyTwoMatches() throws Exception {
        var evidence = new KnowledgeIndex.Evidence("private", "reader", "a".repeat(64));
        var claims = new ArrayList<KnowledgeIndex.Claim>();
        for (int i = 0; i < 33; i++) {
            claims.add(new KnowledgeIndex.Claim("secret" + i, "", "graph", "One result", List.of(),
                    KnowledgeIndex.Status.PROVED, "", List.of(), List.of("p.4"), evidence, List.of()));
        }
        register("A", SECOND, claims);
        String result = run("类型=结论卡\n状态=已证");
        assertTrue(result.contains("命中 33 处") && !result.contains("部分范围"), result);
        assertTrue(result.contains("〔本次 33〕"), result);
        assertFalse(result.contains("secret"), result);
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
        String others = run(form + "其他论文");
        assertTrue(others.contains("结论 T4") && others.contains("依赖待复核"), others);
        assertFalse(others.contains("L3") || others.contains("Trees"));
        assertTrue(restricted.contains("依赖待复核"), restricted);
        assertFalse(restricted.contains("L3") || restricted.contains("Trees"));
        register("A", SECOND, List.of(new KnowledgeIndex.Claim("L3", "Tree.l3", "graph", "Changed",
                List.of("finite"), KnowledgeIndex.Status.PROVED, "", List.of(), List.of("p.4"), evidence, List.of())));
        String changed = run(form + "A,B");
        assertTrue(changed.contains("依赖待复核"), changed);
        assertFalse(changed.contains("依赖 书架") || changed.contains("用于 书架"));
    }

    private KnowledgeIndex.Claim card(String id, String statement, List<KnowledgeIndex.Use> uses) {
        return new KnowledgeIndex.Claim(id, "", "graph", statement, List.of(), KnowledgeIndex.Status.PROVED,
                "", List.of(), List.of("p.3"), new KnowledgeIndex.Evidence("notes", "reader", "a".repeat(64)), uses);
    }

    @Test void claimSearchAndReopenFindTheLastRowOfALargeCollection() throws Exception {
        String source = "Lemma. A finite path has two ends.\n".repeat(65_000);
        paper("D", "Large collection", FIRST, source);
        String statement = "Both endpoints are distinct. ".repeat(80);
        var rows = new ArrayList<KnowledgeIndex.Claim>();
        for (int i = 1; i <= 10_000; i++) rows.add(card("L" + i, statement, List.of()));
        rows.add(card("L10001", "Last registered result", List.of()));
        register("D", source, rows);
        assertTrue(Files.size(root.resolve("papers/D/research/claims.json")) > 24L * 1024 * 1024);
        assertTrue(SearchDesk.report(notebook, "D", 2, GAME, root).contains("稿源共 65000 行"));
        var result = SearchDesk.shelfResults(notebook, notebook.store().list(), "范围=D\n类型=结论卡\n词句=L10001");
        assertEquals(1, result.labels().size(), result.report());
        assertTrue(result.read(0).contains("Last registered result"));
        register("D", source, List.of(card("L10001", "Changed result", List.of())));
        assertThrows(IOException.class, () -> result.read(0));
    }

    private KnowledgeIndex.Use dependency(KnowledgeIndex.Pin pin) {
        return new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT, "private site", Map.of(), "private review");
    }

    @Test void followsOnlyInScopeProofEdgesBeyondBothThePhraseAndTheThreeItemPreview() throws Exception {
        var lemmas = new ArrayList<KnowledgeIndex.Claim>();
        for (int i = 0; i < 7; i++) lemmas.add(card("secret" + i, "Lemma number " + i, List.of()));
        register("A", SECOND, lemmas);
        var index = KnowledgeIndex.rebuild(notebook.store(), notebook.rules(), Set.of("A"));
        var pins = lemmas.stream().map(c -> index.find(new KnowledgeIndex.Key("A", c.id())).orElseThrow().pin()).toList();
        var uses = new ArrayList<KnowledgeIndex.Use>();
        for (int i = 0; i < 4; i++) uses.add(dependency(pins.get(i)));
        uses.add(dependency(pins.getFirst()));
        uses.add(new KnowledgeIndex.Use(pins.get(4), KnowledgeIndex.Purpose.CITATION, "p.4", Map.of(), ""));
        uses.add(dependency(new KnowledgeIndex.Pin(pins.get(5).key(), 1, pins.get(5).fingerprint())));
        uses.add(dependency(new KnowledgeIndex.Pin(pins.get(6).key(), 2, "f".repeat(64))));
        register("B", "Lemma 3. Path segments.", List.of(card("T4", "Target statement", uses)));
        var shelf = List.of(notebook.store().open("B"), notebook.store().open("A"));
        String form = "范围=书架\n类型=结论卡\n词句=Target";
        var results = SearchDesk.shelfResults(notebook, shelf, form);
        assertEquals(1, results.labels().size());
        assertTrue(results.report().contains("等 4 项"), results.report());
        var target = results.position(0);
        var dependencies = target.dependencies();
        assertEquals(4, dependencies.stream().distinct().count());
        assertEquals(4, dependencies.size());
        assertTrue(dependencies.stream().allMatch(item -> item.startsWith("依赖 · 书架 2") && item.contains("〔本次 ")));
        assertFalse(dependencies.toString().contains("private") || dependencies.toString().contains("secret"));
        var last = target.follow(3);
        assertTrue(last.read().contains("Lemma number 3"));
        assertEquals(List.of("用于 · 书架 1 · 第 2 版 · T4"), last.dependencies());
        assertEquals(target.read(), last.follow(0).read());
        assertThrows(IOException.class, () -> target.follow(4));
        assertTrue(SearchDesk.shelfResults(notebook, shelf, form.replace("书架", "B")).position(0)
                .dependencies().isEmpty());
        assertTrue(SearchDesk.shelfResults(notebook, shelf.subList(0, 1), form).position(0).dependencies().isEmpty());
    }

    @Test void rechecksBothEndsOfAJumpEvenWhenTheMathematicalPinIsUnchanged() throws Exception {
        var lemma = card("L", "First statement", List.of());
        register("A", SECOND, List.of(lemma));
        var pin = KnowledgeIndex.rebuild(notebook.store(), notebook.rules(), Set.of("A"))
                .find(new KnowledgeIndex.Key("A", "L")).orElseThrow().pin();
        var use = dependency(pin);
        String body = "Lemma 3. Path segments.";
        register("B", body, List.of(card("T", "Target statement", List.of(use))));
        var result = SearchDesk.shelfResults(notebook, notebook.store().list(), "范围=书架\n类型=结论卡\n词句=Target");
        var consumer = result.position(0);
        var source = consumer.follow(0);
        assertTrue(source.read().contains("First statement"));
        register("B", body, List.of(card("T", "Target statement", List.of())));
        assertThrows(IOException.class, () -> consumer.follow(0).read());
        assertThrows(IOException.class, () -> source.follow(0).read());
        register("B", body, List.of(card("T", "Target statement", List.of(use))));
        register("A", SECOND, List.of(new KnowledgeIndex.Claim("L", "", "graph", lemma.statement(), List.of(),
                lemma.status(), "", List.of(), List.of("p.8"), lemma.evidence(), List.of())));
        assertThrows(IOException.class, () -> consumer.follow(0).read());
        assertThrows(IOException.class, () -> source.follow(0).read());
    }

    @Test void aCycleBeyondTheMatchingCardCanBeBrowsedAndStillRequiresReview() throws Exception {
        var first = card("A1", "Start", List.of());
        var second = card("A2", "Middle", List.of());
        var third = card("A3", "End", List.of());
        register("A", SECOND, List.of(first, second, third));
        var index = KnowledgeIndex.rebuild(notebook.store(), notebook.rules(), Set.of("A"));
        var toSecond = dependency(index.find(new KnowledgeIndex.Key("A", "A2")).orElseThrow().pin());
        var toThird = dependency(index.find(new KnowledgeIndex.Key("A", "A3")).orElseThrow().pin());
        register("A", SECOND, List.of(card("A1", "Start", List.of(toSecond)), card("A2", "Middle", List.of(toThird)),
                card("A3", "End", List.of(toSecond))));
        var results = SearchDesk.shelfResults(notebook, notebook.store().list(), "范围=A\n类型=结论卡\n词句=Start");
        var middle = results.position(0).follow(0);
        assertTrue(middle.read().contains("依赖待复核"));
        var end = middle.follow(0);
        assertTrue(end.read().contains("End"));
        assertEquals(middle.read(), end.follow(0).read());
    }

    @Test void comparisonIndicesAreBoundToOneNotebookAndTheOriginalVisibleOrder() throws Exception {
        var first = notebook.store().open("A");
        var second = notebook.store().open("B");
        String form = "范围=书架\n版本=全部\n词句=path";
        var forward = SearchDesk.shelfResults(notebook, List.of(first, second), form);
        var reversed = SearchDesk.shelfResults(notebook, List.of(second, first), form);
        assertTrue(forward.belongsTo(notebook));
        assertFalse(forward.belongsTo(new Notebook(GAME, root.resolve("other-profile"), root.resolve("papers"))));
        assertTrue(forward.multiplePapers());
        assertEquals(List.of(forward.labels().size() - 1), forward.otherPapers(0));
        assertEquals(List.of(0), reversed.otherPapers(1));
        assertTrue(forward.read(0).contains("Trees"));
        assertTrue(reversed.read(0).contains("Graphs"));
        var single = SearchDesk.shelfResults(notebook, List.of(first), form);
        assertFalse(single.multiplePapers());
        assertTrue(single.otherPapers(0).isEmpty());
    }

    @Test void failsClosedOnBadInputDamageAndSensitiveHeadingsEvenForLargeSearches() throws Exception {
        for (var form : List.of("词句= ", "词句=a\n范围=../secret", "词句=x\n范围=本篇\n范围=书架",
                "词句=x\n版本=3-2", "词句=x\n版本=0", "词句=x\n版本=99999999999999999", "范围=书架")) {
            assertTrue(run(form).contains("未开始检索"));
        }
        var p = paper("D", "token=secret", "\\section{C:\\\\private}\n" + "path\n".repeat(42));
        String result = run("词句=path\n范围=D");
        assertTrue(result.contains("命中 42 处") && !result.contains("部分范围"), result);
        assertFalse(result.contains("secret") || result.contains("private"));
        Files.writeString(p.resolve("editions/v001/main.tex"), "path");
        assertTrue(run("词句=path\n范围=D").contains("跳过 1 版"));
        paper("D", "Other", "x".repeat(9000) + "path");
        assertTrue(run("词句=path\n范围=D").contains("源码第 1 行"));
        paper("D", "Other", "x".repeat(2 * 1024 * 1024 + 1) + "path");
        assertTrue(run("词句=path\n范围=D").contains("源码第 1 行"));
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
