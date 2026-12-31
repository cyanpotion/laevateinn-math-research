package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofSourceOrderTest {
    private static final Path GAME = Path.of(".");
    private static final String LEMMA = "Lemma 1. Adding zero on the left leaves n unchanged.";
    private static final String COROLLARY = "Corollary 1. Adding one to zero plus n yields n plus one.";
    private static final String BODY = String.join("\n", COROLLARY, "Proof. Apply Lemma 1.", LEMMA, "Proof. By induction.");
    private static final String FIRST = "theorem Trial.zeroLeft (n : Nat) : 0 + n = n := by";
    private static final String NEXT = "theorem Trial.plusOne (n : Nat) : 0 + n + 1 = n + 1 := by";
    private static final String CHALLENGE = FIRST + " sorry\n" + NEXT + " sorry\n";
    private static final String SOLUTION = FIRST + "\n  exact Nat.zero_add n\n" + NEXT + "\n  rw [Trial.zeroLeft]\n";
    @TempDir Path home;
    private Notebook book;
    private String id;

    @BeforeEach void start() throws Exception {
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        book = new Notebook(GAME, home, home.resolve("collection"));
        id = book.start(book.topics().add("Successors", "Check addition.").id(), lock).id();
    }

    private Stage.Context reserve(int edition, ResearchRun ready) throws Exception {
        book.saveDraft(id, "Successors " + edition, BODY);
        String revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ready.reproveIfChanged(revision).dispatch(revision, policy));
        return new Stage.Context(book, GAME, home, run, edition, 70, revision);
    }

    private static Stage.Answer answer(boolean manuscriptOrder) {
        var lemma = JSON.createObjectNode().put("target", "Trial.zeroLeft").put("line", 3)
                .put("statement", LEMMA).put("premises", "n is natural").put("evidenceLine", 4);
        var corollary = JSON.createObjectNode().put("target", "Trial.plusOne").put("line", 1)
                .put("statement", COROLLARY).put("premises", "Lemma 1").put("evidenceLine", 2);
        var data = JSON.createObjectNode();
        data.putArray("claims").add(manuscriptOrder ? corollary : lemma).add(manuscriptOrder ? lemma : corollary);
        return new Stage.Answer(data, "author", false, Instant.now(), Instant.now(), false,
                StepReport.Meaning.COMPLETE, List.of(), new ProofSources(CHALLENGE, SOLUTION));
    }

    @Test void orderIsResolvedBeforeInstallationWithoutRenumberingOrEarningAReceipt() throws Exception {
        var c = reserve(1, ResearchRun.start(id, 4));
        var answer = answer(true);
        var pending = new ProofStage().apply(c, answer, null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());
        var review = ClaimDesk.activateAutomatic(book, id, 1, home).orElseThrow();
        assertEquals(ProofStage.candidates(c, answer.data().get("claims")).reversed(), review.rows());
        var inventory = ProofStageInventory.read(c, review, "unverified", true);
        assertEquals(List.of("V1C2", "V1C1"), inventory.claims().stream().map(Formalization.Claim::id).toList());
        assertArrayEquals(CHALLENGE.getBytes(UTF_8), book.store().readCommittedEvidence(id, "lean/Challenge.lean").orElseThrow());
        assertArrayEquals(SOLUTION.getBytes(UTF_8), book.store().readCommittedEvidence(id, "lean/Solution.lean").orElseThrow());
        var config = JSON.readTree(book.store().readCommittedEvidence(id, "lean/comparator.json").orElseThrow());
        assertEquals(JSON.valueToTree(List.of("Trial.zeroLeft", "Trial.plusOne")), config.path("theorem_names"));
        assertFalse(ProofStage.current(c));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeChecksResolveEachClaimAndRetainTheMappingWhenARevisionChangesOnlyListOrder() throws Exception {
        String property = "laevateinn.proof.nativeRoot";
        String prior = System.setProperty(property, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var c = reserve(1, ResearchRun.start(id, 4));
            var evidence = new ProofStage().applyAutomatic(c, answer(true), List.of());
            assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
            var locations = JSON.readTree(ProofStage.materialForCheck(c).locations());
            assertEquals("V1C2", locations.at("/0/id").textValue());
            assertEquals("Trial.zeroLeft", locations.at("/0/target").textValue());
            assertEquals(3, locations.at("/0/lines/0").intValue());
            assertEquals(4, locations.at("/0/evidenceLine").intValue());
            assertEquals("V1C1", locations.at("/1/id").textValue());
            assertEquals(2, locations.at("/1/evidenceLine").intValue());

            String summary = "本版全文所有数学结论均已完成形式化证明。";
            var report = new StepReport(c.revision(), summary, StepReport.Meaning.COMPLETE, summary,
                    List.of(), evidence.receipts());
            var ready = book.saveRun(id, c.run().finish(c.run().pending().id(), c.revision(), report));
            var revision = reserve(2, ready);
            var stage = new ProofStage((_, _) -> fail("the original observations are still valid"));
            var reused = stage.applyAutomatic(revision, answer(false), List.of());
            assertTrue(reused.gaps().isEmpty(), reused.gaps()::toString);
            var checked = ProofStage.currentResult(revision).orElseThrow();
            assertTrue(checked.passed() && checked.reused());
            var current = JSON.readTree(ProofStage.materialForCheck(revision).locations());
            assertEquals("V2C1", current.at("/0/id").textValue());
            assertEquals("Trial.zeroLeft", current.at("/0/target").textValue());
            assertEquals(4, current.at("/0/evidenceLine").intValue());
        } finally {
            if (prior == null) System.clearProperty(property);
            else System.setProperty(property, prior);
        }
    }
}
