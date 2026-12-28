package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

class WordReplayLifecycleTest {
    private static final Path GAME = Path.of(".");
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final String CLAIM = "The only word of distance zero is the empty word.";
    private static final String RULE = "Each letter has length one or two.";
    private static final ProofDraft.Declaration ROW = new ProofDraft.Declaration("Words.empty",
            "(n : Nat) (h : n = 0) : List.length (Prod.snd (MathCoreV1.words n)) = 1 ∧ "
                    + "Prod.snd (MathCoreV1.words n) = List.cons List.nil List.nil",
            "rw [h]\nexact And.intro rfl rfl");

    private static Stage.Context approved(Path base, boolean together) throws Exception {
        var profile = base.resolve("profile");
        var book = new Notebook(GAME, profile, base.resolve("collection"));
        var topic = book.topics().add("Distance zero", "Count words at the origin.");
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(topic.id(), lock).id();
        book.saveDraft(id, "Distance zero", RULE + "\n" + CLAIM + "\nEvery nonempty word has positive distance.");
        var digest = RuleLoader.selected(GAME, profile).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, digest));
        var c = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("target", ROW.target()).put("statement", CLAIM)
                .put("line", 2).put("premises", RULE).put("evidenceLine", 3);
        data.set("declarations", JSON.valueToTree(List.of(ROW)));
        var pending = new ProofStage().apply(c, new Stage.Answer(data, "proposal", false), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        var form = ClaimDesk.template(book, id, 1, GAME, profile);
        form = form.replace("启用候选=否", "启用候选=是");
        if (!together) {
            ClaimDesk.save(book, id, 1, GAME, profile, form);
            form = ClaimDesk.template(book, id, 1, GAME, profile);
        }
        ClaimDesk.save(book, id, 1, GAME, profile, form.replace("全文核定=否", "全文核定=是"));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
        return c;
    }

    private static Stage.Context copy(Stage.Context c, Path destination) throws Exception {
        Path base = c.profile().getParent();
        try (var files = Files.walk(base)) {
            for (Path source : files.toList()) {
                var target = destination.resolve(base.relativize(source));
                if (Files.isDirectory(source)) Files.createDirectories(target);
                else Files.copy(source, target);
            }
        }
        Path profile = destination.resolve("profile");
        var book = new Notebook(GAME, profile, destination.resolve("collection"));
        return new Stage.Context(book, GAME, profile, book.run(c.id()).orElseThrow(), 1, 70,
                Stage.revisionOf(book, c.id()));
    }

    private static void replaceCandidate(Stage.Context c) throws Exception {
        // Keep both installed modules and the claim header intact. Only the proposed proof changes.
        var store = c.notebook().store();
        var data = JSON.readTree(store.readEvidence(c.id(), CANDIDATE).orElseThrow());
        ((ObjectNode) data.at("/declarations/0")).put("proof", "rw [h]\nconstructor\nrfl\nrfl");
        store.saveEvidence(c.id(), CANDIDATE, JSON.writeValueAsBytes(data));
    }

    @Test void approvingLaterAlsoBindsTheCandidateWithoutTransferringWriteAccess(@TempDir Path root)
            throws Exception {
        var c = approved(root.resolve("source"), false);
        var moved = copy(c, root.resolve("copy"));
        assertTrue(ClaimDesk.reviewed(moved.notebook(), moved.id(), 1, moved.profile()).isPresent());
        replaceCandidate(moved);
        assertTrue(ClaimDesk.reviewed(moved.notebook(), moved.id(), 1, moved.profile()).isEmpty());
        var form = ClaimDesk.template(moved.notebook(), moved.id(), 1, GAME, moved.profile());
        assertFalse(form.contains("# 启用候选="));
        assertFalse(form.contains("# 全文核定=否 "));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, c.profile()).isPresent());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void movingTheCollectionCannotReviveAnObsoleteReplay(@TempDir Path root) throws Exception {
        var c = approved(root.resolve("source"), true);
        var previous = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var answer = new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false);
            var result = new ProofStage().apply(c, answer, null);
            assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        } finally {
            if (previous == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, previous);
        }
        assertTrue(ProofStage.current(c));
        var clean = copy(c, root.resolve("clean"));
        assertTrue(ProofStage.current(clean));
        replaceCandidate(c);
        assertFalse(ProofStage.current(c));
        var moved = copy(c, root.resolve("changed"));
        assertFalse(ProofStage.current(moved));
        assertTrue(ClaimDesk.reviewed(moved.notebook(), moved.id(), 1, moved.profile()).isEmpty());
        assertTrue(ProofStage.current(clean));
    }
}
