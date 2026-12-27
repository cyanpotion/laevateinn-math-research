package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in acceptance with a trusted local toolchain and a disposable, entirely synthetic paper. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class NativeProofStageTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final Path GAME = Path.of(".");
    private static final String TARGET = "Example.sum";
    private static final String PROPOSAL = """
            {"claims":[{"line":1,"statement":"Theorem 1. Two plus two equals four.",
                        "target":"Example.sum","premises":"无","evidenceLine":2}],
             "declarations":[{"target":"Example.sum","statement":": (2 : Nat) + 2 = 4","proof":"rfl"}]}
            """;

    @Test void approvedDraftEarnsDurableLocalReceiptsOnlyForTheseExactBytes(@TempDir Path temp) throws Exception {
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        assertTrue(tools.isAbsolute() && Files.isDirectory(tools.resolve("bin")), "请指定可信的原生 Lean 工具链绝对根目录");
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        Path profile = temp.resolve("profile"), papers = temp.resolve("researches");
        var book = new Notebook(GAME, profile, papers);
        var paper = book.start(book.topics().add("Arithmetic", "What is two plus two?").id(), lock);
        String id = paper.id();
        book.saveDraft(id, "Arithmetic", "Theorem 1. Two plus two equals four.\nProof. Reduce addition twice.");
        String revision = Stage.revisionOf(book, id);
        String policy = new RuleLoader(GAME.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        var data = JSON.readTree(PROPOSAL);
        var expected = ProofDraft.assemble(List.of(TARGET), data.get("declarations")).files();
        var stage = new ProofStage();
        var pending = stage.apply(context, new Stage.Answer(data, "proposal", false), null);
        assertTrue(pending.requiresPlayer(), pending.gaps().toString());
        assertTrue(pending.receipts().isEmpty());
        String form = ClaimDesk.template(book, id, 1, GAME, profile)
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(book, id, 1, GAME, profile, form);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
        for (var file : expected.entrySet()) {
            assertArrayEquals(file.getValue(), book.store().readEvidence(id, file.getKey()).orElseThrow());
        }
        assertFalse(ProofStage.current(context));

        Stage.Evidence verified;
        String previous = System.setProperty(NATIVE_ROOT, tools.toString());
        try {
            var answer = new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false);
            verified = stage.apply(context, answer, null);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
        assertTrue(verified.gaps().isEmpty(), verified.gaps().toString());
        assertFalse(verified.requiresPlayer());
        assertEquals(Set.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS),
                verified.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        String conclusion = "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(verified.revision(), conclusion, StepReport.Meaning.COMPLETE,
                conclusion, verified.gaps(), verified.receipts());
        book.saveRun(id, run.finish(run.pending().id(), report));

        var reopened = new Notebook(GAME, profile, papers);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(5, saved.step());
        assertEquals(report, saved.history().getLast().report());
        var restored = new Stage.Context(reopened, GAME, profile, saved, 1, 70, Stage.revisionOf(reopened, id));
        assertTrue(ProofStage.current(restored));
        var summary = ProofStage.currentSummary(restored).orElseThrow();
        assertTrue(summary.contains("两项同时通过 1/1") && summary.contains("未隔离") && summary.contains("官方核验未执行"));
        assertFalse(summary.contains(tools.toString()) || summary.contains(TARGET));
        var receipts = saved.history().getLast().report().receipts().stream()
                .collect(Collectors.toMap(StepReport.Receipt::check, receipt -> receipt));
        var receipt = receipts.get(StepReport.Check.LOCAL_PROOFS);
        assertTrue(receipt.location().matches("sha256:[0-9a-f]{64}"));
        String archive = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var store = reopened.store();
        byte[] bytes = store.readEvidence(id, archive).orElseThrow();
        assertEquals("sha256:" + hash(bytes), receipt.location());
        var replay = JSON.readValue(bytes, Formalization.Replay.class);
        assertEquals(revision, replay.revision());
        assertEquals(receipt.source(), replay.session());
        assertEquals("sha256:" + replay.inventorySha256(), receipts.get(StepReport.Check.INVENTORY).location());
        assertEquals(Set.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).collect(Collectors.toSet()));
        for (var observed : replay.runs()) {
            assertTrue(observed.local());
            assertFalse(observed.isolated());
            assertEquals(File.separatorChar == '\\' ? "Windows" : "Linux", observed.platform());
            assertTrue(observed.cleanBuild());
            assertEquals(0, observed.exitCode());
            assertFalse(observed.timedOut());
            assertEquals(lock, observed.inputs().toolchain());
            assertEquals(hash(expected.get("lean/lake-manifest.json")), observed.inputs().manifestSha256());
            assertEquals(observed.tool() == Formalization.Tool.LEAN ? "" : hash(expected.get("lean/comparator.json")),
                    observed.inputs().configSha256());
            assertEquals(hash(expected.get("lean/Challenge.lean")), observed.inputs().challengeSha256());
            assertEquals(hash(expected.get("lean/Solution.lean")), observed.inputs().solutionSha256());
            assertEquals(List.of(TARGET), observed.targets().stream().map(Formalization.Target::target).toList());
        }

        byte[] solution = expected.get("lean/Solution.lean");
        store.saveEvidence(id, "lean/Solution.lean", new String(solution, UTF_8).replace("rfl", "decide").getBytes(UTF_8));
        assertFalse(ProofStage.current(restored));
        store.saveEvidence(id, "lean/Solution.lean", solution);
        assertTrue(ProofStage.current(restored));
        store.saveEvidence(id, archive, (new String(bytes, UTF_8) + "\n").getBytes(UTF_8));
        assertFalse(ProofStage.current(restored));
    }
}
