package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.claims.InterruptedProofInstall;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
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
        return start(home);
    }

    private Stage.Context start(Path profile) throws Exception {
        var book = new Notebook(GAME, profile, home.resolve("collection"));
        String id = book.start(book.topics().add("Identity", "Check equality.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identity", STATEMENT + "\nProof. By reflexivity.");
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        return new Stage.Context(book, GAME, profile, run, 1, 70, revision);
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void incompleteFollowupResumesOnlyAnInterruptedAutomaticInstall(boolean automatic) throws Exception {
        var c = start();
        var candidate = stage.apply(c, reply(data(), FILES, StepReport.Meaning.COMPLETE), null);
        assertTrue(candidate.requiresPlayer());
        InterruptedProofInstall.begin(c.notebook(), c.id(), home, automatic);
        var book = new Notebook(GAME, home, home.resolve("collection"));
        assertTrue(ClaimDesk.automatic(book, c.id(), 1, home).isEmpty());
        var reopened = new Stage.Context(book, GAME, home, c.run(), 1, 70, c.revision());
        var retry = stage.applyAutomatic(reopened,
                reply(data(), FILES, StepReport.Meaning.INCOMPLETE), List.of());
        assertEquals(!automatic, retry.requiresPlayer(), retry.gaps().toString());
        assertTrue(retry.receipts().isEmpty());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, home).isEmpty());
        assertEquals(automatic, ClaimDesk.automatic(book, c.id(), 1, home).isPresent());
        assertEquals(SOLUTION, new String(book.store().readCommittedEvidence(c.id(), "lean/Solution.lean")
                .orElseThrow(), UTF_8));
    }

    @Test void onlyUnfinishedWorkWithActualFilesMayDeferTheInventory() throws Exception {
        var c = start();
        var empty = JSON.createObjectNode();
        empty.putArray("claims");
        var progress = stage.applyAutomatic(c, reply(empty, FILES, StepReport.Meaning.INCOMPLETE), List.of());
        assertFalse(progress.requiresPlayer());
        assertTrue(progress.receipts().isEmpty());
        assertTrue(progress.gaps().stream().anyMatch(g -> g.contains("尚未明确完成")));
        assertTrue(ClaimDesk.pendingCandidates(c.notebook(), c.id(), c.edition(), home).isEmpty());
        for (var answer : List.of(reply(empty, FILES, StepReport.Meaning.COMPLETE),
                reply(empty, new ProofSources("", ""), StepReport.Meaning.INCOMPLETE))) {
            var missing = stage.applyAutomatic(c, answer, List.of());
            assertFalse(missing.requiresPlayer());
            assertTrue(missing.receipts().isEmpty());
            assertTrue(missing.gaps().getFirst().contains("非空 claims"));
        }
        assertTrue(ClaimDesk.automatic(c.notebook(), c.id(), c.edition(), home).isEmpty());
    }

    @Test void largePendingSourceInventoryCanRetryAndMove() throws Exception {
        Path profile = home.resolve("profile");
        var c = start(profile);
        var book = c.notebook();
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        for (int i = 1; i <= 1001; i++)
            claims.addObject().put("line", 1).put("statement", STATEMENT)
                    .put("target", "Trial.pending" + i).put("premises", "无").put("evidenceLine", 2);
        var answer = reply(data, new ProofSources("", ""), StepReport.Meaning.INCOMPLETE);
        var pending = stage.apply(c, answer, null);
        assertFalse(pending.requiresPlayer(), pending.gaps().toString());
        assertTrue(pending.receipts().isEmpty());
        var report = new StepReport(c.revision(), "尚未完成。", StepReport.Meaning.INCOMPLETE, "尚未完成",
                pending.gaps(), pending.receipts(), pending.gaps().size());
        book.saveRun(c.id(), c.run().finish(c.run().pending().id(), report));
        var copy = CollectionMigration.preview(book.collection(), home.resolve("target"), profile).copy();
        var other = new Notebook(GAME, profile, copy.verifyForSwitch());
        assertTrue(ProofStage.copyPending(book, other, GAME, profile, c.id()));
        assertEquals(1001, ClaimDesk.pendingCount(other, c.id(), 1, profile));
        assertTrue(ClaimDesk.reviewed(other, c.id(), 1, profile).isEmpty());
    }

    @Test void completeSourceInventorySurvivesReviewAndRegistrationBeyondTwentyThousandClaims() throws Exception {
        var c = start();
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        var challenge = new StringBuilder("import Init\n");
        var solution = new StringBuilder("import Init\n");
        for (int i = 1; i <= 20001; i++) {
            String name = "Trial.identity" + i;
            claims.addObject().put("line", 1).put("statement", STATEMENT)
                    .put("target", name).put("premises", "无").put("evidenceLine", 2);
            String header = "theorem " + name + " (n : Nat) : n = n := by";
            challenge.append(header).append(" sorry\n");
            solution.append(header).append("\n  rfl\n");
        }
        var files = new ProofSources(challenge.toString(), solution.toString(), claims.toString());
        var byFile = JSON.createObjectNode().put("claims", "@lean/claims.json");
        ProofSubmission.validateDelivery(byFile, files);
        assertEquals(data, byFile);
        var duplicate = data.deepCopy();
        duplicate.withArray("claims").add(claims.get(0));
        var rejected = stage.apply(c, reply(duplicate, files, StepReport.Meaning.COMPLETE), null);
        assertTrue(ProofStage.nativeFailureAdvice(rejected.gaps().getFirst()).contains("第 20002 项"));
        var book = c.notebook();
        assertTrue(book.store().readEvidence(c.id(), CANDIDATE).isEmpty());
        var result = stage.apply(c, reply(data, files, StepReport.Meaning.COMPLETE), null);
        assertTrue(result.requiresPlayer() && result.receipts().isEmpty(), result.gaps().toString());
        assertTrue(book.store().readEvidence(c.id(), CANDIDATE).isPresent(), result.gaps().toString());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, home).isEmpty());
        String form = ClaimDesk.template(book, c.id(), 1, GAME, home).replace("启用候选=否", "启用候选=是")
                .replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(book, c.id(), 1, GAME, home, form);
        var review = ClaimDesk.reviewed(book, c.id(), 1, home).orElseThrow();
        var inventory = read(c, review, "fixture", true);
        assertEquals(20001, inventory.claims().size());
        assertEquals("Trial.identity20001", inventory.claims().getLast().target());
        assertEquals(inventory, read(c, review, "fixture", false));
        assertTrue(book.store().readEvidence(c.id(), "lean/comparator.json").orElseThrow().length > 65536);
        var checked = Formalization.verify(book.store().open(c.id()).directory(), c.revision(), "fixture",
                JSON.writeValueAsBytes(inventory), null);
        assertTrue(checked.inventoryVerified(), checked.summary());
        assertFalse(checked.passed());
    }

    @Test void longProofPromptExplainsIncrementalEditsAndIncompleteHandover() {
        var format = ProofStage.sourceFormat();
        assertTrue(format.contains("research_tools.write_file") && format.contains("research_tools.read_file("));
        assertTrue(format.contains("research_tools.read_files") && format.contains("\"reads\":["));
        assertTrue(format.contains("lean/Challenge.lean") && format.contains("lean/Solution.lean"));
        assertTrue(format.contains("request.txt") && format.contains("[next offset=N]"));
        assertTrue(format.contains("research_tools.apply_patch(patch)"));
        assertTrue(format.contains("多个文件") && format.contains("*** Add File: lean/claims.json")
                && format.contains("只写一次 *** End Patch"));
        assertTrue(format.contains("*** Begin Patch\n*** Update File: lean/Solution.lean\n@@\n"));
        assertTrue(format.contains("唯一定位") && format.contains("追加") && format.contains("*** End of File"));
        assertTrue(format.contains("*** End Patch") && format.contains("patched"));
        assertTrue(format.contains("若工具可用") && format.contains("research_tools.apply_patch_and_check(patch)"));
        assertTrue(format.contains("patched 只表示补丁已应用") && format.contains("核对后续退出码和诊断"));
        assertTrue(format.contains("session_id") && format.contains("write_stdin") && format.contains("继续读取至 exit")
                && format.contains("stop_command") && format.contains("不要重发已应用的补丁"));
        assertTrue(format.contains("本轮已完整试编成功") && format.contains("解答、依赖和工具链都没变")
                && format.contains("无须再用 run_shell 重复试编"));
        assertTrue(format.contains("合并工具不可用") && format.contains("改稿后尚未试编")
                && format.contains("只检查过片段、结果缺失、超时或截断时，须重新试编"));
        assertTrue(format.contains("局部试编成功不能代替全文核验") && format.contains("独立模型对照全文复核"));
        assertTrue(format.contains("research_tools.run_shell") && format.contains("lean lean/Solution.lean"));
        assertTrue(format.contains("INCOMPLETE") && format.contains("gaps") && format.contains("续写位置"));
        assertTrue(format.contains("同一轮可以反复调用工具") && format.contains("接着处理下一个未证结论"));
        assertTrue(format.contains("另附本轮交接提醒且仍有未证结论")
                && format.contains("同步到题面、解答和清单，再交 INCOMPLETE"));
        assertFalse(format.contains("及时交 INCOMPLETE"));
        assertTrue(format.contains("{\"claims\":[]}") && format.contains("全文的非空 claims"));
        assertTrue(format.contains("全文全部结论") && format.contains("才标 COMPLETE"));
        assertFalse(format.contains("proofBatch") || format.contains("declarations") || format.contains("32 行"));
    }

    @Test void sourceRequestKeepsActionableDiagnosticsWithoutOldMenuOrBatchInstructions() throws Exception {
        var c = start();
        var gaps = List.of("请在研究记录中固定本篇 Lean 版本。",
                "本版尚无核定清单。请逐行清点全文数学结论，提交非空 claims 及对应的 Lean 证明。",
                "候选清单第 1 项字段不符。只填 line、statement、target，可同时补充 premises 和 evidenceLine。",
                "候选清单第 2 项缺少证明所需的 target、premises 或 evidenceLine。请补齐全部清单字段和对应的 declarations。",
                "候选清单第 3 项的原句 statement 须为非空单行文本，最多 4096 字，不含控制符或「｜」。",
                "候选清单第 4 项启用候选并全文核定。", "declarations 第 1 项未通过检查。只允许 32 行。");
        var report = new StepReport(c.revision(), "Private", StepReport.Meaning.INCOMPLETE, "Private",
                gaps, List.of(), gaps.size());
        var next = c.run().finish(c.run().pending().id(), report)
                .dispatch(c.revision(), c.run().pending().rulesVersion());
        String notes = ProofStage.sourceContext(new Stage.Context(c.notebook(), GAME, home, next, 1, 70, c.revision()));
        assertTrue(notes.contains("apply_patch") && notes.contains("试编") && notes.contains("INCOMPLETE"));
        assertTrue(notes.contains("工具链") && notes.contains("非空 claims"));
        assertTrue(notes.contains("第 1 项") && notes.contains("第 2 项") && notes.contains("第 3 项"));
        assertTrue(notes.contains("premises 和 evidenceLine") && notes.contains("非空单行文本"));
        for (String stale : List.of("研究记录", "核定", "启用候选", "可同时补充", "declarations", "第 4 项",
                "4096", "32 行", "Private")) assertFalse(notes.contains(stale), notes);
    }

    @Test void resumeThenReviewPreservesBothModulesAndBindsTheWholeMultilineHeader() throws Exception {
        var c = start();
        var book = c.notebook();
        String id = c.id();
        assertTrue(ProofStage.usesSources(c));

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

        var reasons = List.of("声明头与 Challenge 不一致", "声明名与 claims 的 target 不符", "缺少缩进的证明策略", "证明仍有占位");
        int index = 0;
        for (var invalid : List.of(
                new ProofSources(CHALLENGE, SOLUTION.replace("n = n", "n = 1")),
                new ProofSources(CHALLENGE.replace("identity", "other"), SOLUTION.replace("identity", "other")),
                new ProofSources(CHALLENGE, HEADER + " := by\n"),
                new ProofSources(CHALLENGE, CHALLENGE))) {
            var evidence = stage.apply(c, reply(data(), invalid, complete), null);
            assertTrue(evidence.receipts().isEmpty());
            String gap = evidence.gaps().getFirst();
            assertTrue(gap.contains("第 1 项") && gap.contains(reasons.get(index++)), gap);
            assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
        }
        var missing = data();
        ((ObjectNode) missing.get("claims").get(0)).remove("evidenceLine");
        var evidence = stage.apply(c, reply(missing, FILES, complete), null);
        assertTrue(evidence.gaps().getFirst().contains("evidenceLine"));
        assertTrue(c.notebook().store().readEvidence(c.id(), CANDIDATE).isEmpty());
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, home).isEmpty());
    }

    @Test void onlyTheSafeSourceDiagnosisReachesTheNextWorkspaceAndItsFormatCorrection() throws Exception {
        var c = start();
        var files = new ProofSources(CHALLENGE, HEADER + " := by\n  sorry -- PrivateSourceText\n");
        var evidence = stage.applyAutomatic(c, reply(data(), files, StepReport.Meaning.COMPLETE), List.of());
        assertFalse(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        String gap = evidence.gaps().getFirst();
        assertTrue(gap.startsWith("Solution 第 1 项（第 3 行）证明仍有占位"), gap);
        assertFalse(gap.contains("Private") || gap.contains("identity"));
        String old = "请核对两份 Lean 文件。声明头须一致，名称和顺序须逐项对应完整清单，Solution 须包含每项证明。";
        assertEquals(old, ProofStage.nativeFailureAdvice(old));
        var forged = List.of(gap + " Private", gap.replace("第 1 项", "第 0 项"),
                gap.replace("第 1 项", "第 2147483648 项"), gap.replace("第 3 行", "第 2147483648 行"),
                gap.replace("Solution", "Private"), gap.replace("占位", "Private"));
        for (String invalid : forged) assertEquals("", ProofStage.nativeFailureAdvice(invalid));
        var gaps = new java.util.ArrayList<>(forged);
        gaps.add(gap);
        var report = new StepReport(c.revision(), "Private", StepReport.Meaning.INCOMPLETE, "Private",
                gaps, List.of(), gaps.size());
        var retry = c.run().finish(c.run().pending().id(), report)
                .dispatch(c.revision(), c.run().pending().rulesVersion());
        String notes = ProofStage.sourceContext(new Stage.Context(c.notebook(), GAME, home, retry, 1, 70, c.revision()));
        assertTrue(notes.contains(gap));
        for (String invalid : forged) assertFalse(notes.contains(invalid));
        var corrected = FormatRepair.read(new Message(ProofStage.sourceFormat(), notes), "{}", text -> {
            if (text.equals("{}")) throw new StageReply.Invalid("缺少结论清单。");
            return text;
        }, (request, correction, attempt) -> {
            assertTrue(correction.input().contains(gap));
            assertFalse(correction.input().contains("Private"));
            return "fixed";
        });
        assertEquals(1, corrected.corrections());
    }
}
