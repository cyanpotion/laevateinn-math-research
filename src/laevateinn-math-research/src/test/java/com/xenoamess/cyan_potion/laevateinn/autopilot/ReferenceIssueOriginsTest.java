package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceIssueOriginsTest {
    private static final String OLD = """
            OldSentence [1]. Another result [2].
            A query [3]. An unchanged source [4].
            # References
            [1] OldDescription. 2022. doi:10.1234/trees. https://example.org/tree
            [2] Trees. 2024. https://arxiv.org/abs/2401.12345v1
            [3] Notes. 2025. https://example.org/notes?private
            [4] Graphs. 2025. https://example.org/graph
            """;
    private static final String CURRENT = """
            An additional report [1]. A graph [2].
            A tree [3]. Another tree [3]. A revision [4]. Notes [5].
            # References
            [1] Report. 2024. https://example.org/report
            [2] Graphs. 2025. https://example.org/graph
            [3] Trees. 2023. https://example.org/tree https://example.org/final
            [4] Trees. 2024. https://arxiv.org/abs/2401.12345v2
            [5] Notes. 2025. https://example.org/notes?private
            """;
    private static final Set<String> ISSUES = Set.of("I1-C1-EDIT", "I1-C1-PENDING", "I1-R1-PENDING",
            "I1-C2-PENDING", "I1-C3-PENDING", "I1-C4-PENDING", "I1-L1-OMISSION1", "C1");

    @Test void hintsUseTheOriginalEditionAndGroupAllSameUrlCandidatesWithoutReusingTheDecision(@TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Which graphs are trees?").id(), "", 2).id();
        book.saveDraft(id, "Trees", OLD);
        String first = Stage.revisionOf(book, id);
        var run = AuditJourneyTest.afterProofSkip(id, first, 2);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(first, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(first, "未核实"));
        }
        String rules = book.rules().snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, LegacySkip.skip(run).dispatch(first, rules));
        var before = new Stage.Context(book, home, profile, pending, 1, 70, first);
        var answer = new Stage.Answer(JsonNodeFactory.instance.objectNode().put("mode", "revise"), "writer", true);
        var packet = ReferenceStageArchive.packet(before, answer, null, ISSUES);
        book.saveDraft(id, "Trees", CURRENT.replace("A tree [3]", "A tree with leaves [3]"));
        String second = Stage.revisionOf(book, id);
        var edited = new Stage.Context(book, home, profile, pending, 2, 70, second);
        var receipt = ReferenceStageArchive.save(edited, packet.put("revised", second));
        var report = new StepReport(second, "仍需复查", StepReport.Meaning.INCOMPLETE, "仍需复查",
                List.of("已修改"), List.of(receipt), 1);
        var ready = book.saveRun(id, pending.finish(pending.pending().id(), second, report));
        // A subsequent supplementary edit has no citation seal of its own.
        book.saveDraft(id, "Trees", CURRENT);
        var reopened = new Notebook(home, profile);
        var now = new Stage.Context(reopened, home, profile, ready, 3, 70, Stage.revisionOf(reopened, id));
        var current = ReferenceStageInventory.forRevision(CURRENT);
        var previous = ReferenceStageArchive.previous(now);
        assertNull(previous.initial());
        assertEquals(ISSUES, previous.issues());
        assertEquals(Map.of("I1-C1-EDIT", "R3", "I1-C1-PENDING", "R3", "I1-R1-PENDING", "R3",
                "I1-C4-PENDING", "R2"), ReferenceIssueOrigins.sameSources(now, current, ISSUES));
        var split = ReferenceStageInventory.forRevision(CURRENT.replace("Report. 2024.", "Report. 2024. doi:10.1234/trees."));
        assertEquals(Map.of("I1-C4-PENDING", "R2"), ReferenceIssueOrigins.sameSources(now, split, ISSUES));
        String hints = ReferenceIssueOrigins.hints(now, ISSUES);
        assertTrue(hints.contains("未确认"));
        assertTrue(hints.contains("I1-C4-PENDING（原R4，L2）→ 本版 R2"));
        assertTrue(hints.contains("本版 R3 的引文候选 C3、C4"));
        assertEquals(hints.indexOf("C3、C4"), hints.lastIndexOf("C3、C4"));
        var stage = new ReferenceStage();
        String prompt = stage.context(now);
        assertTrue(prompt.contains(hints));
        for (String issue : ISSUES) assertTrue(prompt.contains(issue));
        assertFalse(current.material().contains("I1-"));
        assertFalse(stage.format(true).contains("同一个 id"));
        assertTrue(stage.format(false).contains("不同的 now"));
        var coverage = JsonNodeFactory.instance.objectNode();
        ReferenceIssueOrigins.include(coverage, now, current, ISSUES);
        assertEquals("R3", coverage.at("/sameSourceCandidates/workByIssue/I1-C1-EDIT").textValue());
        assertEquals("[\"C3\",\"C4\"]", coverage.at("/sameSourceCandidates/citationsByWork/R3").toString());
        for (String privateText : List.of("OldSentence", "OldDescription", "https://", "private", "writer", first)) {
            assertFalse((prompt + coverage).contains(privateText), privateText);
        }
        // No matching audit for edition two. Current, future, unknown and legacy IDs have no suggested transfer.
        var others = Set.of("I2-R1-PENDING", "I3-R1-EDIT", "I4-C1-EDIT", "I1-C999-EDIT",
                "I9999999999-R1-EDIT", "I1-L1-OMISSION1", "C1");
        assertTrue(ReferenceIssueOrigins.sameSources(now, current, others).isEmpty());
        assertEquals("", ReferenceIssueOrigins.hints(now, others));
        assertEquals(packet, ReferenceStageArchive.committed(reopened, id, ready.history().getLast()));
    }
}
