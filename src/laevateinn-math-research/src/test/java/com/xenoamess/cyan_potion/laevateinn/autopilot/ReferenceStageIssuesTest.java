package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageIssues.SourceMismatch;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceStageIssuesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static String hint(ObjectNode packet) {
        var local = new StepReport("edition", "待核", StepReport.Meaning.INCOMPLETE, "待核",
                List.of(packet.path("gap").textValue()), List.of(), 1);
        return ReferenceStageIssues.followUp(packet, local);
    }

    @Test void sameRoundSpacingCorrectionExplainsTheLocalEvidenceWithoutClaimingAConfirmedMatch() {
        var mismatch = new SourceMismatch("C4", SourceMismatch.Kind.QUOTE, 2, 7, List.of(-11));
        for (boolean blind : List.of(false, true)) {
            String hint = mismatch.spacingCorrection(blind);
            assertTrue(hint.contains((blind ? "盲核表" : "初核表") + " C4 的 quote 第 2 段"));
            assertTrue(hint.contains("来源 PDF 第 7 页"));
            assertTrue(hint.contains("第 11 个字符后删一个空格"));
            assertTrue(hint.contains("登记页的文字层"));
            assertTrue(hint.contains("提交后本机会再逐字定位"));
            assertTrue(hint.contains("如实列为待核"));
        }
        assertEquals("", new SourceMismatch("C4", SourceMismatch.Kind.QUOTE, 2, 7).spacingCorrection(false));
        assertEquals("", new SourceMismatch("C4", SourceMismatch.Kind.QUOTE, 2, 0, List.of(-11)).spacingCorrection(true));
    }

    @Test void aSpacingMismatchRetainsOnlyTheSubmittedPageAndPart(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Counting", "How many?").id(), "", 2).id();
        var run = book.run(id).orElseThrow();
        String origin = "https://example.invalid/counting";
        String body = "# Introduction\nWe count objects [1].\n\n# References\n[1] A. Example. Counting. 2025. " + origin;
        book.saveDraft(run.id(), 0, "Counting", body);
        var source = Files.write(home.resolve("local-only.pdf"),
                PaperPdf.draft("Counting", "Example lemma\nSynthetic result (n + 1) holds"));
        String form = "操作=登记\n编号=S1\n题名=Counting\n来源=" + origin + "\n版本=v1\n页码=1\nPDF=" + source;
        assertTrue(SourceDesk.save(book, run.id(), 1, home, profile, form).contains("已登记"));
        assertTrue(SourceDesk.matchQuote(book, run.id(), 1, profile, origin, "Synthetic result (n + 1) holds", 1)
                .isPresent());

        var context = new Stage.Context(book, home, profile, run, 1, 70, "edition");
        var index = ReferenceStageInventory.scan("manifest", "pdf", body, body);
        var freeze = new Freeze(run.id(), context.revision(), "round", index.manifest());
        var table = JSON.createObjectNode().put("mode", "audit");
        var rows = table.putArray("rows");
        var parts = rows.addObject().put("id", "R1").put("origin", origin).put("corrections", origin + "/history")
                .put("locator", "Untrusted location").putArray("quote");
        parts.addObject().put("page", 1).put("text", "Example lemma");
        parts.addObject().put("page", 1).put("text", "Synthetic result (n+1) holds");
        rows.addObject().put("id", "C1");
        var answer = new Stage.Answer(table, "test", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                false, StepReport.Meaning.COMPLETE);
        var error = assertThrows(SourceMismatch.class,
                () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
        assertEquals("R1 缺原文", error.getMessage());
        var packet = JSON.createObjectNode().put("gap", error.getMessage());
        packet.putObject("manuscriptSites").put("R1", "private-site");
        packet.putObject("coordinator").set("data", table);
        error.record(packet);
        assertEquals(JSON.readTree("""
                {"id":"R1","kind":"QUOTE","position":2,"page":1}
                """), packet.path("sourceRepair"));
        var advice = hint(packet);
        assertTrue(advice.contains("R1 缺原文。quote 第 2 段"));
        assertTrue(advice.contains("来源 PDF 第 1 页") && advice.contains("提取文本"));
        assertTrue(advice.contains("公式") && advice.contains("空格") && advice.contains("授权"));
        for (var secret : List.of("private-site", "Synthetic result", "Untrusted", "local-only", origin, "sha256:"))
            assertFalse(advice.contains(secret));
    }

    @Test void onlySignedCodePointPositionsCanEnterThePublicSpacingHint() {
        var packet = JSON.createObjectNode().put("gap", "C4 缺原文");
        packet.putObject("manuscriptSites").put("C4", "P42");
        var repair = packet.putObject("sourceRepair").put("kind", "QUOTE").put("id", "C4").put("position", 0);
        var edits = repair.putArray("spaces").add(-3).add(6);
        assertTrue(hint(packet).contains("第 3 个字符后删一个空格，第 6 个字符后加一个空格"));
        edits.add("untrusted");
        assertFalse(hint(packet).contains("删一个空格"));
        assertFalse(hint(packet).contains("untrusted"));
        repair.putArray("spaces").add(3).add(-3);
        assertFalse(hint(packet).contains("删一个空格"));
    }

    @Test void aLegacyOrUnrecognizedSheetCannotAttributeTheFailureToOneReader() {
        var packet = JSON.createObjectNode().put("gap", "R1 缺原文");
        packet.putObject("manuscriptSites").put("R1", "1:1 P1");
        packet.putObject("blind");
        packet.putObject("coordinator").putObject("data").put("mode", "compare");
        var repair = packet.putObject("sourceRepair").put("kind", "QUOTE").put("id", "R1").put("position", 0);
        String legacy = hint(packet);
        assertTrue(legacy.contains("未注明哪张表有误") && legacy.contains("R1 缺原文"));
        repair.put("sheet", "PrivateSheet");
        assertEquals(legacy, hint(packet));
        repair.put("sheet", "SEALED");
        assertTrue(hint(packet).contains("封存初核表中的摘录"));
        packet.remove("blind");
        assertFalse(hint(packet).contains("封存初核表中的摘录"));
    }

    @Test void blindPageMismatchOnlyAddsValidSpacingHintsForTheSubmittedPage() {
        var packet = JSON.createObjectNode().put("gap", "C2 缺原文");
        packet.putObject("manuscriptSites").put("C2", "private-site");
        packet.putObject("blind");
        packet.putObject("coordinator").putObject("data").put("mode", "compare");
        var repair = packet.putObject("sourceRepair").put("kind", "PAGE").put("id", "C2")
                .put("position", 0).put("sheet", "BLIND").put("page", 5);
        String legacy = hint(packet);
        assertTrue(legacy.contains("独立盲核表") && legacy.contains("更正 locator"));
        var spaces = repair.putArray("spaces").add(-13);
        String advice = hint(packet);
        assertTrue(advice.contains("独立盲核表") && advice.contains("第 13 个字符后删一个空格"));
        assertTrue(advice.contains("来源 PDF 第 5 页") && advice.contains("若页序有误请更正 locator"));
        assertFalse(advice.contains("private-site"));
        spaces.add("untrusted");
        assertEquals(legacy, hint(packet));
        repair.remove("page");
        repair.putArray("spaces").add(-13);
        assertFalse(hint(packet).contains("删一个空格"));
    }

    @Test void repairDetailsMustAgreeWithTheRecordedDiagnosisAndRow() {
        var packet = JSON.createObjectNode().put("gap", "C1 摘录与所填 PDF 页码不符");
        packet.putObject("manuscriptSites").put("C1", "P42").put("C2", "P43");
        var repair = packet.putObject("sourceRepair").put("kind", "PAGE").put("id", "C1")
                .put("position", 2).put("page", 7);
        assertTrue(hint(packet).contains("更正该段 page"));
        repair.put("id", "C2");
        assertTrue(hint(packet).endsWith("C1 摘录与所填 PDF 页码不符"));
        repair.put("id", "C1").put("kind", "QUOTE");
        assertTrue(hint(packet).endsWith("C1 摘录与所填 PDF 页码不符"));
        packet.put("gap", "C1 摘录未能唯一定位");
        assertTrue(hint(packet).contains("quote 第 2 段 在所填页未能逐字匹配"));
        repair.put("kind", "PAGE");
        assertTrue(hint(packet).endsWith("C1 摘录未能唯一定位"));
    }

    @Test void aMissOnAnExplicitPageExplainsBoundariesWithoutSuggestingAnEdit() {
        var packet = JSON.createObjectNode();
        packet.putObject("manuscriptSites").put("C2", "P3");
        var mismatch = new SourceMismatch("C2", SourceMismatch.Kind.QUOTE, 0, 5);
        packet.put("gap", mismatch.record(packet));
        String advice = hint(packet);
        assertTrue(advice.contains("quote 在所填页未能逐字匹配") && advice.contains("来源 PDF 第 5 页"));
        assertTrue(advice.contains("同页出现多次不影响定位") && advice.contains("数字、字母和下标交界处的空格"));
        assertFalse(advice.contains("多页") || advice.contains("登记页内唯一定位"));
        assertFalse(advice.contains("加一个空格") || advice.contains("删一个空格"));
        assertEquals("", mismatch.spacingCorrection(false));
    }

    @Test void ambiguousTextWrongPageAndRegistrationFailuresStayDistinct() throws Exception {
        var packet = JSON.createObjectNode().put("gap", "C4 缺原文");
        packet.putObject("manuscriptSites").put("C4", "P42");
        var repair = packet.putObject("sourceRepair").put("kind", "QUOTE").put("id", "C4").put("position", 0);
        String unspecified = hint(packet);
        assertTrue(unspecified.contains("未命中") && unspecified.contains("多页") && unspecified.contains("相邻"));
        assertFalse(unspecified.contains("页序不符"));
        repair.put("kind", "PAGE").put("page", 7);
        String wrong = hint(packet);
        assertTrue(wrong.contains("C4 缺原文。quote 可唯一定位") && wrong.contains("来源 PDF 第 7 页"));
        assertTrue(wrong.contains("更正 locator") && !wrong.contains("P42"));
        repair.put("position", 3);
        assertTrue(hint(packet).contains("更正该段 page"));
        for (String invalid : List.of("-1", "0", "1.5", "999999999999", "\"PrivateSourceOnly\"")) {
            repair.set("page", JSON.readTree(invalid));
            assertTrue(hint(packet).endsWith("C4 缺原文"));
        }
        repair.put("page", 7);
        packet.putArray("sourceGaps").add("C4 缺原文").add("C4 指定的 PDF 第 7 页不在登记范围内，请核对版本和实际页序，按原件补登记。");
        assertTrue(hint(packet).endsWith("C4 缺原文"));
    }
}
