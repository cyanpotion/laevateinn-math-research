package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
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
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ProofReviewTranscriptTest {
    private static final Path GAME = Path.of(".");
    private static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final String CLAIM = "Theorem 1. If a natural number n is zero, then n + 1 equals one.";
    private static final String OBJECTION = "第 1 行定理使用了零值前提，原答复却称未用前提。请更正说明。";
    private static final String ORIGINAL = """
            {"status":"COMPLETE","summary":"未用前提。本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"%s","target":"Trial.succ","premises":"n = 0","evidenceLine":2}],
                     "declarations":[{"target":"Trial.succ","statement":"(n : Nat) (h : n = 0) : n + 1 = 1",
                                      "proof":"rw [h]"}]}}
            """.formatted(CLAIM);
    private static final String CORRECTED = ORIGINAL.replace("未用前提", "已使用零值前提")
            .replace("(h : n = 0)", "(hz : n = 0)").replace("rw [h]", "rw [hz]");

    @TempDir Path profile;
    private final List<String> writers = new ArrayList<>();
    private final List<JsonNode> readers = new ArrayList<>();
    private JsonNode replay;
    private String rejection;

    private ResearchRun delegate(Notebook book, ResearchRun ready, String revision) throws Exception {
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(profile, ready.id(), step, "fixture", "offline");
            }
            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, ready.id(), step, "fixture", "offline", request.toString(),
                        current, text, evidence);
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 5) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertEquals(4, step);
                assertFalse(search);
                String input = message.input();
                if (!independent) {
                    writers.add(input);
                    return ready.group() == 1 ? ORIGINAL : CORRECTED;
                }
                readers.add(JSON.readTree(input.substring(input.lastIndexOf('\n') + 1)));
                if (ready.group() != 1) return ProofVerdictTest.pass(input);
                rejection = ProofVerdictTest.reject(input, "premises", "FAIL", OBJECTION);
                return rejection;
            }
        };
        var proof = new ProofStage((root, inventory) -> {
            assertEquals(revision, inventory.revision());
            var outcome = LocalProofVerifier.verifyForProfile(profile, root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            replay = JSON.readTree(outcome.replayBytes());
            return outcome;
        });
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(4, proof, 5, new ReviewStage()), _ -> {})) {
            return pilot.start(ready, 70, revision, channel).toCompletableFuture().get(300, TimeUnit.SECONDS);
        }
    }

    @Test void restartRestoresTheEntireRejectedExchangeOnlyForTheWriter() throws Exception {
        var papers = profile.resolve("collection");
        var book = new Notebook(GAME, profile, papers);
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Successor", "Check the zero case.").id(), lock, 1).id();
        book.saveDraft(id, "Successor", CLAIM + "\nProof. Substitute zero for n.");
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "核对所用前提。"));
        String previous = System.setProperty(ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var first = delegate(book, ready, revision);
            assertEquals(4, first.step());
            assertEquals(ResearchRun.Action.RETRY, first.history().getLast().action(), first.gaps()::toString);
            assertEquals(1, readers.size());
            checkPacket(book, id, revision, ORIGINAL);
            String execution = readers.getFirst().required("execution").textValue();

            var reopened = new Notebook(GAME, profile, papers);
            var next = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
            var finished = delegate(reopened, next, revision);
            assertEquals(5, finished.step(), finished.gaps()::toString);
            assertEquals(2, writers.size());
            String retry = writers.getLast();
            assertTrue(retry.contains(CLAIM));
            assertTrue(retry.contains(ORIGINAL));
            assertTrue(retry.contains(execution));
            assertTrue(retry.contains(rejection));
            assertTrue(retry.contains("模型复核未通过。" + OBJECTION));

            assertEquals(2, readers.size());
            checkPacket(reopened, id, revision, CORRECTED);
            var fresh = readers.getLast();
            assertFalse(fresh.required("context").textValue().contains(ORIGINAL));
            assertFalse(fresh.required("context").textValue().contains(rejection));
            assertFalse(fresh.required("context").textValue().contains(execution));
            assertNotEquals(JSON.readTree(execution).at("/runs/0/inputs/solutionSha256"),
                    JSON.readTree(fresh.required("execution").textValue()).at("/runs/0/inputs/solutionSha256"));
        } finally {
            if (previous == null) System.clearProperty(ROOT);
            else System.setProperty(ROOT, previous);
        }
    }

    private void checkPacket(Notebook book, String id, String revision, String reply) throws IOException {
        var packet = readers.getLast();
        assertEquals(reply, packet.required("originalReply").textValue());
        String context = packet.required("context").textValue();
        String assignment = writers.getLast().split("\n以下为本篇同一步的历史", 2)[0];
        assertTrue(context.startsWith(assignment));
        assertTrue(context.contains(CLAIM) && context.contains("Proof. Substitute zero for n."));
        for (String file : List.of("Challenge.lean", "Solution.lean")) {
            byte[] source = book.store().readEvidence(id, "lean/" + file).orElseThrow();
            assertTrue(context.contains(new String(source, UTF_8)));
        }

        var evidence = JSON.readTree(packet.required("execution").textValue());
        assertEquals(revision, replay.required("revision").textValue());
        assertEquals(replay.required("nativeAudit"), evidence.required("nativeAudit"));
        assertEquals(2, evidence.required("runs").size());
        for (int i = 0; i < 2; i++) {
            var actual = replay.required("runs").required(i);
            var received = evidence.required("runs").required(i);
            assertEquals(i == 0 ? "LEAN" : "COMPARATOR", received.required("tool").textValue());
            assertEquals(0, actual.required("exitCode").asInt(-1));
            assertEquals(actual.required("exitCode"), received.required("exitCode"));
            assertEquals(actual.required("inputs"), received.required("inputs"));
            var output = received.has("output") ? received.get("output")
                    : evidence.at(received.required("outputRef").textValue());
            assertEquals(actual.required("output"), output);
            assertTrue(output.textValue().contains("Challenge.lean:") && output.textValue().contains("'Trial.succ'"));
        }
    }
}
