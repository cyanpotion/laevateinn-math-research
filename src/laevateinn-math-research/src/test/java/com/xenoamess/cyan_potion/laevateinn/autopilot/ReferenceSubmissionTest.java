package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceSubmissionTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ObjectNode audit() throws IOException {
        var data = (ObjectNode) JSON.readTree("""
                {"mode":"audit","pending":[],"faults":{"UNDISCLOSED_SECONDARY":[],
                 "FABRICATION_OR_ATTRIBUTION":[],"SUBSTANTIVE_ERROR":[]},"rows":[
                 {"id":"R1","origin":"https://example.org/paper","corrections":"https://example.org/news"},
                 {"id":"C1","ref":"R1","claim":"A tree is connected","use":"MATHEMATICAL"}]}
                """);
        for (var entry : data.path("rows")) {
            var row = (ObjectNode) entry;
            row.put("quote", "A tree is connected").put("locator", "p.1");
            var checks = row.putObject("checks");
            for (String metric : row.has("origin")
                    ? List.of("AUTHENTICITY", "METADATA", "CORRESPONDENCE", "CORRECTIONS")
                    : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
                checks.putObject(metric).put("result", "PASS").put("basis", "尚未核实此主张");
            }
        }
        return data;
    }

    private static void invalid(ObjectNode data, boolean blind, String path) {
        var saved = data.deepCopy();
        var message = assertThrows(IOException.class, () -> ReferenceSubmission.validate(data, blind)).getMessage();
        assertTrue(message.contains(path), message);
        assertFalse(message.contains("PrivateOnly"), message);
        assertEquals(saved, data);
    }

    @Test void auditChecksOnlyTheDeclaredShapeAndPreservesLegacyTables() throws IOException {
        var data = audit();
        var saved = data.deepCopy();
        ReferenceSubmission.validate(data, false);
        ReferenceSubmission.validate(data, true);
        assertEquals(saved, data);
        ((ObjectNode) data.at("/rows/0/checks")).putObject("DOI").put("result", "FAIL").put("basis", "标识符并不匹配");
        var citation = (ObjectNode) data.at("/rows/1");
        citation.put("use", "SUBSTANTIVE");
        var checks = (ObjectNode) citation.path("checks");
        checks.remove("MATHEMATICS");
        ReferenceSubmission.validate(data, true);
        citation.put("use", "NAVIGATION");
        invalid(data, false, "data.rows[1].checks");
        checks.remove("ORIGINAL_TEXT");
        ReferenceSubmission.validate(data, false);
        // A missing local registration can only be diagnosed by the evidence gate.
        ReferenceSubmission.validate(JSON.readTree("""
                {"mode":"audit","rows":[]}
                """), false);
    }

    @Test void diagnosticsPointToTheFirstMalformedFieldWithoutEchoingSubmittedText() throws IOException {
        var data = audit();
        ((ObjectNode) data.at("/rows/1/checks/MATHEMATICS")).put("result", "PrivateOnly");
        invalid(data, true, "data.rows[1].checks.MATHEMATICS.result");
        ((ObjectNode) data.at("/rows/1/checks")).remove("MATHEMATICS");
        invalid(data, false, "data.rows[1].checks.MATHEMATICS");
        ((ObjectNode) data.at("/rows/1")).put("ref", "C1");
        invalid(data, false, "data.rows[1].ref");
        ((ObjectNode) data.at("/rows/0")).put("corrections", "file:///PrivateOnly");
        invalid(data, false, "data.rows[0].corrections");
        ((ObjectNode) data.at("/rows/0")).put("quote", "PDF p.2");
        invalid(data, false, "data.rows[0].quote");
        data = audit();
        data.putArray("pending").add("R1").add("R1");
        invalid(data, false, "data.pending[1]");
        ((ObjectNode) data.path("faults")).remove("SUBSTANTIVE_ERROR");
        invalid(data, true, "data.faults.SUBSTANTIVE_ERROR");
    }

    @Test void quotationShapeAllowsShortAndLongPassagesAndRejectsEmptyEvidence() throws IOException {
        var data = audit();
        var row = (ObjectNode) data.at("/rows/0");
        for (var quote : List.of("x>0", "2+2=4", "连通图", "The tree has no cycles. ".repeat(20))) {
            row.put("quote", quote);
            ReferenceSubmission.validate(data, true);
            ReferenceSubmission.progress(data);
        }
        for (var quote : List.of(" ", "...", "Page 17", "第 7 页", "202600000000000", "x\u200by")) {
            row.put("quote", quote);
            invalid(data, false, "data.rows[0].quote");
        }
    }

    @Test void everyPageExcerptNeedsItsOwnPhysicalPageAndSubstantialText() throws IOException {
        var data = audit();
        var row = ((ObjectNode) data.at("/rows/1")).put("locator", "Definition and proof");
        var parts = row.putArray("quote");
        invalid(data, false, "data.rows[1].quote");
        parts.addObject().put("page", 1).put("text", "x>0");
        var last = parts.addObject().put("page", 2).put("text", "The tree has no cycles. ".repeat(100));
        ReferenceSubmission.validate(data, true);
        ReferenceSubmission.progress(data);
        row.put("locator", "PDF p.1");
        invalid(data, false, "data.rows[1].locator");
        row.put("locator", "Definition and proof");
        last.put("page", 0);
        invalid(data, false, "data.rows[1].quote[1].page");
        last.put("page", "PrivateOnly");
        invalid(data, false, "data.rows[1].quote[1].page");
        last.put("page", 2).put("text", "Page 2");
        invalid(data, true, "data.rows[1].quote[1].text");
        last.put("text", "x\u200by");
        invalid(data, true, "data.rows[1].quote[1].text");
    }

    @Test void incompleteNotesStayOpenButActualInitialTablesAndRevisionsGetFieldDiagnostics() throws IOException {
        var note = JSON.createObjectNode();
        note.putArray("pending").add("R1");
        for (var mode : List.of("audit", "compare", "revise")) {
            ReferenceSubmission.progress(note.put("mode", mode));
        }
        note.putArray("rows");
        ReferenceSubmission.progress(note.put("mode", "audit"));
        note.put("rows", "PrivateOnly");
        assertTrue(assertThrows(IOException.class, () -> ReferenceSubmission.progress(note)).getMessage().contains("data.rows"));
        var data = audit();
        ReferenceSubmission.progress(data);
        ((ObjectNode) data.at("/rows/1")).remove("locator");
        assertTrue(assertThrows(IOException.class, () -> ReferenceSubmission.progress(data))
                .getMessage().contains("data.rows[1].locator"));
        data.remove("mode");
        ReferenceSubmission.progress(data);
        var edit = JSON.createObjectNode().put("mode", "revise").put("reason", "本版需要补齐遗漏的引用和书目");
        edit.putArray("issues").add("C1");
        edit.put("title", "Trees");
        assertTrue(assertThrows(IOException.class, () -> ReferenceSubmission.progress(edit)).getMessage().contains("data.body"));
        edit.put("body", "Trees are connected.");
        ReferenceSubmission.progress(edit);
    }

    @Test void keepTheFullRationaleForReviewAndTrackDeclaredOpenIssues() throws IOException {
        var data = audit();
        var item = (ObjectNode) data.at("/rows/1/checks/MATHEMATICS");
        var basis = "依照公开原件比对。".repeat(400) + "尚未核实此主张。";
        item.put("basis", basis);
        ReferenceSubmission.progress(data);
        assertEquals(basis, ReferenceStageTable.field(item, "basis"));
        var packet = JSON.createObjectNode();
        packet.putArray("issues");
        ReferenceStageIssues.collect(packet, 2, Set.of("C1"), data);
        assertFalse(ReferenceStageIssues.stored(packet.path("issues")).contains("I2-C1-MATHEMATICS"));
        item.put("basis", "待核").put("result", "PENDING");
        ReferenceSubmission.progress(data);
        ReferenceStageIssues.collect(packet, 2, Set.of("C1"), data);
        assertTrue(ReferenceStageIssues.stored(packet.path("issues")).contains("I2-C1-MATHEMATICS"));
        item.put("basis", basis + "\nPrivateOnly");
        invalid(data, false, "data.rows[1].checks.MATHEMATICS.basis");
    }

    @Test void onlyAnUnexplainedIncompleteComparisonNeedsClarification() throws IOException {
        var data = (ObjectNode) JSON.readTree("""
                {"mode":"compare","compared":["R1","C1"],"pending":[],"omissions":[],"rulings":[],
                 "rechecks":[{"id":"I2-C1-MATHEMATICS","now":"C1","result":"PASS"}]}
                """);
        String note = "本轮已逐项核对。";
        var incomplete = new StageReply(Meaning.INCOMPLETE, note, note, List.of(), data);
        var issue = assertThrows(StageReply.Invalid.class, () -> ReferenceSubmission.comparisonStatus(incomplete));
        assertTrue(issue.getMessage().contains("gaps"));
        assertEquals(Meaning.INCOMPLETE, incomplete.meaning());
        assertEquals(data, incomplete.data());
        ReferenceSubmission.comparisonStatus(new StageReply(Meaning.INCOMPLETE, note, note, List.of("核实版本"), data));
        for (var status : List.of(Meaning.COMPLETE, Meaning.BLOCKED, Meaning.UNCLEAR, Meaning.COLLISION)) {
            ReferenceSubmission.comparisonStatus(new StageReply(status, note, note, List.of(), data));
        }
        for (var key : List.of("pending", "omissions", "rulings", "rechecks")) {
            var open = data.deepCopy();
            switch (key) {
                case "pending" -> open.withArray(key).add("C1");
                case "omissions" -> open.withArray(key).add(3);
                case "rulings" -> open.withArray(key).addObject().put("result", "FAIL");
                default -> ((ObjectNode) open.at("/rechecks/0")).put("result", "PENDING");
            }
            ReferenceSubmission.comparisonStatus(new StageReply(Meaning.INCOMPLETE, note, note, List.of(), open));
        }
    }

    @Test void comparisonChecksTheTwoKindsOfDecisionsAndAcceptsOldIssueNumbers() throws IOException {
        var data = (ObjectNode) JSON.readTree("""
                {"mode":"compare","compared":["R1","C1"],"pending":[],
                 "rulings":[{"id":"R1","metric":"DOI","quote":"Example text","locator":"p.1",
                             "result":"PENDING","basis":"尚待核对原文"}],"rechecks":[]}
                """);
        var rechecks = data.putArray("rechecks");
        for (var issue : List.of("C1", "I2-C1-MATHEMATICS", "I2-L5-OMISSION1")) {
            rechecks.addObject().put("id", issue).put("now", "C1").put("quote", "Example text")
                    .put("locator", "p.1").put("result", "PASS").put("basis", "已对照原文结论");
        }
        ReferenceSubmission.validate(data, false);
        invalid(data, true, "data.mode");
        rechecks.add(rechecks.get(0).deepCopy());
        invalid(data, false, "data.rechecks[3].id");
        rechecks.set(3, ((ObjectNode) rechecks.get(1).deepCopy()).put("now", "C2"));
        ReferenceSubmission.validate(data, false);
        ((ObjectNode) rechecks.get(3)).put("quote", " ");
        invalid(data, false, "data.rechecks[3].quote");
        ((ObjectNode) rechecks.get(3)).put("quote", "Another passage").put("now", " C1 ");
        invalid(data, false, "data.rechecks[3].id");
        ((ObjectNode) data.at("/rulings/0")).put("metric", "PrivateOnly");
        invalid(data, false, "data.rulings[0].metric");
    }

    @Test void onlyAnOmissionMayUseAnExplicitlyUncitedClaimWithItsOwnReason() throws IOException {
        var data = (ObjectNode) JSON.readTree("""
                {"mode":"compare","compared":["R1","C1"],"pending":[],"omissions":[],"rulings":[],
                 "rechecks":[{"id":"I2-L5-OMISSION1","now":null,"claim":"The sum is two",
                              "result":"PASS","basis":"第 5 行按上行的两个 1 相加得到，无需外引。"}]}
                """);
        ReferenceSubmission.validate(data, false);
        invalid(data, true, "data.mode");
        var row = (ObjectNode) data.at("/rechecks/0");
        for (var key : List.of("quote", "locator")) {
            row.put(key, "PrivateOnly");
            invalid(data, false, "data.rechecks[0]");
            row.remove(key);
        }
        for (var key : List.of("claim", "basis", "now")) {
            var saved = row.remove(key);
            invalid(data, false, "data.rechecks[0]." + key);
            row.set(key, saved);
        }
        row.put("claim", "[1]");
        invalid(data, false, "data.rechecks[0].claim");
        row.put("claim", "The sum is two").put("now", "R1");
        invalid(data, false, "data.rechecks[0].now");
        row.put("now", "C1");
        invalid(data, false, "data.rechecks[0].locator");
        row.putNull("now").put("id", "I2-C1-MATHEMATICS");
        invalid(data, false, "data.rechecks[0].now");
    }

    @Test void reviseAcceptsUnnumberedOmissionsAndLeavesTheFullManuscriptForLocalReview() throws IOException {
        var data = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("reason", "请对照修订后的原文与书目").put("body", "A tree is connected.\n".repeat(60_000));
        data.putArray("issues");
        data.putArray("omissions").add(1).add(1);
        ReferenceSubmission.validate(data, false);
        invalid(data, true, "data.mode");
        data.putArray("omissions").add(0);
        invalid(data, false, "data.omissions[0]");
        data.put("body", " ");
        invalid(data, false, "data.body");
        data.put("body", "Edited manuscript.").put("reason", "据首页改年份");
        data.withArray("omissions").removeAll().add(1);
        ReferenceSubmission.validate(data, false);
        data.put("body", "Edited manuscript.\n$\\badcommand$");
        invalid(data, false, "data.body 第 2 行第 2 列");
        data.put("body", "Edited manuscript.");
        data.put("reason", "  ");
        invalid(data, false, "data.reason");
    }

    @Test void largeInventoriesCoverTheLastWorkCitationAndOmission() throws IOException {
        int count = 10_001;
        var text = new StringBuilder();
        var packet = JSON.createObjectNode();
        packet.putArray("issues");
        var data = packet.putObject("coordinator").putObject("data").put("mode", "compare");
        data.putArray("pending");
        data.putArray("rulings");
        data.putArray("rechecks");
        var ids = data.putArray("compared");
        var omissions = data.putArray("omissions");
        for (int i = 1; i <= count; i++) {
            text.append("A tree is connected [").append(i).append("].\n");
            ids.add("C" + i).add("R" + i);
            omissions.add(1);
        }
        text.append("# References\n");
        for (int i = 1; i <= count; i++) {
            text.append("[").append(i).append("] A. Trees 2025. https://example.org/").append(i).append('\n');
        }
        String body = text.toString();
        var inventory = ReferenceStageInventory.scan("", "", body, body);
        assertEquals(2 * count, inventory.sites().size());
        assertTrue(inventory.material().contains("C10001 R10001 "));
        ReferenceSubmission.validate(data, false);
        assertEquals(2 * count, ReferenceStageTable.ids(ids).size());
        ReferenceOmissions.collect(packet, 1, body, false);
        var problems = ReferenceStageIssues.stored(packet.path("issues"));
        assertEquals(count, problems.size());
        assertTrue(problems.contains("I1-L1-OMISSION10001"));
        assertEquals(count, ReferenceStageInventory.omissionLines("[?] ".repeat(count)).size());
        for (String invalid : List.of("10002", "99999999999999999999")) {
            var broken = body.replace("[10001].", "[" + invalid + "].");
            assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", broken, broken));
        }
    }

    @Test void correctionSearchKeepsTheLastWorkAndItsPublicPage() throws IOException {
        var data = audit();
        var work = (ObjectNode) data.at("/rows/0");
        var rows = data.putArray("rows");
        for (int i = 1; i <= 10_001; i++) rows.add(work.deepCopy().put("id", "R" + i));
        ReferenceSubmission.progress(data);
        var run = ResearchRun.start("paper", 6).dispatch("revision", "rules");
        var context = new Stage.Context(null, null, null, run, 1, 70, "revision");
        var packet = ReferenceStageArchive.packet(context, new Stage.Answer(data, "initial", true), null, Set.of());
        var checks = packet.at("/coordinator/correctionSearch/checks");
        assertEquals(rows.size(), checks.size());
        assertEquals("R10001", checks.get(10_000).path("id").asText());
        assertTrue(checks.get(10_000).has("status"));
        assertEquals(work.required("corrections"), checks.get(10_000).required("page"));
    }
}
