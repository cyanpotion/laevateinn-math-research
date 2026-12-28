package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ProofStageSourcesTest {
    private static final Path GAME = Path.of(".");
    private static final String STATEMENT = "Theorem 1. Each natural number equals itself.";
    private static final String HEADER = "theorem Trial.identity\n    (n : Nat) : n = n";
    private static final String CHALLENGE = HEADER + " := by sorry\n";
    private static final String SOLUTION = HEADER + " := by\n  have h : n = n := by rfl\n  exact h\n";
    private static final ProofSources FILES = new ProofSources(CHALLENGE, SOLUTION);
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private final ProofStage stage = new ProofStage((_, _) -> { throw new AssertionError("Unexpected replay"); });
    @TempDir Path home;

    private Stage.Context start() throws Exception {
        var book = new Notebook(GAME, home, home.resolve("collection"));
        String id = book.start(book.topics().add("Identity", "Check equality.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identity", STATEMENT + "\nProof. By reflexivity.");
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        return new Stage.Context(book, GAME, home, run, 1, 70, revision);
    }

    private static ObjectNode data() {
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("line", 1).put("statement", STATEMENT)
                .put("target", "Trial.identity").put("premises", "无").put("evidenceLine", 2);
        return data;
    }

    private static Stage.Answer reply(ObjectNode data, ProofSources files, StepReport.Meaning meaning) {
        return new Stage.Answer(data, "test", false, Instant.now(), Instant.now(), false, meaning, List.of(), files);
    }

    @Test void resumeThenReviewPreservesBothModulesAndBindsTheWholeMultilineHeader() throws Exception {
        var c = start();
        var book = c.notebook();
        String id = c.id();
        assertTrue(ProofStage.usesSources(c));
        var format = ProofStage.sourceFormat();
        assertTrue(format.contains("research_tools.write_file") && format.contains("research_tools.read_file"));
        assertTrue(format.contains("lean/Challenge.lean") && format.contains("lean/Solution.lean"));
        assertFalse(format.contains("proofBatch") || format.contains("declarations") || format.contains("32 行"));

        var draft = stage.apply(c, reply(data(), FILES, StepReport.Meaning.INCOMPLETE), null);
        assertFalse(draft.requiresPlayer());
        assertTrue(draft.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, CANDIDATE).isEmpty());
        assertEquals(1, ClaimDesk.pendingCount(book, id, 1, home));
        var report = new StepReport(c.revision(), "Private", StepReport.Meaning.INCOMPLETE, "Private",
                List.of("Private gap", draft.gaps().getFirst()), List.of(), 1);
        var next = c.run().finish(c.run().pending().id(), report)
                .dispatch(c.revision(), c.run().pending().rulesVersion());
        c = new Stage.Context(book, GAME, home, book.saveRun(id, next), 1, 70, c.revision());
        String notes = ProofStage.sourceContext(c);
        assertTrue(notes.contains(draft.gaps().getFirst()));
        assertFalse(notes.contains("proofBatch") || notes.contains("declarations") || notes.contains("Private"));

        var answer = reply(data(), FILES, StepReport.Meaning.COMPLETE);
        var candidate = stage.apply(c, answer, null);
        assertTrue(candidate.requiresPlayer());
        assertTrue(candidate.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, CANDIDATE).isPresent(), candidate.gaps().toString());
        assertTrue(ClaimDesk.reviewed(book, id, 1, home).isEmpty());
        for (var file : List.of(CLAIMS, "lean/Challenge.lean", "lean/Solution.lean"))
            assertTrue(book.store().readEvidence(id, file).isEmpty());

        var form = ClaimDesk.template(book, id, 1, GAME, home).replace("启用候选=否", "启用候选=是")
                .replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(book, id, 1, GAME, home, form);
        var review = ClaimDesk.reviewed(book, id, 1, home).orElseThrow();
        assertFalse(ProofStage.usesSources(c));
        assertEquals("", ProofStage.sourceContext(c));
        assertTrue(stage.apply(c, answer, null).gaps().getFirst().contains("已核定"));
        assertArrayEquals(CHALLENGE.getBytes(UTF_8), book.store().readEvidence(id, "lean/Challenge.lean").orElseThrow());
        assertArrayEquals(SOLUTION.getBytes(UTF_8), book.store().readEvidence(id, "lean/Solution.lean").orElseThrow());
        var inventory = read(c, review, "fixture", true);
        assertEquals(hash(HEADER.getBytes(UTF_8)), inventory.claims().getFirst().statementSha256());
    }

    @Test void filesDoNotBypassTheManuscriptOrPermitMixedOrIncompleteSubmissions() throws Exception {
        var c = start();
        var complete = StepReport.Meaning.COMPLETE;
        for (var field : List.of("declarations", "proofBatch", "passed")) {
            var mixed = data();
            mixed.putArray(field);
            var evidence = stage.apply(c, reply(mixed, FILES, complete), null);
            assertTrue(evidence.gaps().getFirst().contains("仅含 claims"));
        }
        var wrong = data();
        ((ObjectNode) wrong.get("claims").get(0)).put("line", 2);
        assertTrue(stage.apply(c, reply(wrong, FILES, complete), null).gaps().getFirst().contains("原句"));
        var reserved = data();
        ((ObjectNode) reserved.get("claims").get(0)).put("target", "Trial.by");
        var badNames = new ProofSources(CHALLENGE.replace("identity", "by"), SOLUTION.replace("identity", "by"));
        var badTarget = stage.apply(c, reply(reserved, badNames, complete), null);
        assertFalse(badTarget.requiresPlayer());
        assertTrue(badTarget.gaps().getFirst().contains("target"));
        assertEquals(0, ClaimDesk.pendingCount(c.notebook(), c.id(), 1, home));

        for (var invalid : List.of(
                new ProofSources(CHALLENGE, SOLUTION.replace("n = n", "n = 1")),
                new ProofSources(CHALLENGE.replace("identity", "other"), SOLUTION.replace("identity", "other")),
                new ProofSources(CHALLENGE, HEADER + " := by\n"),
                new ProofSources(CHALLENGE, CHALLENGE))) {
            var evidence = stage.apply(c, reply(data(), invalid, complete), null);
            assertTrue(evidence.receipts().isEmpty());
            assertTrue(evidence.gaps().getFirst().contains("声明头"), evidence.gaps().toString());
        }
        var missing = data();
        ((ObjectNode) missing.get("claims").get(0)).remove("evidenceLine");
        var evidence = stage.apply(c, reply(missing, FILES, complete), null);
        assertTrue(evidence.gaps().getFirst().contains("evidenceLine"));
        assertTrue(c.notebook().store().readEvidence(c.id(), CANDIDATE).isEmpty());
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
    }
}
