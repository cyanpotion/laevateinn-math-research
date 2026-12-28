package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic coordinator, real isolated compiler. Neither proposal has permission to start verification. */
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ResearchPilotLeanTrialTest {
    private static final Path GAME = Path.of(".");
    private static final String COMPLETE = "本版全文所有数学结论均已完成形式化证明。";
    private static final String CLAIM = "Theorem 1. Each natural number equals itself.";
    private static final String HEAD = "theorem Trial.identity (n : Nat) : n = n := by";
    private static final String CHALLENGE = HEAD + " sorry\n";
    private static final String SOLUTION = HEAD + "\n  rfl\n";
    private static final String CANDIDATE = "research/proofs/candidates/v1.json";

    private static String reply() {
        var reply = JSON.createObjectNode().put("status", "COMPLETE").put("summary", COMPLETE).put("quote", COMPLETE);
        reply.putArray("gaps");
        reply.putObject("data").putArray("claims").addObject()
                .put("line", 1).put("statement", CLAIM).put("target", "Trial.identity")
                .put("premises", "无").put("evidenceLine", 2);
        return reply.toString();
    }

    @Test void exitZeroWithSorryReturnsDiagnosticsToTheNextRoundBeforeOfferingOnlyTheRepair(@TempDir Path home)
            throws Exception {
        Path profile = home.resolve("profile");
        Path collection = home.resolve("collection");
        var book = new Notebook(GAME, profile, collection);
        String id = book.start(book.topics().add("Identity", "Check reflexivity.").id(), "leanprover/lean4:v4.37.1", 3).id();
        book.saveDraft(id, "Identity", CLAIM + "\nProof. By reflexivity.");
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 3).instruct("all", "逐项核对全文结论。"));
        String revision = Stage.revisionOf(book, id);
        var requests = new ArrayList<UUID>();
        var feedback = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("No search, external request or independent review is expected");
            }

            @Override public String previousAttempts(int step) {
                assertEquals(4, step);
                return String.join("\n", feedback);
            }

            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) throws IOException {
                assertFalse(search);
                assertTrue(proofFiles);
                assertEquals(4, step);
                assertEquals(revision, current);
                assertEquals(ResearchRun.Status.PENDING, book.run(id).orElseThrow().status());
                assertTrue(book.store().readEvidence(id, CANDIDATE).isEmpty());
                assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
                assertFalse(requests.contains(request));
                requests.add(request);
                assertTrue(requests.size() <= 2);
                if (requests.size() == 2) {
                    assertEquals(1, feedback.size());
                    var first = feedback.getFirst();
                    assertTrue(first.contains("exit=0") && first.contains("warning") && first.contains("sorry"), first);
                    assertTrue(first.contains("lean/Solution.lean") && first.contains("truncated=false"), first);
                    assertTrue(message.input().contains(first));
                }
                var files = new ProofSources(CHALLENGE, requests.size() == 1 ? HEAD + "\n  sorry\n" : SOLUTION);
                return new ResearchPilot.Response(reply(), List.of(), files);
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                assertEquals(4, step);
                assertEquals(requests.getLast(), request);
                assertEquals(revision, current);
                assertEquals(reply(), text);
                OutboundMaterial.check(evidence, true);
                assertFalse(evidence.contains(home.toString()));
                feedback.add(evidence);
            }
        };
        var stage = new ProofStage((_, _) -> { throw new AssertionError("Unapproved proof replay"); });
        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(4, stage), _ -> { })) {
            stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(300, TimeUnit.SECONDS);
        }
        assertEquals(2, requests.size());
        assertEquals(2, feedback.size());
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
        assertEquals(4, stopped.step());
        assertEquals(2, stopped.used());
        var reports = stopped.history().stream().filter(event -> event.report() != null).toList();
        assertEquals(List.of(ResearchRun.Action.RETRY, ResearchRun.Action.BLOCK),
                reports.stream().map(ResearchRun.Event::action).toList());
        assertTrue(reports.stream().allMatch(event -> event.report().receipts().isEmpty()));

        var reopened = new Notebook(GAME, profile, collection);
        assertEquals(stopped, reopened.run(id).orElseThrow());
        var candidate = JSON.readTree(reopened.store().readCommittedEvidence(id, CANDIDATE, 1 << 20).orElseThrow());
        assertEquals(CHALLENGE, candidate.path("challenge").textValue());
        assertEquals(SOLUTION, candidate.path("solution").textValue());
        assertTrue(ClaimDesk.template(reopened, id, 1, GAME, profile).contains("启用候选=否"));
        assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
        for (String file : List.of("lean/Challenge.lean", "lean/Solution.lean", ProofStageInventory.CLAIMS))
            assertTrue(reopened.store().readEvidence(id, file).isEmpty(), file);
    }
}
