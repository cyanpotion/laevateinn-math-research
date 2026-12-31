package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.AutomaticLeanTrial;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ProofRevisionTest {
    private static final Path GAME = Path.of(".");
    private static final String CLAIM = "Theorem 1. Every natural number equals itself.";
    private static final String BODY = CLAIM + "\nProof. This follows by reflexivity [1].\n"
            + "This concludes the proof.\n# References\n[1] Identity, 2020. https://example.org/one";
    private static final String TARGET = "Identity.reflNat";
    private static final String HEADER = "theorem " + TARGET + " (n : Nat) : n = n := by";
    private static final String SOLUTION = HEADER + "\n  rfl\n";
    @TempDir Path home;

    @Test void changingAPremiseOrDependencyInvalidatesTheGeneratedRegisterEvenWhenTheReviewOmitsEdges()
            throws Exception {
        var first = new ClaimDesk.Row("V1C1", List.of(1), CLAIM, "无", "正文第 2 行", TARGET);
        var second = new ClaimDesk.Row("V1C2", List.of(3), "A consequence.", "All naturals", "正文第 4 行",
                "Identity.corollary");
        var rows = List.of(first, second);
        String source = "1".repeat(64), challenge = "2".repeat(64);
        var review = new ClaimDesk.Review(challenge, rows, List.of(), "", "auto:one");
        var base = rows.stream().map(row -> new KnowledgeIndex.Claim(row.id(), row.target(), "", row.statement(),
                row == first ? List.of() : List.of(row.premises()), KnowledgeIndex.Status.UNCHECKED, "", List.of(),
                List.of("L" + row.lines().getFirst()), new KnowledgeIndex.Evidence("lean/Challenge.lean",
                "本版声明由模型提交", challenge), List.of())).toList();
        var ledger = new KnowledgeIndex.Manuscript("paper", 1, source, base);
        var registration = ProofStageInventory.hash(JSON.writeValueAsBytes(ledger));
        var inventory = new Formalization.Inventory("old", "session", registration, Map.of("main.tex", source),
                true, List.of(), List.of());
        assertTrue(ProofStageInventory.generated("paper", 1, source, review, inventory));
        for (boolean dependency : List.of(false, true)) {
            var altered = new ClaimDesk.Row(second.id(), second.lines(), second.statement(),
                    dependency ? second.premises() : "Positive naturals", second.evidence(), second.target(),
                    dependency ? List.of(first.id()) : List.of());
            var changed = new ClaimDesk.Review(challenge, List.of(first, altered), List.of(), "", "auto:one");
            if (dependency) assertArrayEquals(JSON.writeValueAsBytes(review), JSON.writeValueAsBytes(changed));
            assertFalse(ProofStageInventory.generated("paper", 1, source, changed, inventory));
        }
    }

    @Test void aProofMayContinueBeyondItsRegisteredStartingLine() {
        var rows = List.of(new ClaimDesk.Row("V1C1", List.of(1), CLAIM, "无", "正文第 2 行", TARGET));
        String changed = BODY.replace("/one", "/two");
        assertTrue(ProofRevision.sameBody(BODY, changed, rows));
        for (String edit : List.of(BODY.replace("Every", "Some"), BODY.replace("reflexivity", "symmetry"),
                BODY.replace("concludes", "contradicts"), BODY.replace("[1].", "[2]."),
                BODY.replace("Identity,", "Another work,"), BODY + "\n# Appendix\nAnother theorem."))
            assertFalse(ProofRevision.sameBody(BODY, edit, rows));
        assertFalse(ProofRevision.sameBody(BODY, changed, List.of(
                new ClaimDesk.Row("V1C1", List.of(1), CLAIM, "无", "正文第 5 行", TARGET))));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void realLocalObservationsRetainTheirOriginAcrossRevisions(boolean sources) throws Exception {
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        if (sources) org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar == '\\'
                && lock.equals("leanprover/lean4:v4.37.1"), "Windows isolated source trial requires Lean 4.37.1");
        String property = "laevateinn.proof.nativeRoot";
        String previous = System.setProperty(property, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var profile = home.resolve("profile");
            var book = new Notebook(GAME, profile, home.resolve("collection"));
            String id = book.start(book.topics().add("Identity", "Check equality.").id(), lock).id();
            var ready = ResearchRun.start(id, 4);
            String original = "";
            var reuseOnly = new ProofStage((_, _) -> fail("unchanged local evidence was re-executed"));
            for (int edition = 1; edition <= 3; edition++) {
                book.saveDraft(id, "Identity " + edition, BODY.replace("/one", "/" + edition));
                String revision = Stage.revisionOf(book, id);
                String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
                var pending = book.saveRun(id, ready.reproveIfChanged(revision).dispatch(revision, policy));
                var c = new Stage.Context(book, GAME, profile, pending, edition, 70, revision);
                var stage = edition == 1 ? new ProofStage() : reuseOnly;
                var trial = sources ? AutomaticLeanTrial.prepare(profile, book.store().open(id).directory(), SOLUTION) : null;
                if (sources) assertTrue(trial.result().clean(), trial.result()::feedback);
                var evidence = stage.applyAutomatic(c, answer(sources), List.of(), trial);
                assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
                assertEquals(List.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS),
                        evidence.receipts().stream().map(StepReport.Receipt::check).toList());
                assertTrue(evidence.receipts().stream().allMatch(r -> revision.equals(r.revision())));
                var material = ProofStage.materialForCheck(c);
                var execution = JSON.readTree(material.execution());
                assertEquals("V" + edition + "C1", execution.at("/runs/0/targets/0/id").textValue());
                if (edition == 1) {
                    original = evidence.receipts().getLast().location().substring("sha256:".length());
                    assertFalse(execution.has("reusedFrom"));
                } else {
                    assertEquals(original, execution.path("reusedFrom").textValue());
                    assertNotEquals("sha256:" + original, evidence.receipts().getLast().location());
                }
                if (edition == 3) {
                    Files.delete(book.store().open(id).directory().resolve("research/proofs/" + original + ".json"));
                    assertFalse(ProofStage.current(c));
                } else {
                    String answer = "本版全文所有数学结论均已完成形式化证明。";
                    var report = new StepReport(revision, answer, StepReport.Meaning.COMPLETE, answer,
                            List.of(), evidence.receipts());
                    ready = book.saveRun(id, pending.finish(pending.pending().id(), revision, report));
                    assertEquals(5, ready.step(), ready.gaps()::toString);
                }
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private static Stage.Answer answer(boolean sources) {
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("line", 1).put("statement", CLAIM).put("target", TARGET)
                .put("premises", "无").put("evidenceLine", 2);
        if (!sources) data.putArray("declarations").addObject().put("target", TARGET)
                .put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        return new Stage.Answer(data, "test", false, Instant.now(), Instant.now(), false, StepReport.Meaning.COMPLETE,
                List.of(), sources ? new ProofSources(HEADER + " sorry\n", SOLUTION) : null);
    }
}
