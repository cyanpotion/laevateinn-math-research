package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class StudioClaimStatusBoundaryTest {
    private static final Path HOME = Path.of(".");
    private static final String PREVIEW = "research/proofs/candidates/v1.json";
    private static final String COMPLETE = "本版全文所有数学结论均已完成形式化证明。";
    private static final String PIN = "请在研究记录中固定本篇 Lean 版本。";
    private static final String MISSING_CHALLENGE = "缺少本篇 lean/Challenge.lean 独立声明。请按目标准备声明和独立的 Solution.lean。";

    @Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void equalCandidateCountsDistinguishExcerptsFromAnAutomaticallyInstalledDraft(@TempDir Path profile) throws Exception {
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Identities", "Check equalities.").id(), "", 1).id();
        var reply = JsonNodeFactory.instance.objectNode().put("status", "INCOMPLETE")
                .put("summary", "已逐条清点，仍待核定。").put("quote", "仍待核定。");
        var gaps = reply.putArray("gaps");
        for (int i = 1; i <= 8; i++) gaps.add("PRIVATE_MODEL_GAP_" + i);
        var data = reply.putObject("data");
        var claims = data.putArray("claims");
        var declarations = JsonNodeFactory.instance.arrayNode();
        var body = new StringBuilder();
        for (int i = 1; i <= 71; i++) {
            String line = "Theorem " + i + ". " + i + " equals " + i + " by reflexivity.";
            body.append(line).append('\n');
            String target = "Example.identity" + i;
            claims.addObject().put("line", i).put("statement", line).put("target", target)
                    .put("premises", "无").put("evidenceLine", i);
            declarations.addObject().put("target", target).put("statement", ": (" + i + " : Nat) = " + i)
                    .put("proof", "rfl");
        }
        book.saveDraft(id, 0, "Identities", body.toString());
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("claims", "请逐项核对。"));
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(4, step);
                assertFalse(search || independent);
                return reply.toString();
            }
        };

        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(4, new ProofStage()), ignored -> { })) {
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            assertEquals(ResearchRun.Action.BLOCK, stopped.history().getLast().action());
            var result = stopped.history().getLast().report();
            // Excerpts alone provide neither a Challenge nor a toolchain lock.
            assertEquals(StepReport.Meaning.BLOCKED, result.meaning());
            assertEquals(13, stopped.gaps().size());
            assertEquals(List.of(MISSING_CHALLENGE, PIN), result.localGaps());
            assertEquals(8, result.unresolved().stream().filter(g -> g.startsWith("PRIVATE_MODEL_GAP_")).count());
            assertTrue(result.receipts().isEmpty());
            assertTrue(book.store().readEvidence(id, PREVIEW).isEmpty());
            String form = ClaimDesk.template(book, id, 1, HOME, profile);
            assertTrue(form.contains("Example.identity71"));
            assertFalse(form.contains("# 全文核定=") || form.contains("# 启用候选="));
            String report = ClaimDesk.report(book, id, 1, HOME, profile);
            assertTrue(report.contains("自动研究待审 71 项"));
            for (String field : List.of("正文摘录", "前提", "证据位置", "建议名称")) {
                assertTrue(report.contains(field), report);
            }
            assertTrue(report.contains("没有 Lean 声明和证明草案"), report);
            assertFalse(report.contains("Example.identity"));
            String materials = StudioLean.report(book, id, LeanToolchains.latest(), profile, HOME);
            assertTrue(materials.contains("71 项正文摘录，尚未核定，未附 Lean 证明草案"), materials);
            assertTrue(materials.contains("尚未登记") && materials.contains("整理结论"), materials);
            assertFalse(materials.contains("已登记 71 项") || materials.contains("请补齐 claims.json"));
            assertFalse(materials.contains("Example.identity") || materials.contains("PRIVATE_MODEL_GAP"));
            assertTrue(book.store().readEvidence(id, "research/claims.json").isEmpty());
            for (String view : List.of(StudioReview.template(stopped), StudioTimeline.report(stopped))) {
                assertTrue(view.contains("固定 Lean") && view.contains("版本锁不会安装工具"), view);
                assertTrue(view.contains("自动研究准备 Challenge") && view.contains("Solution.lean"), view);
                assertFalse(view.contains("「全文核定」改为是"));
                assertFalse(view.contains("启用候选") || view.contains("PRIVATE_MODEL_GAP"));
            }

            LeanToolchains.pinPending(book.store(), id, LeanToolchains.choose("leanprover/lean4:v4.10.0"),
                    LeanToolchains.offline());
            data.set("declarations", declarations);
            gaps.removeAll();
            var next = book.saveRun(id, stopped.extend());
            var incomplete = pilot.start(next, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, incomplete.status());
            assertEquals(ResearchRun.Action.RETRY, incomplete.history().getLast().action());
            var partial = incomplete.history().getLast().report();
            assertEquals(StepReport.Meaning.INCOMPLETE, partial.meaning());
            assertTrue(partial.localGaps().stream().anyMatch(g -> g.contains("尚未明确完成全文形式化")));
            assertTrue(partial.receipts().isEmpty());
            assertTrue(book.store().readEvidence(id, PREVIEW).isEmpty());
            assertTrue(ClaimDesk.report(book, id, 1, HOME, profile).contains("没有 Lean 声明和证明草案"));
            assertFalse(ClaimDesk.template(book, id, 1, HOME, profile).contains("# 启用候选="));

            reply.put("status", "COMPLETE").put("summary", COMPLETE).put("quote", COMPLETE);
            var resumed = book.saveRun(id, incomplete.extend());
            // Stop before any real process can start, regardless of the installed toolchains.
            String previous = System.setProperty(StudioProofSettings.NATIVE_ROOT, profile.resolve("missing-tools").toString());
            ResearchRun preview;
            try {
                preview = pilot.start(resumed, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            } finally {
                if (previous == null) System.clearProperty(StudioProofSettings.NATIVE_ROOT);
                else System.setProperty(StudioProofSettings.NATIVE_ROOT, previous);
            }
            assertEquals(4, preview.step());
            assertEquals(ResearchRun.Status.LIMIT, preview.status());
            assertEquals(ResearchRun.Action.BLOCK, preview.history().getLast().action());
            assertEquals(List.of(StepReport.Check.INVENTORY), preview.history().getLast().report().receipts()
                    .stream().map(StepReport.Receipt::check).toList());
            assertTrue(book.store().readCommittedEvidence(id, PREVIEW, 1024 * 1024).isPresent());
            String installed = StudioLean.report(book, id, LeanToolchains.latest(), profile, HOME);
            assertTrue(installed.contains("已登记 71 项") && installed.contains("暂无可核实的同版结果"), installed);
            assertFalse(installed.contains("未附 Lean 证明草案") || installed.contains("Example.identity"));
            String proposed = ClaimDesk.report(book, id, 1, HOME, profile);
            assertTrue(proposed.contains("自动研究已启用本版候选，共 71 项"), proposed);
            assertTrue(proposed.contains("未记录人工核定"), proposed);
            assertTrue(ClaimDesk.automatic(book, id, 1, profile).isPresent());
            assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
            assertTrue(book.store().readEvidence(id, "lean/Challenge.lean").isPresent());
            assertTrue(book.store().readEvidence(id, "lean/Solution.lean").isPresent());
            for (String view : List.of(StudioReview.template(preview), StudioTimeline.report(preview))) {
                assertFalse(view.contains("「启用候选」改为是") || view.contains("「全文核定」改为是"), view);
                assertFalse(view.contains("PRIVATE_MODEL_GAP"));
            }
        }
    }

    @Test void onlyMatchingUnsavedExcerptsAreCountedInTheLocalSnapshot(@TempDir Path profile) throws Exception {
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Identities", "Check equalities.").id(), "stable").id();
        book.saveDraft(id, "Identities", "Private statement.\nProof.");
        var row = new ClaimDesk.Row("C1", List.of(1), "Private statement.", "Private hypothesis",
                "Private evidence", "Private.target");
        var wrong = new ClaimDesk.Row("C2", List.of(2), "Private mismatch.", "", "", "");
        ClaimDesk.propose(book, id, 1, profile, List.of(row, wrong));
        assertEquals(0, ClaimDesk.pendingCount(book, id, 1, profile));
        ClaimDesk.propose(book, id, 1, profile, List.of(row));
        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        String report = StudioLean.report(reopened, id, LeanToolchains.latest(), profile, HOME);
        assertTrue(report.contains("1 项正文摘录") && report.contains("Lean 证明未重放"), report);
        assertFalse(report.contains("Private") || report.contains(profile.toString()));
        assertFalse(StudioLean.report(reopened, id, LeanToolchains.latest(), profile.resolve("other"))
                .contains("待审候选"));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
        ClaimDesk.save(reopened, id, 1, HOME, profile, ClaimDesk.template(reopened, id, 1, HOME, profile));
        assertFalse(StudioLean.report(reopened, id, LeanToolchains.latest(), profile, HOME).contains("待审候选"));
        reopened.saveDraft(id, "Identities", "Private statement.\nRevised proof.");
        assertEquals(0, ClaimDesk.pendingCount(reopened, id, 2, profile));
        assertTrue(reopened.store().readEvidence(id, "research/claims.json").isEmpty());
    }

    @Test void archivedThreePrerequisiteReportsStillExplainTheManualPreparationOrder() {
        var pending = ResearchRun.start("archived", 4, 1).dispatch("v1", "legacy");
        var gaps = List.of("PRIVATE_MODEL_GAP",
                MISSING_CHALLENGE,
                "请在「整理结论」逐条核对全文与本篇 Lean 声明，逐项处理补项，补齐前提、证据位置和声明名，再将「全文核定」改为是并保存。",
                PIN);
        var report = new StepReport("v1", "仍待核定。", StepReport.Meaning.BLOCKED, "仍待核定。", gaps, List.of(), 3);
        var stopped = pending.finish(pending.pending().id(), report);
        for (String view : List.of(StudioReview.template(stopped), StudioTimeline.report(stopped))) {
            int prepare = view.indexOf("准备 Challenge");
            assertTrue(prepare >= 0 && view.indexOf("「全文核定」改为是") > prepare, view);
            assertFalse(view.contains("启用候选") || view.contains("PRIVATE_MODEL_GAP"));
        }
    }
}
