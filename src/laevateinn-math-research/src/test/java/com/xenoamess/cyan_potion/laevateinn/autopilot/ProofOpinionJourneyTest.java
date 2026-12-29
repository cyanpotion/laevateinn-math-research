package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ProofOpinionJourneyTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String CLAIM = "Theorem 1. Every natural number $n$ satisfies $n + 0 = n$.";
    private static final String WEAK = ": (0 : Nat) + 0 = 0";
    private static final String GENERAL = "(n : Nat) : n + 0 = n";
    private static final String PROBLEM = "正文要求任意自然数，形式化声明只证明零值，命题已被弱化。";
    private static final String FEEDBACK = "模型复核未通过。" + PROBLEM;

    private static String complete(String statement) {
        var reply = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", "本版全文所有数学结论均已完成形式化证明。").put("quote", "本版全文所有数学结论均已完成形式化证明。");
        reply.putArray("gaps");
        var data = reply.putObject("data");
        data.putArray("claims").addObject().put("line", 1).put("statement", CLAIM).put("target", "Example.zero")
                .put("premises", "无").put("evidenceLine", 2);
        data.putArray("declarations").addObject().put("target", "Example.zero").put("statement", statement)
                .put("proof", "rfl");
        return reply.toString();
    }

    private static String opinion(String prompt, String statement, ClaimDesk.Review submitted) throws IOException {
        var packet = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
        assertTrue(packet.required("context").asText().contains(CLAIM));
        assertTrue(packet.required("context").asText().contains("theorem Example.zero " + statement));
        assertEquals(complete(statement), packet.required("originalReply").textValue());
        var evidence = JSON.readTree(packet.required("execution").textValue());
        assertEquals("native", evidence.required("mode").textValue());
        var runs = evidence.required("runs");
        assertEquals(2, runs.size());
        assertEquals(Set.of("LEAN", "COMPARATOR"), runs.valueStream()
                .map(run -> run.required("tool").textValue()).collect(Collectors.toSet()));
        for (var run : runs) {
            assertEquals(0, run.required("exitCode").asInt(-1));
            assertFalse(run.required("timedOut").asBoolean(true));
            assertEquals(submitted.challengeSha256(), run.at("/inputs/challengeSha256").textValue());
        }
        if (GENERAL.equals(statement)) return ProofVerdictTest.pass(prompt);
        return ProofVerdictTest.reject(prompt, "semantics", "FAIL", PROBLEM);
    }

    enum Next { INCOMPLETE, SAME_FILES, DAMAGED_RECEIPT, CORRECTED }

    @ParameterizedTest @EnumSource(Next.class)
    void onlyAnIndependentlyApprovedCorrectionAdvancesAfterNativeSuccessOnAWeakerClaim(Next next, @TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        int limit = next == Next.CORRECTED ? 1 : 2;
        String id = book.start(book.topics().add("Addition", "Does adding zero preserve every number?").id(), lock, limit).id();
        book.saveArticle(id, 0, "Addition", CLAIM + "\nProof. Apply the defining equation for addition.");
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, limit).instruct("all", "请核对定理的完整量词。"));
        var calls = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean continueVerification() { return next == Next.CORRECTED; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 5) {
                    // Stop at the first peer-review request, after the proof decision has been saved.
                    assertEquals(Next.CORRECTED, next);
                    throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                }
                assertEquals(4, step);
                assertFalse(search);
                assertFalse(calls.contains(request));
                calls.add(request);
                var run = book.run(id).orElseThrow();
                int round = (run.group() - 1) * limit + run.pending().number();
                assertEquals(independent ? 2 * round : 2 * round - 1, calls.size());
                assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
                String statement = round == 2 && next == Next.CORRECTED ? GENERAL : WEAK;
                if (independent) {
                    assertFalse(message.input().contains("以下为本篇同一步的历史"));
                    assertFalse(message.input().contains("PREVIOUS_REPLAY"));
                    var submitted = ClaimDesk.automatic(book, id, 1, profile).orElseThrow();
                    return opinion(message.input(), statement, submitted);
                }
                if (round == 1) {
                    assertTrue(message.input().contains("PREVIOUS_REPLAY"));
                    return complete(WEAK);
                }
                assertTrue(previousAttempts(4).contains(FEEDBACK));
                assertTrue(message.input().contains(FEEDBACK));
                if (next == Next.DAMAGED_RECEIPT) {
                    var ctx = new Stage.Context(book, home, profile, run, 1, 70, revision);
                    assertTrue(ProofStage.current(ctx));
                    ProfileFiles.write(profile, "proof-checks", ProofStageInventory.key(ctx) + ".json", new byte[]{0});
                    assertFalse(ProofStage.current(ctx));
                }
                if (next != Next.INCOMPLETE) return complete(statement);
                return """
                        {"status":"INCOMPLETE","summary":"尚未修复量词。","quote":"尚未修复量词。",
                         "gaps":["需将零值推广至任意自然数。"],"data":{"claims":[]}}
                        """;
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, id, step, "synthetic", "offline", request.toString(), current, text, evidence);
            }

            @Override public String previousAttempts(int step) throws IOException {
                return "PREVIOUS_REPLAY\n" + (next == Next.CORRECTED ? "证".repeat(1_048_577) : "")
                        + StageHistory.read(profile, id, step, "synthetic", "offline");
            }
        };
        String previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        var checks = new ArrayList<String>();
        var stage = new ProofStage((root, inventory) -> {
            checks.add(inventory.session());
            return LocalProofVerifier.verifyForProfile(profile, root, inventory);
        });
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, stage, 5, new ReviewStage()), ignored -> {})) {
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(300, TimeUnit.SECONDS);
            assertEquals(next == Next.INCOMPLETE ? 3 : 4, calls.size(), stopped.gaps()::toString);
            assertEquals(next == Next.DAMAGED_RECEIPT || next == Next.CORRECTED ? 2 : 1, checks.size());
            assertEquals(checks.size(), checks.stream().distinct().count());
            var reopened = new Notebook(home, profile);
            var saved = reopened.run(id).orElseThrow();
            assertEquals(stopped, saved);
            assertTrue(ClaimDesk.reviewed(reopened, id, 1, profile).isEmpty());
            assertTrue(ClaimDesk.automatic(reopened, id, 1, profile).isPresent());
            var ctx = new Stage.Context(reopened, home, profile, saved, 1, 70, revision);
            assertTrue(ProofStage.current(ctx));
            var decisions = saved.history().stream().filter(e -> e.step() == 4 && e.report() != null).toList();
            assertEquals(2, decisions.size());
            assertEquals(ResearchRun.Action.RETRY, decisions.getFirst().action());
            var rejected = decisions.getFirst().report();
            assertEquals(StepReport.Meaning.INCOMPLETE, rejected.meaning());
            assertTrue(rejected.localGaps().contains(FEEDBACK));
            assertEquals(List.of(StepReport.Check.COMMIT), rejected.receipts().stream().map(StepReport.Receipt::check).toList());
            assertEquals(calls.get(1).toString(), rejected.receipts().getFirst().source());
            var second = decisions.getLast();
            if (next == Next.CORRECTED) {
                assertEquals(5, saved.step(), saved.gaps()::toString);
                assertEquals(1, saved.history().stream().filter(e -> e.action() == ResearchRun.Action.EXTEND).count());
                assertEquals(2, second.group());
                assertEquals(ResearchRun.Action.PASS, second.action());
                assertTrue(second.report().gaps(4).isEmpty());
                var receipts = second.report().receipts();
                assertEquals(List.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS,
                                StepReport.Check.MODEL_OPINION),
                        receipts.stream().map(StepReport.Receipt::check).toList());
                assertEquals(List.of(checks.getLast(), checks.getLast(), calls.getLast().toString()),
                        receipts.stream().map(StepReport.Receipt::source).toList());
                assertTrue(ProofStage.materialForCheck(ctx).context().contains(GENERAL));
            } else {
                assertEquals(ResearchRun.Status.LIMIT, saved.status());
                assertEquals(4, saved.step());
                assertTrue(saved.history().stream().noneMatch(e -> e.step() == 5 || e.action() == ResearchRun.Action.PASS));
                assertEquals(ResearchRun.Action.RETRY, second.action());
                assertEquals(StepReport.Meaning.INCOMPLETE, second.report().meaning());
                if (next != Next.INCOMPLETE) assertTrue(second.report().localGaps().contains(FEEDBACK));
                if (next == Next.INCOMPLETE) {
                    assertTrue(second.report().receipts().isEmpty());
                } else {
                    assertEquals(List.of(StepReport.Check.COMMIT),
                            second.report().receipts().stream().map(StepReport.Receipt::check).toList());
                    assertEquals(calls.getLast().toString(), second.report().receipts().getFirst().source());
                    assertNotEquals(rejected.receipts().getFirst().location(), second.report().receipts().getFirst().location());
                }
            }
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }
}
