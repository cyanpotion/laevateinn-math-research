package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
            default -> throw new AssertionError("Must stop for player approval");
        };
        var reply = JSON.createObjectNode().put("status", lastBatch ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        var gaps = reply.putArray("gaps");
        if (!lastBatch) gaps.add("BatchPrivate gap");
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
        var stage = new ProofStage((_, _) -> { throw new AssertionError("No replay before approval"); });
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(4, stage), _ -> { })) {
            var stopped = pilot.start(ready, 70, Stage.revisionOf(book, ready.id()), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(channel.requests, stopped.used());
            assertEquals(4, stopped.step());
            assertTrue(stopped.history().stream().filter(e -> e.report() != null)
                    .allMatch(e -> e.report().receipts().isEmpty()));
            assertTrue(ClaimDesk.reviewed(book, ready.id(), 1, profile).isEmpty());
            for (String file : List.of("research/claims.json", "lean/Challenge.lean", "lean/Solution.lean",
                    "lean/lake-manifest.json", "lean/comparator.json")) {
                assertTrue(book.store().readEvidence(ready.id(), file).isEmpty(), file);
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
                    .put("proof", index == 1 ? "rfl" : "exact #1 n");
            var result = stage.apply(context, new Stage.Answer(data, "reply", false), null);
            assertEquals(index == 2, result.requiresPlayer(), result.gaps().toString());
            assertTrue(result.receipts().isEmpty());
            assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
            assertEquals(index == 2, reopened.store().readEvidence(id, CANDIDATE).isPresent());
        }
        byte[] candidate = book.store().readCommittedEvidence(id, CANDIDATE, 2 << 20).orElseThrow();
        assertEquals("exact DraftClaim.c1_2 n", JSON.readTree(candidate).at("/declarations/1/proof").textValue());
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
        var ready = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
        var stopped = group(reopened, ready, first.used());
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
        assertTrue(form.contains("启用候选=否") && form.contains("全文核定=否"));
        assertEquals(PROOFS.stream().map(Declaration::target).toList(), form.lines().filter(line -> line.startsWith("V1C"))
                .map(line -> line.substring(line.lastIndexOf('｜') + 1)).toList());
    }
}
