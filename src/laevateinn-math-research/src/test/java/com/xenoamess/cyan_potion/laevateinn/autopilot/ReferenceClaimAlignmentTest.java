package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceClaimAlignmentTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ORIGIN = "https://example.invalid/graphs";
    private static final String FIRST = "Paths are finite";
    private static final String SECOND = "trees are connected";
    private static final String BIB = "\n# References\n[1] A. Example. Graphs. 2025. " + ORIGIN;
    @TempDir Path root;

    private static Stage.Answer answer(ObjectNode data, int time) {
        return new Stage.Answer(data, "session-" + time, true, Instant.ofEpochSecond(time),
                Instant.ofEpochSecond(time + 1), time == 3, StepReport.Meaning.COMPLETE);
    }

    private static Stage.Answer audit(int time, List<String> claims) {
        var data = JSON.createObjectNode().put("mode", "audit");
        var rows = data.putArray("rows");
        var ref = rows.addObject().put("id", "R1").put("origin", ORIGIN).put("corrections", ORIGIN + "/history")
                .put("locator", "PDF p.1").put("quote", FIRST).putObject("checks");
        for (String metric : List.of("AUTHENTICITY", "METADATA", "CORRESPONDENCE", "CORRECTIONS")) {
            ref.putObject(metric).put("result", "PASS").put("basis", "已对照合成书目及原文");
        }
        for (int i = 0; i < claims.size(); i++) {
            var claim = claims.get(i);
            var checks = rows.addObject().put("id", "C" + (i + 1)).put("ref", "R1").put("use", "MATHEMATICAL")
                    .put("locator", "PDF p.1").put("quote", claim.contains("finite") ? FIRST : SECOND)
                    .put("claim", claim).putObject("checks");
            for (String metric : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
                checks.putObject(metric).put("result", "PASS").put("basis", "已核对合成示例对应主张");
            }
        }
        var faults = data.putObject("faults");
        for (var fault : ReferenceAudit.Fault.values()) faults.putArray(fault.name());
        data.putArray("pending");
        return answer(data, time);
    }

    private ReferenceAudit.Result verify(String line, List<String> initial, List<String> blind) throws IOException {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add("Graphs", "What are their properties?").id(), "").id();
        String body = line + BIB;
        book.saveDraft(id, 0, "Graphs", body);
        var pdf = Files.write(root.resolve("source.pdf"), PaperPdf.draft("Graphs", FIRST + " and " + SECOND + "."));
        String form = "操作=登记\n编号=S1\n题名=Graphs\n来源=" + ORIGIN + "\n版本=v1\n页码=1\nPDF=" + pdf;
        assertTrue(SourceDesk.save(book, id, 1, root, profile, form).contains("已登记"));
        var ctx = new Stage.Context(book, root, profile, book.run(id).orElseThrow(), 1, 70, Stage.revisionOf(book, id));
        var index = ReferenceStageInventory.scan("a".repeat(64), "b".repeat(64), body, body);
        var freeze = new ReferenceAudit.Freeze(id, ctx.revision(), "round", index.manifest());
        var first = ReferenceStageTable.read(ctx, index, freeze, audit(1, initial), "1".repeat(64));
        var second = ReferenceStageTable.read(ctx, index, freeze, audit(3, blind), "2".repeat(64));
        return compare(ctx, index, freeze, first, second);
    }

    private static ReferenceAudit.Result compare(Stage.Context ctx, ReferenceStageInventory index,
                                                 ReferenceAudit.Freeze freeze, ReferenceStageTable first,
                                                 ReferenceStageTable second) throws IOException {
        var data = JSON.createObjectNode().put("mode", "compare");
        index.sites().keySet().forEach(data.putArray("compared")::add);
        for (String field : List.of("pending", "rulings", "rechecks")) data.putArray(field);
        var comparison = first.compare(ctx, index, second, answer(data, 5), "3".repeat(64));
        var local = List.of(StepReport.Check.COMMIT, StepReport.Check.FINAL_FILES, StepReport.Check.RECHECKED)
                .stream().map(check -> new StepReport.Receipt(check, ctx.revision(), "local", check.name())).toList();
        return ReferenceAudit.verify(index.inventory(freeze, first.uses(), Set.of()),
                first.table(), second.table(), comparison, local);
    }

    @Test void attributionAfterSemicolonKeepsBothVerbatimExcerpts() throws Exception {
        String full = FIRST + "; see the proof of Lemma 7 [1].";
        var result = verify(full, List.of(full), List.of("see the proof of Lemma 7 [1]"));
        assertTrue(result.passed(), result.gaps().toString());
        var use = ReferenceStageInventory.forRevision(full + BIB).uses().getFirst();
        assertEquals(full.indexOf("[1]") + 1, use.column());
        assertFalse(use.supportsClaim("[1]"));
        assertFalse(use.supportsClaim("Paths are infinite"));
    }

    @Test void longVerbatimClaimAndShortAttributionAgreeAtTheSameMarker() throws IOException {
        String lead = "We first prove a lemma on paths in finite trees. ";
        String tail = "see the graph-theoretic proof in Smith's notes that all paths are finite";
        String full = "In a finite graph with $n$ vertices, simple paths are finite as vertices cannot repeat; " + tail;
        String line = lead + full + " [1].";
        assertEquals(160, full.length());
        assertEquals(72, tail.length());
        var site = ReferenceStageInventory.forRevision(line + BIB).uses().getFirst();
        assertEquals(211, site.column());
        assertFalse(site.supportsClaim(lead + full));
        assertFalse(site.supportsClaim(full.replace("cannot", "can")));
        var result = verify(line, List.of(full), List.of(tail));
        assertTrue(result.passed(), result.gaps().toString());
    }

    @Test void anUnmatchedExcerptDoesNotTriggerTheNumberOnlyHint() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class, () -> verify(
                FIRST + "; see the proof of Lemma 7 [1].", List.of(FIRST + "; see the proof of Lemma 8"), List.of(FIRST)));
        assertTrue(gap.getMessage().startsWith("C1 claim 未能在该引用标记所在句逐字定位"), gap::getMessage);
        assertFalse(gap.getMessage().contains("编号"));
        var hint = followUp(gap.getMessage());
        assertTrue(hint.contains(gap.getMessage()));
        assertFalse(hint.contains("Lemma"));
        assertFalse(followUp(gap.getMessage() + " extra text").contains("extra text"));
    }

    private static String followUp(String gap) {
        var packet = JSON.createObjectNode().put("gap", gap);
        var report = new StepReport("edition", "待核", StepReport.Meaning.INCOMPLETE, "待核",
                List.of(gap), List.of(), 1);
        return ReferenceStageIssues.followUp(packet, report);
    }

    @Test void blankPlaceholderAndNumberOnlyClaimsCannotBorrowTheSentence() throws IOException {
        var site = ReferenceStageInventory.forRevision(FIRST + " [1]." + BIB).uses().getFirst();
        for (var claim : List.of("  ", "TODO", "…", "[1]", "1", "C1", "R1")) {
            var row = JSON.createObjectNode().put("claim", claim);
            var gap = assertThrows(ReferenceStageInventory.Missing.class,
                    () -> ReferenceStageTable.claim(site, row), claim);
            if (List.of("[1]", "1", "C1", "R1").contains(claim)) {
                assertTrue(gap.getMessage().contains("不能只填编号"), claim);
                assertTrue(followUp(gap.getMessage()).contains(gap.getMessage()));
            }
        }
    }

    @Test void semicolonDoesNotMergeUnrelatedClaimsOrAmbiguousCitations() throws Exception {
        for (String line : List.of(FIRST + "; " + SECOND + " [1].",
                FIRST + " [1]; see [1].", FIRST + "; see [1] and [1].",
                FIRST + ". See [1].", FIRST + "; " + SECOND + "; cf. [1].")) {
            var use = ReferenceStageInventory.forRevision(line + BIB).uses().getLast();
            assertFalse(use.supportsClaim(FIRST), line);
        }
    }

    @Test void disjointClaimsAtOneMarkerCannotReceiveACombinedPass() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(FIRST + " and " + SECOND + " [1].", List.of(FIRST), List.of(SECOND)));
        assertEquals("C1 两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。", gap.getMessage());
    }

    @Test void oneCorrectMarkerDoesNotClearAnotherUseOfTheSameSource() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(FIRST + " [1] and " + SECOND + " [1].",
                        List.of(FIRST, SECOND), List.of(FIRST, FIRST)));
        assertTrue(gap.getMessage().startsWith("C2 "));
    }

    @Test void repeatedExcerptMayPointToTheLaterOccurrence() throws IOException {
        var result = verify("Whether or not ambient graphs are connected, trees are connected [1].",
                List.of("are connected"), List.of(SECOND));
        assertTrue(result.passed(), result.gaps().toString());
    }

    @Test void gapBetweenTwoOccurrencesOfTheExcerptDoesNotBelongToEither() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(FIRST + ", " + SECOND + ", and cycles are finite [1].",
                        List.of("are finite"), List.of(SECOND)));
        assertTrue(gap.getMessage().startsWith("C1 两表摘录的主张不重叠"));
    }

    @Test void sharedCitationNumberAloneCannotAlignDifferentClaims() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(FIRST + " [1], and " + SECOND + ".",
                        List.of(FIRST + " [1]"), List.of("[1], and " + SECOND)));
        assertTrue(gap.getMessage().startsWith("C1 两表摘录的主张不重叠"));
    }

    @Test void sharedPunctuationAloneCannotAlignDifferentClaims() {
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(FIRST + ", and " + SECOND + " [1].",
                        List.of(FIRST + ","), List.of(", and " + SECOND)));
        assertTrue(gap.getMessage().startsWith("C1 两表摘录的主张不重叠"));
    }

    @Test void repeatedSourceAllowsDifferentClaimsAtSeparateMarkersAndDifferentExcerptLengths() throws IOException {
        var result = verify(FIRST + " [1] and " + SECOND + " [1].",
                List.of(FIRST, SECOND), List.of("are finite", "trees are connected [1]"));
        assertTrue(result.passed(), result.gaps().toString());
    }

    private static final String REPEATED = FIRST + " and " + SECOND + ".";

    private static void makeSource(Path pdf) throws IOException {
        try (var document = new PDDocument()) {
            var serif = new PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN);
            var sans = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : List.of(REPEATED + "\n" + REPEATED, REPEATED, "Unrelated appendix.",
                    FIRST + " and\ntrees are connected.\nEnd of proof.")) {
                var page = new PDPage();
                document.addPage(page);
                try (var out = new PDPageContentStream(document, page)) {
                    out.beginText();
                    out.setFont(document.getNumberOfPages() == 4 ? sans : serif, 12);
                    out.newLineAtOffset(36, 720);
                    out.setLeading(16);
                    for (String line : text.split("\n")) {
                        out.showText(line);
                        out.newLine();
                    }
                    out.endText();
                }
            }
            document.save(pdf.toFile());
        }
    }

    @Test void twoUsesOfOneWorkKeepSeparatePageEvidenceAndMismatchDetails() throws IOException {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add("Graphs", "Which graphs are connected?").id(), "").id();
        String body = FIRST + " [1] and " + SECOND + " [1]." + BIB;
        book.saveDraft(id, 0, "Graphs", body);
        var pdf = root.resolve("source.pdf");
        makeSource(pdf);
        for (String pages : List.of("1", "3-4")) {
            String form = "操作=登记\n编号=S" + pages.charAt(0) + "\n题名=Graphs\n来源=" + ORIGIN
                    + "\n版本=v1\n页码=" + pages + "\nPDF=" + pdf;
            assertTrue(SourceDesk.save(book, id, 1, root, profile, form).contains("已登记"));
        }
        var ctx = new Stage.Context(book, root, profile, book.run(id).orElseThrow(), 1, 70, Stage.revisionOf(book, id));
        var index = ReferenceStageInventory.scan("a".repeat(64), "b".repeat(64), body, "[1]\f[1]\f[1]");
        var freeze = new ReferenceAudit.Freeze(id, ctx.revision(), "round", index.manifest());
        assertEquals(2, index.sites().get("C2").page());
        var a = audit(1, List.of(FIRST, SECOND));
        ((ObjectNode) a.data().at("/rows/1")).put("quote", REPEATED);
        ((ObjectNode) a.data().at("/rows/2")).put("quote", REPEATED).put("locator", "PDF p.4");
        var first = ReferenceStageTable.read(ctx, index, freeze, a, "1".repeat(64));
        String sha = "sha256:" + ReferenceStageInventory.sha(Files.readAllBytes(pdf));
        assertEquals(sha + "#page=1", first.locations().get("C1"));
        assertEquals(sha + "#page=4", first.locations().get("C2"));
        var b = audit(3, List.of("are finite", "trees are connected [1]"));
        var row = (ObjectNode) b.data().at("/rows/2");
        row.put("quote", REPEATED).put("locator", "p.4");
        var ambiguous = assertThrows(ReferenceStageIssues.SourceMismatch.class,
                () -> ReferenceStageTable.read(ctx, index, freeze, b, "2".repeat(64)));
        assertEquals("C2 缺原文", ambiguous.getMessage());
        row.put("locator", "PDF p.2");
        assertThrows(ReferenceStageSources.OutsideRegistration.class,
                () -> ReferenceStageTable.read(ctx, index, freeze, b, "2".repeat(64)));
        row.put("locator", "Proof");
        var parts = row.putArray("quote");
        parts.addObject().put("page", 4).put("text", REPEATED);
        var last = parts.addObject().put("page", 3).put("text", "End of proof.");
        var wrong = assertThrows(ReferenceStageIssues.SourceMismatch.class,
                () -> ReferenceStageTable.read(ctx, index, freeze, b, "2".repeat(64)));
        var packet = JSON.createObjectNode();
        wrong.record(packet);
        assertEquals("C2", packet.at("/sourceRepair/id").asText());
        assertEquals(2, packet.at("/sourceRepair/position").asInt());
        assertEquals(3, packet.at("/sourceRepair/page").asInt());
        assertEquals("PAGE", packet.at("/sourceRepair/kind").asText());
        last.put("page", 4);
        var second = ReferenceStageTable.read(ctx, index, freeze, b, "2".repeat(64));
        assertEquals(sha + "#page=4,4", second.locations().get("C2"));
        var result = compare(ctx, index, freeze, first, second);
        assertTrue(result.passed(), result.gaps().toString());
        assertEquals(2, result.rates().get(ReferenceAudit.Metric.MATHEMATICS).counted());
    }

    @Test void citationBeforeANumericSentenceCannotSupplyItsClaimToTheNextUse() {
        String line = FIRST + " [1]. 3 edges suffice to connect four vertices [1].";
        var gap = assertThrows(ReferenceStageInventory.Missing.class,
                () -> verify(line, List.of(FIRST, FIRST), List.of(FIRST, FIRST)));
        assertTrue(gap.getMessage().startsWith("C2 "));
    }
}
