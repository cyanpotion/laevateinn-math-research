package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** One local Responses delegation. The first turn saves editable code without claiming a verified inventory. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ProofProgressJourneyTest {
    private static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final String FIRST = "Theorem 1. Adding a natural number to itself doubles it.";
    private static final String SECOND = "Theorem 2. Doubling zero gives zero.";
    private static final String SUM = "theorem Progress.total (m : Nat) : m + m = (1 + 1) * m := by";
    private static final String ZERO = "theorem Progress.zero : (1 + 1) * (0 : Nat) = 0 := by";
    private static final ProofSources FILES = new ProofSources(SUM + " sorry\n" + ZERO + " sorry\n",
            SUM + "\n  rw [Nat.add_mul, Nat.one_mul]\n" + ZERO + "\n  rfl\n");
    private static final String NEXT = "正文第 3 行的零值已写。第 1 行的一般式试编未过，从 Solution.lean 第 2 行续写分配律。";
    private static final String PROGRESS = """
            {"status":"INCOMPLETE","summary":"已保存两份草稿，一般式尚未证明。","quote":"一般式尚未证明。",
             "gaps":["%s"],"data":{"claims":[]}}
            """.formatted(NEXT).strip();
    private static final String COMPLETE = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。","quote":"全文所有数学结论均已完成形式化证明。",
             "gaps":[],"data":{"claims":[
             {"line":1,"statement":"%s","target":"Progress.total","premises":"无","evidenceLine":2},
             {"line":3,"statement":"%s","target":"Progress.zero","premises":"无","evidenceLine":4}]}}
            """.formatted(FIRST, SECOND).strip();

    @Test void resumesSavedSourcesAfterEmptyProgressInventoryAndAdvancesToReview(@TempDir Path home) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        Path profile = home.resolve("profile");
        ResponsesJourney.selectDirect(profile);
        UUID owner;
        try (var advisor = SyntheticAdvisor.open(home, profile, 0)) {
            owner = advisor.addAccount("合成研究账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
        }
        var book = new Notebook(home, profile);
        var card = book.topics().add("Doubling", "What is twice a natural number?");
        String id = book.startReviewed(card, "leanprover/lean4:v4.37.1", 2, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Doubling", FIRST + "\nProof. Apply distributivity.\n" + SECOND + "\nProof. Evaluate at zero.");
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("all", "核对一般式和零值。"));
        String revision = Stage.revisionOf(book, id);
        var delivery = (ObjectNode) JSON.readTree(COMPLETE);
        var data = (ObjectNode) delivery.required("data");
        var sources = new ProofSources(FILES.challenge(), FILES.solution(), data.required("claims").toString());
        data.put("claims", "@lean/claims.json");
        var calls = new ArrayList<UUID>();
        var model = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 5) {
                    // Bound the scenario at the next review group without a pause, stop or second grant.
                    assertTrue(independent && search);
                    assertTrue(message.instructions().contains("同版 Lean 与本机 Comparator 核验记录"));
                    return """
                            {"status":"INCOMPLETE","summary":"独立审稿仍在进行。","quote":"独立审稿仍在进行。",
                             "gaps":["尚未评完基础分。"],"data":{}}
                            """;
                }
                assertEquals(4, step);
                assertFalse(search);
                assertFalse(calls.contains(request));
                calls.add(request);
                var run = book.run(id).orElseThrow();
                assertEquals(revision, run.pending().revision());
                assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
                if (independent) {
                    assertEquals(3, calls.size());
                    var packet = JSON.readTree(message.input().substring(message.input().lastIndexOf('\n') + 1));
                    assertEquals(delivery.toString(), packet.required("originalReply").asText());
                    assertTrue(packet.required("context").asText().contains(FILES.solution()));
                    var execution = JSON.readTree(packet.required("execution").asText());
                    assertEquals(2, execution.required("claims").size());
                    assertEquals(2, execution.required("runs").size());
                    for (var tool : execution.required("runs")) assertEquals(0, tool.required("exitCode").intValue());
                    return ProofVerdictTest.pass(message.input());
                }
                assertTrue(ClaimDesk.automatic(book, id, 1, profile).isEmpty());
                for (String file : List.of("research/proofs/candidates/v1.json", "lean/Challenge.lean",
                        "lean/Solution.lean", ProofStageInventory.CLAIMS))
                    assertTrue(book.store().readEvidence(id, file).isEmpty(), file);
                assertTrue(message.instructions().contains("{\"claims\":[]}"));
                if (run.used() == 0) return PROGRESS;
                assertEquals(1, run.used());
                assertTrue(message.instructions().contains("已恢复上轮未核定草稿"));
                assertTrue(message.instructions().contains("lean/Solution.lean 匹配 2 行"));
                assertTrue(message.instructions().contains("@lean/claims.json"));
                assertTrue(message.input().contains(PROGRESS));
                assertTrue(message.input().contains("尚未明确完成全文形式化"));
                assertFalse(message.input().contains("请逐行清点全文数学结论，提交非空 claims"));
                var scratch = new ProofScratch(profile, id, revision, owner.toString(), "DIRECT");
                assertEquals(new ProofScratch.Draft(FILES.challenge(), FILES.solution().replace(
                        "rw [Nat.add_mul, Nat.one_mul]", "rfl"), sources.claims()), scratch.load().orElseThrow());
                return delivery.toString();
            }
        };
        var progress = new JourneyProgress();
        var proofs = new ProofStage().onVerification(progress::verificationStarted);
        var stages = Map.<Integer, Stage>of(4, proofs, 5, new ReviewStage());
        ResearchRun stopped;
        String previous = System.setProperty(ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try (var peer = new ResponsesJourney(home, profile, id, AuditJourneyTest.ORIGIN, sources, AuditJourneyTest.PREPRINT);
             var pilot = new ResearchPilot(book, home, profile, 1, stages, progress::accept)) {
            stopped = progress.await(pilot.start(ready, 35, revision, peer.channel(model)), book, id);
            peer.verifyRequests();
            progress.verifyRounds(stopped);
        } finally {
            if (previous == null) System.clearProperty(ROOT);
            else System.setProperty(ROOT, previous);
        }
        assertEquals(5, stopped.step(), stopped.gaps()::toString);
        var tools = progress.events.stream().filter(ResearchPilot.Progress::tool).toList();
        assertTrue(tools.stream().allMatch(e -> e.step() == 4 && e.id().equals(id)));
        assertTrue(tools.stream().anyMatch(e -> e.attempt() == 1 && e.activity().contains("清单草稿 2 项")));
        assertTrue(tools.stream().anyMatch(e -> e.attempt() == 2 && e.activity().contains("Lean 试编中")));
        assertFalse(progress.events.stream().toList().getLast().tool());
        assertEquals(ResearchRun.Status.LIMIT, stopped.status(), stopped.gaps()::toString);
        assertTrue(stopped.skipped().isEmpty());
        assertEquals(3, calls.size());
        var events = stopped.history().stream().filter(e -> e.step() == 4 && e.report() != null).toList();
        assertEquals(List.of(ResearchRun.Action.RETRY, ResearchRun.Action.PASS),
                events.stream().map(ResearchRun.Event::action).toList());
        var first = events.getFirst().report();
        assertTrue(first.receipts().isEmpty());
        assertTrue(first.unresolved().contains(NEXT));
        assertTrue(first.localGaps().stream().anyMatch(gap -> gap.contains("尚未明确完成全文形式化")));
        var verified = events.getLast().report();
        assertTrue(verified.gaps(4).isEmpty());
        assertEquals(List.of(calls.getLast().toString()), verified.receipts().stream()
                .filter(r -> r.check() == StepReport.Check.MODEL_OPINION).map(StepReport.Receipt::source).toList());
        var reopened = new Notebook(home, profile);
        assertEquals(stopped, reopened.run(id).orElseThrow());
        assertTrue(ProofStage.current(new Stage.Context(reopened, home, profile, stopped, 1, 35, revision)));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
        var inventory = ClaimDesk.automatic(reopened, id, 1, profile).orElseThrow();
        assertEquals(List.of("Progress.total", "Progress.zero"), inventory.rows().stream().map(ClaimDesk.Row::target).toList());
        assertArrayEquals(FILES.solution().getBytes(UTF_8), reopened.store().readEvidence(id, "lean/Solution.lean").orElseThrow());
    }

    private sealed interface Milestone {}
    private record Round(int step, int group, int attempt) implements Milestone {}
    private record Verification(int claims) implements Milestone {}

    // The second round repairs and trial-compiles the draft before the full isolated replay.
    // Only the next expected milestone renews the wait, never tool output or repeated progress.
    private static final class JourneyProgress {
        private static final List<Milestone> EXPECTED = List.of(
                new Round(4, 1, 1), new Round(4, 1, 2), new Verification(2), new Round(5, 1, 1), new Round(5, 1, 2));
        private final ConcurrentLinkedQueue<ResearchPilot.Progress> events = new ConcurrentLinkedQueue<>();
        private final LinkedBlockingQueue<Optional<Milestone>> changes = new LinkedBlockingQueue<>();
        private Round current;
        private int index;

        synchronized void accept(ResearchPilot.Progress event) {
            events.add(event);
            if (event.tool()) return;
            var next = new Round(event.step(), event.group(), event.attempt());
            if (next.equals(current)) return;
            current = next;
            changes.add(Optional.of(next));
        }

        void verificationStarted(int claims) {
            changes.add(Optional.of(new Verification(claims)));
        }

        ResearchRun await(CompletionStage<ResearchRun> journey, Notebook book, String id)
                throws InterruptedException, ExecutionException, IOException {
            var completed = journey.toCompletableFuture();
            completed.whenComplete((_, _) -> changes.add(Optional.empty()));
            while (true) {
                var change = changes.poll(300, TimeUnit.SECONDS);
                if (change == null) {
                    var saved = book.run(id).orElseThrow();
                    return fail("Proof journey stalled after " + EXPECTED.subList(0, index)
                            + ", saved step=" + saved.step() + " group=" + saved.group() + " used=" + saved.used()
                            + " status=" + saved.status() + " gaps=" + saved.gaps());
                }
                if (change.isEmpty()) return completed.get();
                assertTrue(index < EXPECTED.size(), () -> "Unexpected extra milestone " + change.get());
                assertEquals(EXPECTED.get(index++), change.get());
            }
        }

        void verifyRounds(ResearchRun done) {
            assertEquals(EXPECTED.size(), index, done.gaps()::toString);
            assertEquals(EXPECTED.stream().filter(Round.class::isInstance).toList(),
                    done.history().stream().filter(e -> e.action() == ResearchRun.Action.DISPATCH)
                            .map(e -> new Round(e.step(), e.group(), e.attempt().number())).toList());
        }
    }
}
