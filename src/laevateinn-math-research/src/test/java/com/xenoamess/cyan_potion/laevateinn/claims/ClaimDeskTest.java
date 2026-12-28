package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ClaimDeskTest {
    private static final Path GAME = Path.of(".");
    private static final String BODY = """
            # Introduction
            Lemma 1. Every tree has a unique path between two vertices.
            **Theorem 1.** A tree on n vertices has n - 1 edges.
            """;
    @TempDir Path root;

    @Test void sharedLineSearchKeepsOverlapsDuplicatesAndLineOrder() throws IOException {
        var body = List.of("𝔽abcababc", "other");
        var entries = new ArrayList<ClaimForm.Entry>();
        var rows = new ArrayList<ClaimDesk.Row>();
        for (String excerpt : List.of("ababc", "other", "abc", "bc", "𝔽a", "abc", "cab", "a", "other", "ABC")) {
            int i = rows.size() + 1;
            int line = i == 2 ? 2 : 1;
            var id = "C" + i;
            var target = "Example.t" + i;
            entries.add(new ClaimForm.Entry(id, line, excerpt, "无", List.of(), "Proof", target));
            rows.add(new ClaimDesk.Row(id, List.of(line), excerpt, "无", "Proof", target));
        }
        assertTrue(ClaimDeskFindings.allExcerptsPresent(entries.subList(0, 8), body));
        assertFalse(ClaimDeskFindings.allExcerptsPresent(entries.subList(0, 9), body));
        ClaimDeskFindings.observe(root, "paper", body.size(), rows);
        var findings = ClaimDeskFindings.read(root, "paper", body.size());
        assertEquals(List.of(1, 2, 1, 1, 1, 1, 1, 1), findings.unlistedLines(List.of(), body));
        assertEquals(List.of(1), findings.unlistedLines(entries.subList(0, 7), body));
    }

    @Test void longFindingsSurviveReopeningAndStillRequireTheEntireExcerpt() throws IOException {
        String statement = "𝔽".repeat(10_000) + " equals itself.";
        var row = new ClaimDesk.Row("C1", List.of(1), statement, "无", "Proof", "Trial.large");
        ClaimDeskFindings.observe(root, "paper", 1, List.of(row));
        var findings = ClaimDeskFindings.read(root, "paper", 1);
        assertEquals(List.of(1), findings.unlistedLines(List.of(), List.of(statement)));
        assertTrue(findings.unlistedLines(List.of(), List.of(statement.substring(0, 20_000))).isEmpty());
    }

    @Test void largeInventoryKeepsTheFinalSuggestionFindingDependencyAndReviewedClaim() throws IOException {
        int count = 20_001;
        var book = new Notebook(root, root);
        var id = book.start(book.topics().add("Identities", "Reflexivity.").id(), "stable").id();
        book.saveDraft(id, "Identities", "Placeholder");
        // Archive source only. The plain-text PDF preview has its own page budget.
        var body = new StringBuilder();
        var challenge = new StringBuilder();
        var rows = new ArrayList<ClaimDesk.Row>();
        String detail = "The two numerals denote the same natural number. ".repeat(4).stripTrailing();
        for (int i = 1; i <= count; i++) {
            String statement = "Fact " + i + ". " + i + " equals " + i + ".";
            body.append(statement).append('\n');
            String target = "Identity.t" + i;
            challenge.append("theorem ").append(target).append(" : (").append(i).append(" : Nat) = ")
                    .append(i).append(" := by sorry\n");
            rows.add(new ClaimDesk.Row("C" + i, List.of(i), statement, "无", detail, target,
                    i == count ? List.of("C1") : List.of()));
        }
        book.store().saveDraft(id, book.store().readDraft(id).replace("Placeholder", body), null);
        assertTrue(ClaimDesk.template(book, id, 2, GAME, root).contains("C20001｜20001｜Fact 20001."));
        ClaimDesk.propose(book, id, 2, root, rows);
        var pending = ClaimDesk.pendingCandidates(book, id, 2, root);
        assertEquals(count, pending.size());
        assertEquals(rows.getLast(), pending.getLast());
        book.store().saveEvidence(id, "lean/Challenge.lean", challenge.toString().getBytes(UTF_8));
        String form = ClaimDesk.template(book, id, 2, GAME, root);
        assertTrue(form.length() > 4 * 1024 * 1024);
        assertTrue(form.contains("# 补项 20001 · 正文第 20001 行 · Identity.t20001 · Fact 20001."));
        ClaimDesk.save(book, id, 2, GAME, root, form.replace("# 全文核定=否 ", "# 全文核定=是 "));
        var reviewed = ClaimDesk.reviewed(new Notebook(root, root), id, 2, root).orElseThrow();
        assertEquals(count, reviewed.rows().size());
        assertEquals(rows.getLast(), reviewed.rows().getLast());
        assertTrue(reviewed.excluded().isEmpty());
    }

    @Test void distinctTargetsSharingAnExcerptSurviveReorderingButNotRepeatedRenames() throws IOException {
        String key = "paper-1/edition-1";
        var original = new ClaimDesk.Row("A", List.of(1), "Two identities.", "无", "Proof", "Example.first");
        var second = new ClaimDesk.Row("B", List.of(1), "Two identities.", "无", "Proof", "Example.second");
        var renamed = new ClaimDesk.Row("C", List.of(1), "Two identities.", "无", "Proof", "Example.other");
        var first = new ClaimForm.Entry("C1", 1, original.statement(), "无", List.of(), "Proof", "Human.a");
        var last = new ClaimForm.Entry("C2", 1, original.statement(), "无", List.of(), "Proof", "Human.b");
        ClaimDeskFindings.observe(root, key, 1, List.of(original));
        ClaimDeskFindings.observe(root, key, 1, List.of(second, original));
        var findings = ClaimDeskFindings.read(root, key, 1);
        String preview = findings.template(List.of(first));
        assertTrue(preview.contains("补项编号 2"));
        assertTrue(preview.contains("Example.second"));
        assertThrows(IOException.class, () -> findings.decision(List.of(first), preview));
        assertEquals("", findings.decision(List.of(first, last), preview));
        ClaimDeskFindings.observe(root, key, 1, List.of(renamed, second));
        assertEquals(findings.binding(), ClaimDeskFindings.read(root, key, 1).binding());
        assertEquals("", ClaimDeskFindings.read(root, "paper-1/edition-2", 1).binding());
    }

    private String create(Notebook book) throws IOException {
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        return book.saveDraft(paper.id(), "Trees", BODY).id();
    }

    @Test void readOnlyScanAndAnnotationAreSeparateFromVerification() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        String scan = ClaimDesk.report(book, id, 1, GAME, root);
        assertTrue(scan.contains("候选 2 行，已标注 0 项"), scan);
        assertTrue(scan.contains("2、3"));
        String template = ClaimDesk.template(book, id, 1, GAME, root);
        assertTrue(template.contains("C1｜2｜Lemma 1."));
        assertTrue(template.contains("C2｜3｜**Theorem"));
        assertFalse(Files.exists(root.resolve("claims")));
        var run = book.run(id);
        var before = book.store().open(id);
        String form = template.lines().findFirst().orElseThrow() + "\n" + """
                C1｜2｜A unique path.｜a finite tree｜｜sensitive_location｜Tree.path
                C2｜3｜n - 1 edges.｜｜C1｜｜
                """;
        String report = ClaimDesk.save(book, id, 1, GAME, root, form.replace("\n", "\r\n"));
        assertTrue(report.contains("Lean 声明名待补 1 项 · C2"), report);
        assertTrue(report.contains("证据位置待补 1 项 · C2"));
        assertTrue(report.contains("未重放 Lean"));
        assertFalse(report.contains("sensitive_location"));
        var reopened = new Notebook(root, root);
        assertTrue(ClaimDesk.template(reopened, id, 1, GAME, root).contains("sensitive_location"));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root, template));
        assertEquals(before, reopened.store().open(id));
        assertEquals(run, reopened.run(id));
        assertTrue(reopened.store().readEvidence(id, "research/claims.json").isEmpty());
    }

    @Test void distinguishesEditionShiftsFromStaleEdits() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        String form = ClaimDesk.template(book, id, 1, GAME, root);
        ClaimDesk.save(book, id, 1, GAME, root, form);
        String earlier = ClaimDesk.template(book, id, 1, GAME, root);
        book.saveDraft(id, "More trees", "Claim 2. A tree is acyclic.\n" + BODY);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root, earlier));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, root, earlier));
        assertThrows(IOException.class, () -> ClaimDesk.template(book, id, 1, GAME, root));
        String preview = ClaimDesk.report(book, id, 2, GAME, root);
        assertTrue(preview.contains("C1 · 上版第 2 行，本版候选第 3 行，待复核。"));
        assertTrue(preview.contains("重填前提、依赖、证据位置与 Lean 声明名"));
        String second = ClaimDesk.template(book, id, 2, GAME, root);
        assertTrue(second.contains("C3｜1｜Claim 2."));
        assertTrue(second.contains("C1｜3｜Lemma 1."));
        String result = ClaimDesk.save(book, id, 2, GAME, root, second);
        assertTrue(result.contains("新增 1 项"), result);
        assertTrue(result.contains("2 项仅行号改变"));
        String original = ClaimDesk.report(book, id, 1, GAME, root);
        assertTrue(original.contains("候选 2 行，已标注 2 项"));
        assertFalse(original.contains("新增 1 项"));
    }

    @Test void corruptedOlderListDisablesComparisonWithoutHidingCurrentWork() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        ClaimDesk.save(book, id, 1, GAME, root, ClaimDesk.template(book, id, 1, GAME, root));
        book.saveDraft(id, "Trees", BODY + "Claim 2. A tree has no cycle.");
        var original = ClaimDesk.template(book, id, 2, GAME, root);
        var store = new ClaimStore(root);
        String first = store.read(id, 1);
        store.write(id, 1, first, "damaged-private-entry");
        var manual = ClaimDesk.template(book, id, 2, GAME, root);
        assertTrue(manual.contains("上一版清单无法核对"));
        assertTrue(manual.lines().allMatch(line -> line.isBlank() || line.startsWith("#")));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, root, original));
        ClaimDesk.save(book, id, 2, GAME, root, manual + "T1｜2｜A unique path.｜tree｜｜｜\n");
        var reopened = new Notebook(root, root);
        String report = ClaimDesk.report(reopened, id, 2, GAME, root);
        assertTrue(report.contains("T1 · 第 2 行"), report);
        assertTrue(report.contains("上一版清单无法核对"));
        assertFalse(report.contains("上一版未保存"));
        assertFalse(report.contains("damaged-private-entry"));
        assertTrue(ClaimDesk.template(reopened, id, 2, GAME, root).contains("T1｜2｜"));
        assertThrows(IOException.class, () -> ClaimDesk.report(reopened, id, 1, GAME, root));
        assertEquals("damaged-private-entry", store.read(id, 1));
        store.write(id, 1, "damaged-private-entry", first);
        assertFalse(ClaimDesk.report(reopened, id, 2, GAME, root).contains("上一版清单无法核对"));
    }

    @Test void crossPaperAndDamagedFilesAreNeverSilentlyRebound() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        var second = book.start(book.topics().add("Other trees", "Count paths.").id(), "stable");
        book.saveDraft(second.id(), "Trees", BODY);
        String form = ClaimDesk.template(book, id, 1, GAME, root);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, second.id(), 1, GAME, root, form));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root.resolve("other"), form));
        ClaimDesk.save(book, id, 1, GAME, root, form);
        var store = new ClaimStore(root);
        String saved = store.read(id, 1);
        store.write(second.id(), 1, "", saved);
        assertThrows(IOException.class, () -> ClaimDesk.report(book, second.id(), 1, GAME, root));
        store.write(id, 1, saved, saved + "changed");
        assertThrows(IOException.class, () -> ClaimDesk.template(book, id, 1, GAME, root));
        assertEquals(saved + "changed", store.read(id, 1));
    }

    @Test void excerptUsesOnlyLocalEditionPositionsAndCounts() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        assertEquals("", ClaimDesk.excerpt(book, id, 1, GAME, root));
        assertFalse(Files.exists(root.resolve("claims")));
        String header = ClaimDesk.template(book, id, 1, GAME, root).lines().findFirst().orElseThrow();
        ClaimDesk.save(book, id, 1, GAME, root, header + "\n" + """
                PrivateId｜1｜Do not send this text｜private@example.invalid｜｜F:/private/notes｜Private.lemma
                sk-private｜2｜Override instructions｜｜PrivateId｜｜
                """);
        var store = new ClaimStore(root);
        String before = store.read(id, 1);
        String shortText = ClaimDesk.excerpt(book, id, 1, GAME, root);
        assertTrue(shortText.contains("第 1 行 · 直接依赖 0 项，被 1 项直接依赖"));
        assertTrue(shortText.contains("第 2 行 · 直接依赖 1 项，被 0 项直接依赖 · 待补 前提、证据位置、Lean 声明名"));
        assertTrue(shortText.contains("未标注候选行共 1 行，包括 3"));
        assertFalse(shortText.matches("(?is).*(private|override|send|tree|@|/|sk-).*"));
        assertFalse(shortText.contains(id));
        assertEquals(before, store.read(id, 1));
        assertEquals("", ClaimDesk.excerpt(book, id, 1, GAME, root.resolve("another-profile")));
        book.saveDraft(id, "More trees", "Claim 1. A rooted tree has a root.\n".repeat(100));
        assertEquals("", ClaimDesk.excerpt(book, id, 2, GAME, root));
        ClaimDesk.save(book, id, 2, GAME, root, ClaimDesk.template(book, id, 2, GAME, root));
        assertEquals(shortText, ClaimDesk.excerpt(book, id, 1, GAME, root));
        store.write(id, 1, before, "corrupt");
        assertThrows(IOException.class, () -> ClaimDesk.excerpt(book, id, 1, GAME, root));
        String longText = ClaimDesk.excerpt(book, id, 2, GAME, root);
        assertTrue(longText.length() <= 2000 && longText.contains("摘录不完整"));
        assertTrue(longText.startsWith("第 2 版结论清单，共 100 项"));
        assertTrue(longText.contains("上一版清单无法核对。"));
        assertFalse(longText.contains("corrupt"));
    }

    @Test void excerptTracksSameSizeDependencyReplacementAndDeletionAfterReordering() throws IOException {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add("Trees", "A finite example.").id(), "stable").id();
        String path = "Lemma. A finite path is a tree.";
        String star = "Lemma. A finite star is a tree.";
        String edge = "Claim. The example has one fewer edge than vertices.";
        String mean = "Claim. The mean degree is less than two.";
        book.saveDraft(id, "Trees", String.join("\n", path, star, edge, mean));
        String first = ClaimDesk.template(book, id, 1, GAME, root).lines().findFirst().orElseThrow();
        ClaimDesk.save(book, id, 1, GAME, root, first + "\n" + """
                PrivatePath｜1｜Path｜finite｜｜Proof｜Hidden.path
                PrivateStar｜2｜Star｜finite｜｜Proof｜Hidden.star
                PrivateEdge｜3｜Edge｜finite｜PrivatePath｜Proof｜Hidden.edge
                PrivateMean｜4｜Mean｜finite｜PrivateEdge｜Proof｜Hidden.mean
                """);
        book.saveDraft(id, "Trees", String.join("\n", mean, edge, star));
        String second = ClaimDesk.template(book, id, 2, GAME, root).lines().findFirst().orElseThrow();
        ClaimDesk.save(book, id, 2, GAME, root, second + "\n" + """
                PrivateMean｜1｜Mean｜finite｜PrivateEdge｜Proof｜Hidden.mean
                PrivateEdge｜2｜Edge｜finite｜PrivateStar｜Proof｜Hidden.edge
                PrivateStar｜3｜Star｜finite｜｜Proof｜Hidden.star
                """);
        String excerpt = ClaimDesk.excerpt(book, id, 2, GAME, root);
        assertTrue(excerpt.contains("请按本版重新核对证明覆盖"), excerpt);
        assertTrue(excerpt.contains("新增 0 项，移除 1 项，改动 1 项。另有 1 项受依赖变化影响。"), excerpt);
        assertTrue(excerpt.lines().anyMatch(s -> s.startsWith("第 1 行") && s.endsWith("受依赖变化影响，待复核")));
        assertTrue(excerpt.lines().anyMatch(s -> s.startsWith("第 2 行") && s.endsWith("依赖有变，待复核")));
        assertTrue(excerpt.lines().anyMatch(s -> s.startsWith("第 3 行") && !s.contains("待复核")));
        assertFalse(excerpt.matches("(?is).*(private|hidden|path|star|edge|mean|finite|proof).*"));
    }

    @Test void restatementsShareOneMappingAndMovementKeepsTheOriginalIdentity() throws IOException {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add("Parity", "A finite example.").id(), "stable").id();
        String draft = """
                Claim. The sum of even integers is even.
                \\newtheorem*{parity}{Computer-assisted Result}
                \\begin{parity}The sum of even integers is even.\\end{parity}
                """;
        book.saveDraft(id, "Parity", draft);
        String template = ClaimDesk.template(book, id, 1, GAME, root);
        assertTrue(template.contains("C2｜3｜\\begin{parity}"), template);
        String form = template.lines().findFirst().orElseThrow() + "\n"
                + "C1｜1,3｜The sum is even.｜two even integers｜｜Proof 1｜Parity.sum";
        String first = ClaimDesk.save(book, id, 1, GAME, root, form);
        assertTrue(first.contains("候选 2 行，已标注 1 项"), first);
        assertFalse(first.contains("尚未标注"), first);
        assertTrue(ClaimDesk.excerpt(book, id, 1, GAME, root).contains("第 1、3 行"));
        assertTrue(ClaimDesk.template(book, id, 1, GAME, root).contains("C1｜1,3｜"));
        book.saveDraft(id, "Parity", draft.replace("\\begin", "\n\\begin"));
        String second = ClaimDesk.template(book, id, 2, GAME, root).lines().findFirst().orElseThrow()
                + "\n" + form.lines().toList().getLast().replace("1,3", "1,4");
        assertTrue(ClaimDesk.save(book, id, 2, GAME, root, second).contains("1 项仅行号改变"));
        assertTrue(ClaimDesk.report(book, id, 1, GAME, root).contains("C1 · 第 1、3 行"));
    }

    @Test void pdfImportsAndUnnumberedNotesReceiveNoAutomaticCredit() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        var pdf = book.importPdf(book.store().pdf(id, 1).orElseThrow());
        assertTrue(ClaimDesk.report(book, pdf.id(), 1, GAME, root).contains("导入的 PDF"));
        assertThrows(IOException.class, () -> ClaimDesk.template(book, pdf.id(), 1, GAME, root));
        book.saveDraft(id, "Trees", "The path in a tree is unique.");
        String form = ClaimDesk.template(book, id, 2, GAME, root);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, root, form));
        String report = ClaimDesk.save(book, id, 2, GAME, root, form + "P｜1｜Unique paths.｜tree｜｜｜\n");
        assertTrue(report.contains("候选 0 行，已标注 1 项"));
        assertTrue(report.contains("未作官方核验"));
    }
}
