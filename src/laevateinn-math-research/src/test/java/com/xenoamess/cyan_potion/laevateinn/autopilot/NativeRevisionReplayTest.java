package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.key;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class NativeRevisionReplayTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final Path GAME = Path.of(".");
    private static final String TARGET = "Example.identity";
    private static final String TITLE = "Reflexivity";
    private static final String ORIGINAL = "Theorem 1. One equals one.";
    private static final String GENERAL = "Theorem 1. Every natural number equals itself.";
    private static final String OLD_STATEMENT = ": (1 : Nat) = 1";
    private static final String NEW_STATEMENT = "(n : Nat) : n = n";

    @Test void changingTheStatementUnderTheSameNameRequiresFreshApprovalAndReplay(@TempDir Path temp)
            throws Exception {
        Path profile = temp.resolve("profile"), papers = temp.resolve("researches");
        var book = new Notebook(GAME, profile, papers);
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        var id = book.start(book.topics().add(TITLE, "What does reflexivity say?").id(), lock).id();
        book.saveDraft(id, TITLE, ORIGINAL + "\nProof. By reflexivity.");
        var first = reserve(book, profile, ResearchRun.start(id, 4));
        var stage = new ProofStage();
        var answer = new Stage.Answer(proposal(ORIGINAL, OLD_STATEMENT), "proposal", false);
        var pending = stage.apply(first, answer, null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        approve(first, ORIGINAL);

        String previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var confirmed = new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false);
            var verified = stage.apply(first, confirmed, null);
            assertTrue(verified.gaps().isEmpty(), verified.gaps()::toString);
            assertEquals(Set.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS),
                    verified.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
            var reviewing = reserve(book, profile, finish(first, verified));
            assertEquals(5, reviewing.run().step());
            assertTrue(ProofStage.current(reviewing));
            var original = replay(reviewing, OLD_STATEMENT);
            var challenge = book.store().readEvidence(id, "lean/Challenge.lean").orElseThrow();

            // Exercise the post-save review path without requiring TeX or a scoring service.
            book.saveDraft(id, TITLE, GENERAL + "\nProof. By reflexivity.");
            var revised = new Stage.Context(book, GAME, profile, reviewing.run(), 2, 70, Stage.revisionOf(book, id));
            assertNotEquals(reviewing.revision(), revised.revision());
            assertFalse(ProofStage.current(reviewing));
            assertFalse(ProofStage.current(revised));
            var draft = JSON.createObjectNode().put("rulesVersion", ReviewStage.proofRules(revised).digest());
            draft.set("data", proposal(GENERAL, NEW_STATEMENT));
            var edit = ReviewStage.revisedEvidence(revised, draft, "已修改定理。");
            assertFalse(edit.requiresPlayer());
            assertTrue(edit.gaps().contains(ResearchRun.REVISION_PROOF_GAP));
            assertTrue(edit.receipts().isEmpty());
            assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
            assertTrue(ClaimDesk.automatic(book, id, 2, profile).isEmpty());
            assertArrayEquals(challenge, book.store().readEvidence(id, "lean/Challenge.lean").orElseThrow());
            // Review routes the edit back to step four. The original proof was activated
            // manually, so replay must wait there for fresh approval of its replacement.
            var routed = finish(reviewing, edit);
            assertEquals(ResearchRun.Status.READY, routed.status());
            assertEquals(4, routed.step());
            assertEquals(first.run().pending().number(), routed.used());
            var rechecking = reserve(book, profile, routed);
            assertEquals(5, rechecking.run().proofRevisionStep());
            var waiting = ProofStage.recheck(rechecking);
            assertTrue(waiting.requiresPlayer(), waiting.gaps()::toString);
            assertTrue(waiting.receipts().isEmpty());
            var blocked = finish(rechecking, waiting);
            assertEquals(ResearchRun.Status.BLOCKED, blocked.status());
            var resumed = reserve(book, profile, blocked.recover());
            var gaps = new ArrayList<String>();
            assertFalse(ReviewStage.proofs(resumed, gaps));
            assertFalse(gaps.isEmpty());
            approve(resumed, GENERAL);
            assertFalse(ProofStage.current(resumed));
            var renewed = stage.apply(resumed, confirmed, null);
            assertTrue(renewed.gaps().isEmpty(), renewed.gaps()::toString);
            var returned = reserve(book, profile, finish(resumed, renewed));
            assertEquals(5, returned.run().step());
            assertEquals(reviewing.run().pending().number(), returned.run().used());
            assertTrue(ProofStage.current(returned));
            gaps.clear();
            assertTrue(ReviewStage.proofs(returned, gaps), gaps::toString);
            var updated = replay(returned, NEW_STATEMENT);
            assertNotEquals(original.session(), updated.session());
            assertNotEquals(original.inventorySha256(), updated.inventorySha256());

            var reopened = new Notebook(GAME, profile, papers);
            var restored = new Stage.Context(reopened, GAME, profile, reopened.run(id).orElseThrow(),
                    2, 70, Stage.revisionOf(reopened, id));
            assertEquals(updated, replay(restored, NEW_STATEMENT));
            var summary = ProofStage.currentSummary(restored).orElseThrow();
            assertTrue(summary.contains("两项同时通过 1/1") && summary.contains("未隔离") && summary.contains("官方核验未执行"));
            assertFalse(ProofStage.current(reviewing));
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private static ObjectNode proposal(String statement, String lean) {
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("line", 1).put("statement", statement)
                .put("target", TARGET).put("premises", "无").put("evidenceLine", 2);
        data.putArray("declarations").addObject().put("target", TARGET).put("statement", lean).put("proof", "rfl");
        return data;
    }

    private static void approve(Stage.Context c, String statement) throws IOException {
        String form = ClaimDesk.template(c.notebook(), c.id(), c.edition(), GAME, c.profile());
        assertTrue(form.contains(statement) && form.contains("启用候选=否"));
        ClaimDesk.save(c.notebook(), c.id(), c.edition(), GAME, c.profile(),
                form.replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是"));
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), c.edition(), c.profile()).isPresent());
    }

    private static Stage.Context reserve(Notebook book, Path profile, ResearchRun ready) throws IOException {
        String id = ready.id();
        String digest = RuleLoader.selected(GAME, profile).snapshot(ready.step(), RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ready.dispatch(Stage.revisionOf(book, id), digest));
        return new Stage.Context(book, GAME, profile, run, book.store().open(id).versions().size(),
                70, run.pending().revision());
    }

    private static ResearchRun finish(Stage.Context c, Stage.Evidence evidence) throws IOException {
        var meaning = evidence.requiresPlayer() ? StepReport.Meaning.BLOCKED : StepReport.Meaning.COMPLETE;
        String answer = evidence.requiresPlayer() ? "新版等待核定"
                : c.run().step() == 5 ? "已修改定理。" : "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(evidence.revision(), answer, meaning, answer,
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        return c.run().finish(c.run().pending().id(), c.currentRevision(), report);
    }

    private static Formalization.Replay replay(Stage.Context c, String statement) throws IOException {
        var pin = JSON.readTree(ProfileFiles.read(c.profile(), "proof-checks", key(c) + ".json", 4096).orElseThrow());
        String digest = pin.get("replay").textValue();
        var store = c.notebook().store();
        var bytes = store.readEvidence(c.id(), "research/proofs/" + digest + ".json").orElseThrow();
        assertEquals(digest, hash(bytes));
        var replay = JSON.readValue(bytes, Formalization.Replay.class);
        assertEquals(c.revision(), replay.revision());
        assertEquals(Set.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).collect(Collectors.toSet()));
        var challenge = hash(store.readEvidence(c.id(), "lean/Challenge.lean").orElseThrow());
        var header = hash(("theorem " + TARGET + " " + statement).getBytes(UTF_8));
        for (var run : replay.runs()) {
            assertEquals(challenge, run.inputs().challengeSha256());
            assertEquals(List.of(TARGET), run.targets().stream().map(Formalization.Target::target).toList());
            assertEquals(header, run.targets().getFirst().statementSha256());
        }
        return replay;
    }
}
