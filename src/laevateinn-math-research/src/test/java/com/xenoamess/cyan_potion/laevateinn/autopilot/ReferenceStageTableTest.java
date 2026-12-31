package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Cell;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Verdict;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceStageTableTest {
    private static final String PRINT = "10.1234/trees";
    private static final String PRE = "10.48550/arXiv.2401.12345";
    private static final String BODY = FIRST + "\n# References\n[1] " + CITATION
            + " doi:" + PRINT + ". https://doi.org/" + PRE + " " + ORIGIN;

    private static Stage.Answer answer(ObjectNode data, String id, int time, boolean blind) {
        return new Stage.Answer(data, id, true, Instant.ofEpochSecond(time), Instant.ofEpochSecond(time + 1),
                blind, StepReport.Meaning.COMPLETE);
    }

    private static ObjectNode decisions(String first, String second) {
        var data = audit("Trees", ORIGIN);
        var checks = ((ObjectNode) data.at("/rows/0/checks")).putArray("DOI");
        checks.addObject().put("doi", PRINT).put("result", first).put("basis", "期刊版题名、作者与记录比对");
        checks.addObject().put("doi", PRE).put("result", second).put("basis", "预印本题名、作者与版本比对");
        return data;
    }

    @Test void finalOpinionKeepsIndividualDoiEvidenceAndFiltersEveryObject() throws IOException {
        var audit = decisions("PASS", "FAIL");
        var second = (ObjectNode) audit.at("/rows/0/checks/DOI/1");
        second.put("extra", "PrivateOnly");
        var sent = ReferenceStage.auditFields(audit);
        assertEquals(PRINT, sent.at("/rows/0/checks/DOI/0/doi").textValue());
        assertEquals(PRE, sent.at("/rows/0/checks/DOI/1/doi").textValue());
        assertEquals("FAIL", sent.at("/rows/0/checks/DOI/1/result").textValue());
        assertEquals(second.path("basis"), sent.at("/rows/0/checks/DOI/1/basis"));
        assertFalse(sent.toString().contains("PrivateOnly"));
        second.put("basis", "session_id=PrivateOnly");
        assertThrows(IOException.class, () -> ReferenceStage.auditFields(audit));

        var comparison = compare();
        comparison.withArray("rulings").addObject().put("id", "R1").put("metric", "DOI").put("doi", PRE)
                .put("quote", QUOTE).put("locator", "PDF p.1").put("result", "PASS").put("basis", PRE)
                .put("extra", "PrivateOnly");
        var ruling = ReferenceStage.comparisonFields(comparison);
        assertEquals(PRE, ruling.at("/rulings/0/doi").textValue());
        assertFalse(ruling.toString().contains("PrivateOnly"));
    }

    @Test void eachIdentifierGetsIndependentEvidenceAndItsOwnDispute(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Which trees are connected?").id(), "", 2).id();
        book.saveDraft(id, 0, "Trees", BODY);
        registerSource(book, id, 1, home, profile);
        var c = new Stage.Context(book, home, profile, book.run(id).orElseThrow(), 1, 70, Stage.revisionOf(book, id));
        var index = ReferenceStageInventory.scan("a".repeat(64), "b".repeat(64), BODY, BODY);
        var freeze = new Freeze(id, c.revision(), "round", index.manifest());
        var data = decisions("PASS", "FAIL");
        ReferenceSubmission.validate(data, false);
        var initial = ReferenceStageTable.read(c, index, freeze, answer(data, "writer", 1, false), "c".repeat(64));
        var blind = ReferenceStageTable.read(c, index, freeze, answer(decisions("FAIL", "PASS"), "reader", 3, true),
                "d".repeat(64));
        assertEquals(Verdict.PASS, initial.table().findings().get(new Cell(Metric.DOI, "R1#1")).verdict());
        assertEquals(Verdict.FAIL, initial.table().findings().get(new Cell(Metric.DOI, "R1#2")).verdict());
        var packet = JsonNodeFactory.instance.objectNode();
        packet.putArray("issues");
        ReferenceStageIssues.collect(packet, 1, index.sites().keySet(), data);
        assertEquals(Set.of("I1-R1-DOI"), ReferenceStageIssues.stored(packet.path("issues")));

        var comparison = compare();
        var rulings = comparison.withArray("rulings");
        for (String doi : List.of(PRE, PRINT)) {
            rulings.addObject().put("id", "R1").put("metric", "DOI").put("doi", doi)
                    .put("quote", QUOTE).put("locator", "PDF p.1").put("result", "PASS").put("basis", doi);
        }
        ReferenceSubmission.validate(comparison, false);
        var decision = answer(comparison, "coordinator", 5, false);
        var agreed = initial.compare(c, index, blind, decision, "e".repeat(64));
        var inventory = index.inventory(freeze, initial.uses(), Set.of());
        var result = ReferenceAudit.verify(inventory, initial.table(), blind.table(), agreed, List.of());
        assertEquals(2, result.rates().get(Metric.DOI).passed(), result.gaps()::toString);
        assertEquals(2, result.rates().get(Metric.DOI).counted());
        // A single ruling cannot resolve both identifiers.
        rulings.remove(1);
        var partial = initial.compare(c, index, blind, decision, "f".repeat(64));
        var pending = ReferenceAudit.verify(inventory, initial.table(), blind.table(), partial, List.of());
        assertEquals(Set.of("R1#1"), pending.rates().get(Metric.DOI).pending());
        ((ObjectNode) rulings.get(0)).remove("doi");
        assertThrows(IOException.class, () -> initial.compare(c, index, blind, decision, "e".repeat(64)));

        ((ObjectNode) data.at("/rows/0/checks/DOI/1")).put("doi", PRINT);
        assertThrows(IOException.class, () -> ReferenceSubmission.validate(data, true));
        ((ObjectNode) data.at("/rows/0/checks/DOI/1")).put("doi", "10.1234/other");
        assertThrows(IOException.class, () -> ReferenceStageTable.read(c, index, freeze, answer(data, "reader", 3, true), "x"));
        ((ObjectNode) data.at("/rows/0/checks")).putObject("DOI").put("result", "PASS").put("basis", PRINT);
        assertThrows(IOException.class, () -> ReferenceStageTable.read(c, index, freeze, answer(data, "reader", 3, true), "x"));
    }
}
