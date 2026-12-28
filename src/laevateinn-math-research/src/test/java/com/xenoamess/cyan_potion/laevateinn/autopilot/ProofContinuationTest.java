package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofContinuationTest {
    private static final Path GAME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.10.0";
    private static final String LOCATIONS = "本版待审候选共 ";
    @TempDir Path profile;

    private Notebook open() throws Exception {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    private static Stage.Context context(Notebook book, Path profile, ResearchRun run) throws Exception {
        return new Stage.Context(book, GAME, profile, run, book.store().open(run.id()).versions().size(), 70,
                Stage.revisionOf(book, run.id()));
    }

    private static ObjectNode data(int count) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        for (int i = 1; i <= count; i++) {
            claims.addObject().put("line", Math.max(1, i - 1)).put("statement", "Claim " + i + ".")
                    .put("target", "Private.c" + i).put("premises", "Private hypothesis").put("evidenceLine", 71);
        }
        return data;
    }

    private String once(Notebook book, ResearchRun ready, ObjectNode data) throws Exception {
        var inputs = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertFalse(search || independent);
                assertEquals(4, step);
                assertFalse(message.instructions().contains(LOCATIONS));
                inputs.add(message.input());
                var reply = JSON.createObjectNode().put("status", "INCOMPLETE")
                        .put("summary", "Private 摘要，尚未完成。").put("quote", "尚未完成。");
                reply.putArray("gaps").add("Private gap")
                        .add("declarations 第 916 项未通过检查。请逐项核对 target、statement 和 proof 的语法与策略。");
                reply.set("data", data);
                return reply.toString();
            }
        };
        var stage = new ProofStage((_, _) -> { throw new AssertionError("Unexpected replay"); });
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(4, stage), _ -> { })) {
            var stopped = pilot.start(ready, 70, Stage.revisionOf(book, ready.id()), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            assertEquals(4, stopped.step());
            assertTrue(stopped.history().getLast().report().receipts().isEmpty());
        }
        assertEquals(1, inputs.size());
        String input = inputs.getFirst();
        assertFalse(input.contains("Private") || input.contains("第 916 项"));
        return JSON.readTree(input).path("本篇获准资料").textValue();
    }

    @Test void anotherGroupCanLocateAll71CandidatesAfterRestartAndAPartialReplacement() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Check the identities.").id(), "stable", 1).id();
        var body = new StringBuilder("𝑛 Claim 1. Claim 2.\n");
        for (int i = 3; i <= 71; i++) body.append("Claim ").append(i).append(".\n");
        book.saveDraft(id, "Identities", body.append("Proof.").toString());
        var first = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "请检查全文。"));
        String initial = once(book, first, data(71));
        assertFalse(initial.contains(LOCATIONS) || initial.contains("本轮优先从第"));
        var reopened = open();
        var blocked = reopened.run(id).orElseThrow();
        assertEquals(ResearchRun.Action.BLOCK, blocked.history().getLast().action());
        LeanToolchains.pinPending(reopened.store(), id, LeanToolchains.choose(LOCK), LeanToolchains.offline());
        var partial = data(1);
        partial.putArray("declarations").addObject().put("target", "Private.c1")
                .put("statement", ": True").put("proof", "Private tactic");
        var second = once(reopened, reopened.saveRun(id, blocked.extend()), partial);
        assertTrue(second.contains("上轮本机未确认本篇 Lean 版本"));
        assertTrue(second.contains(LOCATIONS + "71 项，未核定"));
        assertTrue(second.contains("本轮优先从第 1 项写 proofBatch") && second.contains("claims 填 []"));
        assertFalse(second.contains("在下一轮重交完整 claims"));
        assertTrue(second.contains("1 L1[3-10]→L71\n2 L1[12-19]→L71"));
        assertTrue(second.contains("71 L70[1-9]→L71"));
        assertTrue(second.contains("L70\tClaim 71."));
        assertEquals(second.indexOf("Claim 71."), second.lastIndexOf("Claim 71."));
        var retry = reopened.run(id).orElseThrow();
        assertEquals(ResearchRun.Action.RETRY, retry.history().getLast().action());
        var third = once(reopened, reopened.saveRun(id, retry.extend()), data(0));
        assertTrue(third.contains("declarations 第 1 项未通过检查"));
        assertTrue(third.contains(LOCATIONS + "1 项") && third.contains("另有 70 项") && third.contains("误报"));
        assertTrue(third.contains(" L69 L70"));
        assertFalse(third.contains("上轮本机未确认"));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
        assertTrue(reopened.store().readEvidence(id, "research/claims.json").isEmpty());
        assertTrue(reopened.store().readEvidence(id, "research/proofs/candidates/v1.json").isEmpty());
    }

    @Test void missingLockPausesWithoutLosingTheDeclarationErrorAfterPinning() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Check both identities.").id(), "stable", 1).id();
        book.saveDraft(id, "Identities", "Claim 1. Claim 2." + "\n".repeat(70) + "Proof.");
        var invalid = data(2);
        var declarations = invalid.putArray("declarations");
        declarations.addObject().put("target", "Private.c1").put("statement", ": True").put("proof", "trivial");
        declarations.addObject().put("target", "Private.c2").put("statement", ": True → True")
                .put("proof", "intro h\nPrivate tactic");
        var first = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "请检查全文。"));
        once(book, first, invalid);

        var reopened = open();
        var blocked = reopened.run(id).orElseThrow();
        var result = blocked.history().getLast();
        assertEquals(ResearchRun.Action.BLOCK, result.action());
        var local = result.report().localGaps();
        assertEquals(2, local.size());
        assertTrue(local.getFirst().startsWith("declarations 第 2 项未通过检查。proof 展开后第 2 行"));
        assertEquals("请在研究记录中固定本篇 Lean 版本。", local.getLast());
        assertTrue(reopened.store().readEvidence(id, "research/proofs/candidates/v1.json").isEmpty());

        LeanToolchains.pinPending(reopened.store(), id, LeanToolchains.choose(LOCK), LeanToolchains.offline());
        var next = once(reopened, reopened.saveRun(id, blocked.extend()), data(0));
        assertTrue(next.contains(LOCATIONS + "2 项"));
        assertTrue(next.contains(local.getFirst()));
        assertFalse(next.contains("items 只列这一项"));
        assertEquals(next.indexOf(local.getFirst()), next.lastIndexOf(local.getFirst()));
        assertFalse(next.contains("上轮本机未确认") || next.contains("intro h"));
    }

    @ParameterizedTest
    @ValueSource(strings = {": True", "(w : List Bool) : List.map Private.encode w = w"})
    void aLocalRejectionAtTheStartOfTheBatchFocusesTheNextAttemptOnThatSingleItem(String statement) throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Check both identities.").id(), LOCK, 1).id();
        book.saveDraft(id, "Identities", "Claim 1. Claim 2." + "\n".repeat(70) + "Proof.");
        var invalid = data(2);
        var declarations = invalid.putArray("declarations");
        declarations.addObject().put("target", "Private.c1").put("statement", statement)
                .put("proof", "Private tactic");
        declarations.addObject().put("target", "Private.c2").put("statement", ": True").put("proof", "trivial");
        var first = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "请检查全文。"));
        assertFalse(once(book, first, invalid).contains("items 只列这一项"));
        var reopened = open();
        var ready = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
        String retry = once(reopened, ready, data(0));
        assertTrue(retry.contains("start=1") && retry.contains("只为第 1 项提交 proofBatch"));
        assertTrue(retry.contains("items 只列这一项") && retry.contains("全文尚未完成时仍标 INCOMPLETE"));
        assertFalse(retry.contains("Private.encode") || retry.contains("Private tactic") || retry.contains("第 916 项"));
        String hint = statement.contains("List.map") ? "请核对映射模板" : "proof 展开后第 1 行";
        assertTrue(retry.contains(hint));
        assertEquals(retry.indexOf(hint), retry.lastIndexOf(hint));
        assertEquals(2, ClaimDesk.pendingCount(reopened, id, 1, profile));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
    }

    @Test void legacyGapsCannotSupplyAdviceAndOnlyThisPapersUnsavedExactEditionIsUsed() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Identities", "Check the identities.").id(), LOCK).id();
        book.saveDraft(id, "Identities", "One. Two.");
        var row = new ClaimDesk.Row("PrivateID", List.of(1), "One.", "Private premise", "Private path", "Private.target");
        ClaimDesk.propose(book, id, 1, profile, List.of(row));
        var policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var revision = Stage.revisionOf(book, id);
        var pending = ResearchRun.start(id, 4).dispatch(revision, policy);
        var legacy = new StepReport(revision, "Private summary", StepReport.Meaning.INCOMPLETE, "Private",
                List.of("请在研究记录中固定本篇 Lean 版本。"), List.of());
        var run = pending.finish(pending.pending().id(), legacy);
        var stage = new ProofStage();
        String text = stage.context(context(book, profile, run));
        assertTrue(text.contains("1 L1[1-4]"));
        assertFalse(text.contains("Private") || text.contains("上轮本机") || text.contains("One.") || text.contains("→L"));
        assertFalse(stage.context(context(book, profile.resolve("another"), run)).contains(LOCATIONS));
        assertFalse(stage.context(context(book, profile, run.instruct("new", "重新开始。"))).contains(LOCATIONS));
        var reserved = run.dispatch(revision, policy);
        var refused = reserved.reject(reserved.pending().id(), "Private").recover();
        assertEquals(text, stage.context(context(book, profile, refused)));
        var interrupted = reserved.interrupted(reserved.pending().id(), "Private").recover();
        assertFalse(stage.context(context(book, profile, interrupted)).contains(LOCATIONS));
        var stale = ResearchRun.start(id, 4).dispatch(revision, "old-policy");
        assertFalse(stage.context(context(book, profile, stale.finish(stale.pending().id(), legacy))).contains(LOCATIONS));
        String other = book.start(book.topics().add("Other", "Another task.").id(), LOCK).id();
        book.saveDraft(other, "Other", "One. Two.");
        assertEquals("", ClaimDesk.pendingLocations(book, other, 1, profile));
        ClaimDesk.save(book, id, 1, GAME, profile, ClaimDesk.template(book, id, 1, GAME, profile));
        assertFalse(stage.context(context(book, profile, run)).contains(LOCATIONS));
        book.saveDraft(id, "Identities", "One. Two.\nThree.");
        ClaimDesk.propose(book, id, 2, profile, List.of(row));
        assertFalse(stage.context(context(book, profile, run)).contains(LOCATIONS));
    }

    @Test void locationBudgetIsBoundedAndCorruptOrMismatchedCandidatesAreNotEchoed() throws Exception {
        var book = open();
        String id = book.start(book.topics().add("Bounds", "Check the bounds.").id(), LOCK).id();
        book.saveDraft(id, "Bounds", "One. One.\n\nProof.");
        var rows = new ArrayList<ClaimDesk.Row>();
        for (int i = 1; i <= 1000; i++) {
            rows.add(new ClaimDesk.Row("C" + i, List.of(1), "One.", "", "正文第 2 行", "Private.c" + i));
        }
        ClaimDesk.propose(book, id, 1, profile, rows);
        String text = ClaimDesk.pendingLocations(book, id, 1, profile);
        assertTrue(text.length() <= 4096 && text.contains("1000 项") && text.contains("项未列出"));
        assertTrue(text.contains("1 L1\n"));
        assertFalse(text.contains("Private") || text.contains("→L") || text.contains("["));
        var invalid = new ClaimDesk.Row("C1", List.of(1), "Private phrase", "", "", "");
        ClaimDesk.propose(book, id, 1, profile, List.of(invalid));
        assertEquals("", ClaimDesk.pendingLocations(book, id, 1, profile));
        try (var files = Files.list(profile.resolve("claim-candidates"))) {
            Files.writeString(files.filter(file -> file.toString().endsWith(".txt")).findFirst().orElseThrow(), "Private");
        }
        var revision = Stage.revisionOf(book, id);
        var policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var pending = ResearchRun.start(id, 4).dispatch(revision, policy);
        var run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "Private summary"));
        String retry = new ProofStage().context(context(book, profile, run));
        assertFalse(retry.contains(LOCATIONS) || retry.contains("Private"));
    }
}
