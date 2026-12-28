package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofStageInventoryOrderTest {
    private static final Path GAME = Path.of(".");
    // Deliberately put A before B in the files but after it alphabetically and on the form.
    private static final String A = "Example.zeta";
    private static final String B = "Example.alpha";
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    @TempDir Path root;

    private Stage.Context paper() throws IOException {
        var book = new Notebook(GAME, root.resolve("profile"), root.resolve("researches"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Two identities", "Check two identities.").id(), lock).id();
        book.saveDraft(id, "Two identities", "Theorem 1. One equals one.\nTheorem 2. Two equals two.\nProof. Reflexivity.");
        String revision = Stage.revisionOf(book, id);
        String policy = new RuleLoader(GAME.resolve("math_research_public"))
                .snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, GAME, root.resolve("profile"), run, 1, 70, revision);
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", A).put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        declarations.addObject().put("target", B).put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
        var draft = ProofDraft.assemble(List.of(A, B), declarations);
        for (var file : draft.files().entrySet()) book.store().saveEvidence(id, file.getKey(), file.getValue());
        var form = ClaimDesk.template(book, id, 1, GAME, context.profile()).lines()
                .filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("# 全文核定=否", "# 全文核定=是") + "\n"
                + "C2｜2｜Theorem 2. Two equals two.｜无｜｜Proof｜" + B + "\n"
                + "C1｜1｜Theorem 1. One equals one.｜无｜｜Proof｜" + A + "\n";
        ClaimDesk.save(book, id, 1, GAME, context.profile(), form);
        return context;
    }

    private static ClaimDesk.Review reviewed(Stage.Context context) throws IOException {
        return ClaimDesk.reviewed(context.notebook(), context.id(), 1, context.profile()).orElseThrow();
    }

    @Test void aSingleLongRegisteredPremiseSurvivesInventoryReadback() throws IOException {
        var claim = new KnowledgeIndex.Claim("C1", A, "", "An identity.", List.of("p".repeat(21_000_000)),
                KnowledgeIndex.Status.UNCHECKED, "", List.of(), List.of("L1"),
                new KnowledgeIndex.Evidence("lean/Challenge.lean", "Review", "1".repeat(64)), List.of());
        var inventory = new KnowledgeIndex.Manuscript("paper", 1, "2".repeat(64), List.of(claim));
        var restored = JSON.readValue(JSON.writeValueAsBytes(inventory), KnowledgeIndex.Manuscript.class);
        assertTrue(inventory.equals(restored), "Registration changed while reopening a long premise");
    }

    @Test void auditFollowsChallengeWithoutReorderingThePlayersRowsOrChangingTheirIds() throws IOException {
        var c = paper();
        var review = reviewed(c);
        assertEquals(List.of(B, A), review.rows().stream().map(ClaimDesk.Row::target).toList());
        var inventory = read(c, review, "order", true);
        assertEquals(List.of(
                new Formalization.Claim("C1", A, hash(("theorem " + A + " : (1 : Nat) = 1").getBytes(UTF_8)), true),
                new Formalization.Claim("C2", B, hash(("theorem " + B + " : (2 : Nat) = 2").getBytes(UTF_8)), true)),
                inventory.claims());
        var saved = c.notebook().store().readEvidence(c.id(), CLAIMS).orElseThrow();
        var register = JSON.readValue(saved, KnowledgeIndex.Manuscript.class);
        assertEquals(List.of(B, A), register.claims().stream().map(KnowledgeIndex.Claim::target).toList());
        assertEquals(inventory, read(c, reviewed(c), "order", false));
    }

    @Test void missingExtraOrDuplicateTargetsAndIdsNeverWriteARegistration() throws IOException {
        var c = paper();
        var review = reviewed(c);
        var b = review.rows().getFirst();
        var a = review.rows().getLast();
        var duplicateTarget = new ClaimDesk.Row("C3", List.of(2), b.statement(), "无", "Proof", B);
        var duplicateId = new ClaimDesk.Row(a.id(), List.of(2), b.statement(), "无", "Proof", B);
        var extra = new ClaimDesk.Row("C3", List.of(2), b.statement(), "无", "Proof", "Example.extra");
        for (var invalid : List.of(List.of(b), List.of(b, duplicateTarget), List.of(b, duplicateTarget, a),
                List.of(a, duplicateId), List.of(b, a, extra))) {
            var mismatch = new ClaimDesk.Review(review.challengeSha256(), invalid, review.excluded(),
                    review.exceptionsDigest(), review.approvalSha256());
            assertThrows(IOException.class, () -> read(c, mismatch, "mismatch", true));
            assertTrue(c.notebook().store().readEvidence(c.id(), CLAIMS).isEmpty());
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void independentReviewBindsAllRegisteredLocationsToExecutedTargetsWithoutSharingNotes() throws Exception {
        var c = paper();
        String form = ClaimDesk.template(c.notebook(), c.id(), 1, GAME, c.profile())
                .replace("# 全文核定=否", "# 全文核定=是")
                .replace("C2｜2｜", "C2｜2,3｜")
                .replace("｜Proof｜" + B, "｜正文第 3 行｜" + B)
                .replace("｜Proof｜" + A, "｜正文第 3 行 PRIVATE_NOTE｜" + A);
        ClaimDesk.save(c.notebook(), c.id(), 1, GAME, c.profile(), form);
        String prior = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var result = ProofStage.recheck(c);
            assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        } finally {
            if (prior == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, prior);
        }
        var material = ProofStage.materialForCheck(c);
        String mappings = material.context().lines().filter(line -> line.startsWith("[")).findFirst().orElseThrow();
        assertEquals(JSON.readTree("""
                [{"id":"C1","target":"Example.zeta","lines":[1]},
                 {"id":"C2","target":"Example.alpha","lines":[2,3],"evidenceLine":3}]
                """), JSON.readTree(mappings));
        assertFalse(material.context().contains("PRIVATE_NOTE"));
        assertFalse(material.context().contains(reviewed(c).approvalSha256()));
        assertFalse(material.execution().contains("PRIVATE_NOTE"));
        assertTrue(material.context().contains("Challenge.lean"));
        assertTrue(material.context().contains("Solution.lean"));
        var peer = ProofStage.forPeerReview(c);
        assertEquals(material, peer);
        assertEquals(1, peer.edition());
        assertEquals(2, peer.targets());
        assertEquals(c.revision(), peer.revision());
        assertEquals(Set.of("claims.json", "execution.json", "Solution.lean", "Challenge.lean"),
                peer.documents().keySet());
        assertEquals(mappings, peer.documents().get("claims.json"));
        assertEquals(material.execution(), peer.documents().get("execution.json"));
        assertTrue(peer.instructions().contains("outputRef 和 targetsRef"));
        assertTrue(peer.instructions().contains("research_tools.read_evidence"));
        for (String text : peer.documents().values()) assertFalse(text.contains("PRIVATE_NOTE"));

        String changed = ClaimDesk.template(c.notebook(), c.id(), 1, GAME, c.profile())
                .replace("# 全文核定=否", "# 全文核定=是").replace("C2｜2,3｜", "C2｜2｜");
        ClaimDesk.save(c.notebook(), c.id(), 1, GAME, c.profile(), changed);
        assertThrows(IOException.class, () -> ProofStage.materialForCheck(c));
        assertNull(ProofStage.forPeerReview(c));
        assertEquals(mappings, peer.documents().get("claims.json"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void reversedPlayerListPassesNativeInputReconstructionAndBothLocalChecks() throws Exception {
        var c = paper();
        var inventory = read(c, reviewed(c), "native-order", true);
        String prior = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verifyForProfile(c.profile(), c.notebook().store().open(c.id()).directory(),
                    inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(Set.of("C1", "C2"), outcome.result().both());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            for (var run : replay.runs()) {
                assertEquals(List.of(A, B), run.targets().stream().map(Formalization.Target::target).toList());
                assertEquals(List.of("C1", "C2"), run.targets().stream().map(Formalization.Target::id).toList());
            }
        } finally {
            if (prior == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, prior);
        }
    }
}
