package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofBatchJourneyTest {
    private static final Path GAME = Path.of(".");
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";
    private static final String COMPLETE = "本版全文所有数学结论均已完成形式化证明。";
    private static final Pattern POSITION = Pattern.compile("清单码 ([0-9a-f]{16})，start=([0-9]+)");
    private static final List<String> EARLY = List.of("rw [Nat.mul_one z39]", "rw [Nat.one_mul t40]");
    private static final List<String> CLAIMS = List.of(
            "Adding zero on the right preserves every natural number.",
            "Adding zero on the left preserves every natural number.",
            "Multiplying by one on the right preserves every natural number.",
            "Multiplying by one on the left preserves every natural number.");
    private static final List<Declaration> PROOFS = List.of(
            new Declaration("BatchPrivate.rightZero", "(x17 : Nat) : x17 + 0 = x17", "exact Nat.add_zero x17"),
            new Declaration("BatchPrivate.leftZero", "(y28 : Nat) : 0 + y28 = y28", "exact Nat.zero_add y28"),
            new Declaration("BatchPrivate.rightOne", "(z39 : Nat) : z39 * 1 = z39", "exact Nat.mul_one z39"),
            new Declaration("BatchPrivate.leftOne", "(t40 : Nat) : 1 * t40 = t40", "exact Nat.one_mul t40"));

    @TempDir Path profile;

    private Notebook open() throws IOException {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    private static ObjectNode response(int round, String material) {
        boolean lastBatch = round >= 4;
        String summary = switch (round) {
            case 1, 2, 3 -> "BatchPrivate 本轮尚未完成。";
            case 4 -> "仅完成有限样例的核对。";
            case 5 -> COMPLETE;
            default -> throw new AssertionError("Missing tools must stop retries");
        };
        var reply = JSON.createObjectNode().put("status", lastBatch ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        var gaps = reply.putArray("gaps");
        if (!lastBatch) gaps.add("BatchPrivate gap");
        // A declared open issue overrides COMPLETE. Free text is evaluated with the formal evidence,
        // in an independent review, as exercised by ProofOpinionJourneyTest.
        if (round == 4) gaps.add("一般情形尚未检查。");
        var data = reply.putObject("data");
        var claims = data.putArray("claims");
        if (round == 1) {
            for (int i = 0; i < CLAIMS.size(); i++) {
                claims.addObject().put("line", i + 1).put("statement", CLAIMS.get(i)).put("target", PROOFS.get(i).target())
                        .put("premises", "BatchPrivate natural numbers").put("evidenceLine", 5);
            }
            return reply;
        }
        var position = POSITION.matcher(material);
        assertTrue(position.find(), "Missing continuation position");
        int start = Integer.parseInt(position.group(2));
        assertEquals(Math.min(round - 1, 3), start);
        assertTrue(material.contains("本轮优先从第 " + start + " 项写 proofBatch"));
        var items = data.putObject("proofBatch").put("key", position.group(1)).put("start", start).putArray("items");
        int end = lastBatch ? PROOFS.size() : start;
        for (int i = start - 1; i < end; i++) {
            var proof = PROOFS.get(i);
            // The premature completion must not commit even valid proofs.
            String tactic = round == 4 ? EARLY.get(i - (start - 1)) : proof.proof();
            items.addObject().put("statement", proof.statement()).put("proof", tactic);
        }
        return reply;
    }

    private ResearchRun group(Notebook book, ResearchRun ready, int previousRounds) throws Exception {
        var channel = new ResearchPilot.Channel() {
            int requests;

            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(4, step);
                assertFalse(search || independent);
                assertTrue(book.store().readEvidence(ready.id(), CANDIDATE).isEmpty());
                String outbound = message.instructions() + "\n" + message.input();
                assertFalse(outbound.contains("BatchPrivate"));
                assertTrue(EARLY.stream().noneMatch(outbound::contains));
                for (var proof : PROOFS) {
                    assertFalse(outbound.contains(proof.statement()) || outbound.contains(proof.proof()));
                }
                String material = JSON.readTree(message.input()).path("本篇获准资料").textValue();
                requests++;
                return response(previousRounds + requests, material).toString();
            }
        };
        var stage = new ProofStage();
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(4, stage), _ -> { })) {
            var stopped = pilot.start(ready, 70, Stage.revisionOf(book, ready.id()), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(channel.requests, stopped.used());
            assertEquals(4, stopped.step());
            boolean submitted = previousRounds > 0;
            assertTrue(stopped.history().stream().filter(e -> e.report() != null && e.action() == ResearchRun.Action.RETRY)
                    .allMatch(e -> e.report().receipts().isEmpty()));
            assertEquals(submitted, ClaimDesk.automatic(book, ready.id(), 1, profile).isPresent());
            assertTrue(ClaimDesk.reviewed(book, ready.id(), 1, profile).isEmpty());
            for (String file : List.of("research/claims.json", "lean/Challenge.lean", "lean/Solution.lean",
                    "lean/lake-manifest.json", "lean/comparator.json")) {
                assertEquals(submitted, book.store().readEvidence(ready.id(), file).isPresent(), file);
            }
            return stopped;
        }
    }

    @Test void reservedSuggestionCanResumeWithoutChangingTheUnsavedInventory() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identities", "Claim A.\nClaim B.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "Claim A.", "无", "正文第 1 行", "Enum.example"),
                new ClaimDesk.Row("V1C2", List.of(2), "Claim B.", "无", "正文第 2 行", "DraftClaim.c1"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, policy);
        var report = new StepReport(revision, "证明未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var run = first.finish(first.pending().id(), report).dispatch(revision, policy);
        book.saveRun(id, run);
        var stage = new ProofStage((_, _) -> { throw new AssertionError("Candidate must remain inert"); });
        String tactics = "symm\n".repeat(1700);
        for (int index = 1; index <= 2; index++) {
            var reopened = open();
            var context = new Stage.Context(reopened, GAME, profile, run, 1, 70, revision);
            assertEquals(rows, ClaimDesk.pendingCandidates(reopened, id, 1, profile));
            String material = stage.context(context);
            assertTrue(material.contains("另拟名称"));
            assertTrue(stage.format(false).contains("exact #1 n"));
            assertFalse(material.contains("Enum.example") || material.contains("DraftClaim"));
            var position = POSITION.matcher(material);
            assertTrue(position.find());
            assertEquals(Integer.toString(index), position.group(2));
            var data = JSON.createObjectNode();
            data.putArray("claims");
            data.putObject("proofBatch").put("key", position.group(1)).put("start", index)
                    .putArray("items").addObject().put("statement", "(n : Nat) : n = n")
                    .put("proof", index == 1 ? "rfl" : tactics + "exact #1 n");
            var result = stage.apply(context, new Stage.Answer(data, "reply", false), null);
            assertEquals(index == 2, result.requiresPlayer(), result.gaps().toString());
            assertTrue(result.receipts().isEmpty());
            assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
            assertEquals(index == 2, reopened.store().readEvidence(id, CANDIDATE).isPresent());
        }
        byte[] candidate = book.store().readCommittedEvidence(id, CANDIDATE, 2 << 20).orElseThrow();
        assertEquals(tactics + "exact DraftClaim.c1_2 n", JSON.readTree(candidate).at("/declarations/1/proof").textValue());
        var form = ClaimDesk.template(open(), id, 1, GAME, profile);
        assertTrue(form.contains("启用候选=否") && form.contains("全文核定=否"));
        assertEquals(List.of("DraftClaim.c1_2", "DraftClaim.c1"), form.lines().filter(line -> line.startsWith("V1C"))
                .map(line -> line.substring(line.lastIndexOf('｜') + 1)).toList());
    }

    @Test void staleOrMalformedRepliesCannotAlterAStoredPrefixOrApproveAnything() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identities", "Claim A.\nClaim B.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "Claim A.", "无", "正文第 1 行", "Example.a"),
                new ClaimDesk.Row("V1C2", List.of(2), "Claim B.", "无", "正文第 2 行", "Example.b"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, policy);
        var report = new StepReport(revision, "证明未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var run = first.finish(first.pending().id(), report).dispatch(revision, policy);
        book.saveRun(id, run);
        var context = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        var stage = new ProofStage((_, _) -> { throw new AssertionError(); });
        var position = POSITION.matcher(stage.context(context));
        assertTrue(position.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var part = data.putObject("proofBatch").put("key", position.group(1)).put("start", 1);
        var item = part.putArray("items").addObject().put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        var answer = new Stage.Answer(data, "untrusted", false);
        var saved = stage.apply(context, answer, null);
        assertFalse(saved.requiresPlayer());
        assertTrue(saved.gaps().getFirst().contains("暂存 1 项"));
        var original = ProofBatchStore.load(context, policy, rows).prefix();
        assertEquals(1, original.size());
        for (int fault = 0; fault < 7; fault++) {
            switch (fault) {
                case 0 -> { } // Replay the same segment.
                case 1 -> part.put("start", 3);
                case 2 -> part.put("start", 2).put("key", "unrelated");
                case 3 -> { part.put("key", position.group(1)); item.put("target", "Example.b"); }
                case 4 -> { item.remove("target"); item.put("proof", "private-tactic"); }
                case 5 -> item.put("proof", "exact #2");
                case 6 -> { item.put("proof", "rfl"); data.putArray("declarations"); }
            }
            var rejected = stage.apply(context, answer, null);
            assertFalse(rejected.gaps().isEmpty());
            if (fault == 5) assertTrue(ProofStage.batchHint(rejected.gaps().getFirst()).contains("#1"));
            assertFalse(rejected.gaps().toString().contains("private-tactic"));
            assertTrue(rejected.receipts().isEmpty());
            assertEquals(original, ProofBatchStore.load(context, policy, rows).prefix());
            assertTrue(book.store().readEvidence(id, CANDIDATE).isEmpty());
        }
    }

    private Stage.Context continuation(int prior) throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identities", String.join("\n", CLAIMS) + "\nProof.");
        var rows = new java.util.ArrayList<ClaimDesk.Row>();
        for (int i = 0; i < CLAIMS.size(); i++) {
            rows.add(new ClaimDesk.Row("V1C" + (i + 1), List.of(i + 1), CLAIMS.get(i), "无",
                    "正文第 5 行", PROOFS.get(i).target()));
        }
        ClaimDesk.propose(book, id, 1, profile, rows);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, policy);
        var report = new StepReport(revision, "尚未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var run = first.finish(first.pending().id(), report).dispatch(revision, policy);
        book.saveRun(id, run);
        var c = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        if (prior > 0) ProofBatchStore.save(c, policy, rows, JSON.valueToTree(PROOFS.subList(0, prior)));
        return c;
    }

    @Test void priorSourcesPreviewOnlyTheSavedPrefixWithoutWritingOrApprovingIt() throws Exception {
        var c = continuation(2);
        var book = open();
        var id = c.id();
        var sources = ProofStage.priorSources(book, GAME, profile, id, c.revision()).orElseThrow();
        assertEquals("""
                theorem BatchPrivate.rightZero (x17 : Nat) : x17 + 0 = x17 := by sorry
                theorem BatchPrivate.leftZero (y28 : Nat) : 0 + y28 = y28 := by sorry
                """, sources.challenge());
        assertEquals("""
                theorem BatchPrivate.rightZero (x17 : Nat) : x17 + 0 = x17 := by
                  exact Nat.add_zero x17
                theorem BatchPrivate.leftZero (y28 : Nat) : 0 + y28 = y28 := by
                  exact Nat.zero_add y28
                """, sources.solution());
        assertEquals(c.run(), book.run(id).orElseThrow());
        assertEquals(4, ClaimDesk.pendingCount(book, id, 1, profile));
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
        for (String path : List.of(CANDIDATE, "lean/Challenge.lean", "lean/Solution.lean", "research/claims.json"))
            assertTrue(book.store().readEvidence(id, path).isEmpty(), path);
        assertFalse(ProofStage.sourceContext(c).contains("BatchPrivate"));
        assertTrue(new ProofStage().context(c).contains("start=3"));
        assertTrue(ProofStage.priorSources(book, GAME, profile.resolve("other"), id, c.revision()).isEmpty());
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, "old-revision").isEmpty());
        book.saveDraft(id, 1, "Identities", String.join("\n", CLAIMS) + "\nNew proof.");
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, c.revision()).isEmpty());
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, Stage.revisionOf(book, id)).isEmpty());
    }

    @Test void newInstructionsRetainOnlyTheBoundProofFilesAndNeverReplayOldAdvice() throws Exception {
        var c = continuation(1);
        var book = c.notebook();
        var files = ProofStage.priorSources(book, GAME, profile, c.id(), c.revision()).orElseThrow();
        String advice = "仅有结论清单，缺少证明。请在下一轮按当前提交方式补齐每个目标的声明与证明。";
        var report = new StepReport(c.revision(), "上轮私有回复。", StepReport.Meaning.INCOMPLETE, "私有回复",
                List.of("上轮模型反馈", advice), List.of(), 1);
        var ready = book.saveRun(c.id(), c.run().finish(c.run().pending().id(), report));
        assertTrue(ProofStage.sourceContext(new Stage.Context(book, GAME, profile, ready, 1, 70, c.revision()))
                .contains(advice));
        var updated = book.saveRun(c.id(), ready.instruct("new", "先检查证明中的边界情形。"));
        var preview = new Stage.Context(book, GAME, profile, updated, 1, 70, c.revision());
        assertFalse(ProofStage.sourceContext(preview).contains(advice));
        assertFalse(new ProofStage().context(preview).contains("proofBatch"));
        assertEquals(files, ProofStage.priorSources(open(), GAME, profile, c.id(), c.revision()).orElseThrow());
        var dispatched = book.saveRun(c.id(), updated.dispatch(c.revision(), c.run().pending().rulesVersion()));
        assertEquals(files, ProofStage.priorSources(book, GAME, profile, c.id(), c.revision()).orElseThrow());
        book.saveRun(c.id(), dispatched.finish(dispatched.pending().id(), report).dispatch(c.revision(), "other-rules"));
        assertTrue(ProofStage.priorSources(book, GAME, profile, c.id(), c.revision()).isEmpty());
    }

    @Test void priorSourcesRequireAMatchingBatchWithAllPrerequisites() throws Exception {
        var c = continuation(0);
        var book = c.notebook();
        String id = c.id();
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, c.revision()).isEmpty());
        var rows = new java.util.ArrayList<>(ClaimDesk.pendingCandidates(book, id, 1, profile));
        var policy = c.run().pending().rulesVersion();
        ArrayNode first = JSON.valueToTree(PROOFS.subList(0, 1));
        ProofBatchStore.save(c, policy, rows, first);
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, c.revision()).isPresent());
        var row = rows.getFirst();
        rows.set(0, new ClaimDesk.Row(row.id(), row.lines(), row.statement(), row.premises(), row.evidence(),
                row.target(), List.of(rows.get(1).id())));
        ClaimDesk.propose(book, id, 1, profile, rows);
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, c.revision()).isEmpty());
        // Even a matching batch must not silently omit a prerequisite beyond the saved prefix.
        ProofBatchStore.save(c, policy, rows, first);
        assertTrue(ProofStage.priorSources(book, GAME, profile, id, c.revision()).isEmpty());
    }

    @Test void priorSourcesNeverReplaceANewerCandidateOrAManualReview() throws Exception {
        var c = continuation(2);
        var book = c.notebook();
        var rows = ClaimDesk.pendingCandidates(book, c.id(), 1, profile);
        var draft = ProofDraft.assemble(PROOFS.stream().map(Declaration::target).toList(), JSON.valueToTree(PROOFS));
        assertTrue(ClaimDesk.proposeProof(book, c.id(), 1, profile, rows, draft));
        assertTrue(ProofStage.priorSources(book, GAME, profile, c.id(), c.revision()).isEmpty());
        var form = ClaimDesk.template(book, c.id(), 1, GAME, profile)
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(book, c.id(), 1, GAME, profile, form);
        var approved = ClaimDesk.reviewed(book, c.id(), 1, profile).orElseThrow();
        assertTrue(ProofStage.priorSources(book, GAME, profile, c.id(), c.revision()).isEmpty());
        assertEquals(approved, ClaimDesk.reviewed(book, c.id(), 1, profile).orElseThrow());
    }

    @Test void aLargeBatchCanExpandReferencesAndRestoreTheExactSavedPrefix() throws Exception {
        var c = continuation(1);
        var stage = new ProofStage((_, _) -> { throw new AssertionError(); });
        var position = POSITION.matcher(stage.context(c));
        assertTrue(position.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var items = data.putObject("proofBatch").put("key", position.group(1)).put("start", 2).putArray("items");
        String spaces = " ".repeat(2 * 1024 * 1024);
        for (int i = 1; i < 3; i++) {
            var proof = PROOFS.get(i);
            String rewrites = i == 1 ? "rw [← #1 y28]\nrw [#1 y28]\n" : "";
            items.addObject().put("statement", proof.statement()).put("proof", rewrites + spaces + proof.proof());
        }
        var result = stage.apply(c, new Stage.Answer(data, "batch", false), null);
        assertTrue(result.gaps().getFirst().contains("暂存 3 项"), result.gaps().toString());
        assertTrue(result.receipts().isEmpty());
        var rows = ClaimDesk.pendingCandidates(c.notebook(), c.id(), 1, profile);
        var saved = ProofBatchStore.load(c, c.run().pending().rulesVersion(), rows).prefix();
        assertTrue(saved.at("/1/proof").textValue().startsWith("rw [← BatchPrivate.rightZero y28]\n"));
        assertEquals(spaces + PROOFS.get(2).proof(), saved.at("/2/proof").textValue());
        var sources = ProofStage.priorSources(c.notebook(), GAME, profile, c.id(), c.revision()).orElseThrow();
        assertTrue(sources.solution().contains("rw [← BatchPrivate.rightZero y28]\n"));
        assertFalse(sources.solution().contains("#1"));
    }

    @ParameterizedTest
    @CsvSource({"1,false", "3,true"})
    void unfinishedDerivationResumesAtTheSamePosition(int saved, boolean last) throws Exception {
        var c = continuation(saved);
        var stage = new ProofStage((_, _) -> { throw new AssertionError(); });
        assertFalse(stage.context(c).contains("上轮没有完成起点证明"));
        var position = POSITION.matcher(stage.context(c));
        assertTrue(position.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var part = data.putObject("proofBatch").put("key", position.group(1)).put("start", saved + 1);
        part.putArray("items");
        var now = java.time.Instant.now();
        var incomplete = new Stage.Answer(data, "batch", false, now, now, false, StepReport.Meaning.INCOMPLETE);
        var result = stage.apply(c, incomplete, null);
        assertEquals(1, result.gaps().size());
        var hint = ProofStage.batchHint(result.gaps().getFirst());
        assertTrue(hint.contains("起点未变"), hint);
        assertTrue(result.receipts().isEmpty());
        assertFalse(result.requiresPlayer());
        assertTrue(stage.format(false).contains("items 填 []"));
        assertNotEquals(result.gaps(), stage.apply(c, new Stage.Answer(data, "batch", false), null).gaps());
        part.put("start", 1);
        assertNotEquals(result.gaps(), stage.apply(c, incomplete, null).gaps());
        part.put("start", saved + 1).put("key", "foreign");
        assertNotEquals(result.gaps(), stage.apply(c, incomplete, null).gaps());
        var gap = new StepReport(c.revision(), "尚未完成。", StepReport.Meaning.INCOMPLETE, "未完成", result.gaps(), List.of(), 1);
        c.notebook().saveRun(c.id(), c.run().finish(c.run().pending().id(), gap));
        var reopened = open();
        var run = reopened.run(c.id()).orElseThrow();
        var resumed = new Stage.Context(reopened, GAME, profile, run, 1, 70, c.revision());
        var rows = ClaimDesk.pendingCandidates(reopened, c.id(), 1, profile);
        var prefix = ProofBatchStore.load(resumed, c.run().pending().rulesVersion(), rows).prefix();
        assertEquals(JSON.valueToTree(PROOFS.subList(0, saved)), prefix);
        String material = stage.context(resumed);
        assertTrue(material.contains("start=" + (saved + 1)) && material.contains(hint));
        assertTrue(material.contains("只处理第 " + (saved + 1) + " 项"));
        assertTrue(material.contains("分别归纳") && material.contains("嵌套归纳"));
        assertTrue(material.contains("只交这一项") && material.contains("未闭合时仍交空 items"));
        assertEquals(last, material.contains("这是末项"));
        assertNotEquals(last, material.contains("本段仍标 INCOMPLETE"));
        assertFalse(material.contains("BatchPrivate") || material.contains("x17"));
        assertTrue(ClaimDesk.reviewed(reopened, c.id(), 1, profile).isEmpty());
        assertTrue(reopened.store().readEvidence(c.id(), CANDIDATE).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"0,2,true", "0,3,false", "1,3,true"})
    void aRejectedItemDoesNotDiscardEarlierWorkOrSkipAhead(int prior, int end, boolean badStatement) throws Exception {
        var c = continuation(prior);
        var book = c.notebook();
        var id = c.id();
        var revision = c.revision();
        var run = c.run();
        var policy = run.pending().rulesVersion();
        var rows = ClaimDesk.pendingCandidates(book, id, 1, profile);
        var stage = new ProofStage((_, _) -> { throw new AssertionError(); });
        var position = POSITION.matcher(stage.context(c));
        assertTrue(position.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var part = data.putObject("proofBatch").put("key", position.group(1)).put("start", prior + 1);
        var items = part.putArray("items");
        int failedRow = prior + 2;
        for (int i = prior; i < end; i++) {
            boolean invalid = i == failedRow - 1;
            items.addObject().put("statement", invalid && badStatement ? ": private" : PROOFS.get(i).statement())
                    .put("proof", invalid && !badStatement ? "symm\n".repeat(1700) + "private tactic" : PROOFS.get(i).proof());
        }
        var now = java.time.Instant.now();
        var result = stage.apply(c, new Stage.Answer(data, "batch", false, now, now, false, StepReport.Meaning.INCOMPLETE), null);
        assertEquals(2, result.gaps().size());
        assertTrue(result.gaps().getFirst().contains("暂存 " + (failedRow - 1) + " 项"));
        assertTrue(result.gaps().getLast().startsWith("declarations 第 " + failedRow + " 项未通过检查。"));
        assertTrue(result.receipts().isEmpty());
        assertFalse(result.gaps().toString().contains("private"));
        var failed = new StepReport(revision, "尚未完成。", StepReport.Meaning.INCOMPLETE, "未完成", result.gaps(), List.of(), 2);
        var saved = book.saveRun(id, run.finish(run.pending().id(), failed));
        var reopened = open();
        var resumed = new Stage.Context(reopened, GAME, profile, saved, 1, 70, revision);
        var prefix = ProofBatchStore.load(resumed, policy, rows).prefix();
        assertEquals(JSON.valueToTree(PROOFS.subList(0, failedRow - 1)), prefix);
        String material = stage.context(resumed);
        assertTrue(material.contains("start=" + failedRow) && material.contains("只为第 " + failedRow + " 项提交 proofBatch"));
        if (!badStatement) assertTrue(material.contains("proof 展开后第 1701 行"));
        assertFalse(material.contains("整段未保存") || material.contains("private"));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
        assertTrue(reopened.store().readEvidence(id, CANDIDATE).isEmpty());
    }

    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @Test void resumeAfterRestartAndOnlyCommitTheCompleteMergedCandidate() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Check the identities.").id(),
                "leanprover/lean4:v4.37.1", 3).id();
        book.saveDraft(id, "Identities", String.join("\n", CLAIMS) + "\nProof. Use the additive and multiplicative identities.");
        var first = group(book, book.saveRun(id, ResearchRun.start(id, 4, 3).instruct("all", "请逐项核对全文。")), 0);
        assertEquals(ResearchRun.Status.LIMIT, first.status());
        assertEquals(3, first.used());
        assertEquals(ResearchRun.Action.RETRY, first.history().getLast().action());
        var reopened = open();
        assertEquals(first, reopened.run(id).orElseThrow());
        assertTrue(reopened.store().readEvidence(id, CANDIDATE).isEmpty());
        String revision = Stage.revisionOf(reopened, id);
        var prior = ProofStage.priorSources(reopened, GAME, profile, id, revision).orElseThrow();
        var ready = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
        assertEquals(prior, ProofStage.priorSources(reopened, GAME, profile, id, revision).orElseThrow());
        String key = "laevateinn.proof.nativeRoot";
        String before = System.setProperty(key, profile.resolve("missing-native-tools").toString());
        ResearchRun stopped;
        try {
            stopped = group(reopened, ready, first.used());
        } finally {
            if (before == null) System.clearProperty(key);
            else System.setProperty(key, before);
        }
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
        assertEquals(2, stopped.used());
        assertEquals(ResearchRun.Action.BLOCK, stopped.history().getLast().action());
        assertEquals(List.of(StepReport.Meaning.INCOMPLETE, StepReport.Meaning.BLOCKED),
                stopped.history().stream().filter(e -> e.group() == stopped.group() && e.report() != null)
                        .map(e -> e.report().meaning()).toList());

        var restored = open();
        assertEquals(stopped, restored.run(id).orElseThrow());
        byte[] candidate = restored.store().readCommittedEvidence(id, CANDIDATE, 2 << 20).orElseThrow();
        assertEquals(JSON.valueToTree(PROOFS), JSON.readTree(candidate).path("declarations"));
        String form = ClaimDesk.template(restored, id, 1, GAME, profile);
        assertTrue(form.contains("自动研究已启用本版候选"));
        assertTrue(ClaimDesk.reviewed(restored, id, 1, profile).isEmpty());
        assertEquals(List.of(StepReport.Check.INVENTORY), stopped.history().getLast().report().receipts()
                .stream().map(StepReport.Receipt::check).toList());
        assertEquals(PROOFS.stream().map(Declaration::target).toList(), form.lines().filter(line -> line.startsWith("V1C"))
                .map(line -> line.substring(line.lastIndexOf('｜') + 1)).toList());
    }
}
