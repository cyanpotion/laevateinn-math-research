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
    private static final String PROBLEM = "正文要求任意自然数，形式化声明只证明零值，命题已被弱化。";
    private static final String FEEDBACK = "模型复核未通过。" + PROBLEM;

    private static String complete(boolean propose) {
        var reply = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", "本版全文所有数学结论均已完成形式化证明。").put("quote", "本版全文所有数学结论均已完成形式化证明。");
        reply.putArray("gaps");
        var data = reply.putObject("data");
        var claims = data.putArray("claims");
        if (propose) {
            claims.addObject().put("line", 1).put("statement", CLAIM).put("target", "Example.zero")
                    .put("premises", "无").put("evidenceLine", 2);
            data.putArray("declarations").addObject().put("target", "Example.zero").put("statement", WEAK).put("proof", "rfl");
        }
        return reply.toString();
    }

    enum Next { INCOMPLETE, SAME_FILES, DAMAGED_RECEIPT }

    @ParameterizedTest @EnumSource(Next.class)
    void nativeSuccessOnAWeakerClaimDoesNotAdvanceAfterAnIndependentObjection(Next next, @TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String lock = LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline()).orElseThrow();
        String id = book.start(book.topics().add("Addition", "Does adding zero preserve every number?").id(), lock, 3).id();
        book.saveArticle(id, 0, "Addition", CLAIM + "\nProof. Apply the defining equation for addition.");
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 3).instruct("all", "请核对定理的完整量词。"));
        var calls = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(4, step);
                assertFalse(search);
                assertFalse(calls.contains(request));
                calls.add(request);
                var pending = book.run(id).orElseThrow().pending();
                if (independent) {
                    assertTrue(pending.number() == 2 || pending.number() == 3);
                    assertEquals(2 * pending.number() - 1, calls.size());
                    var prompt = message.input();
                    var packet = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
                    assertTrue(packet.required("context").asText().contains(CLAIM));
                    assertTrue(packet.required("context").asText().contains(WEAK));
                    assertEquals(complete(false), packet.required("originalReply").textValue());
                    var evidence = JSON.readTree(packet.required("execution").textValue());
                    assertEquals("native", evidence.required("mode").textValue());
                    var runs = evidence.required("runs");
                    assertEquals(2, runs.size());
                    assertEquals(Set.of("LEAN", "COMPARATOR"), runs.valueStream()
                            .map(run -> run.required("tool").textValue()).collect(Collectors.toSet()));
                    for (var run : runs) {
                        assertEquals(0, run.required("exitCode").asInt(-1));
                        assertFalse(run.required("timedOut").asBoolean(true));
                    }
                    return ProofVerdictTest.reject(prompt, "semantics", "FAIL", PROBLEM);
                }
                assertEquals(pending.number() == 3 ? 4 : pending.number(), calls.size());
                if (pending.number() < 3) return complete(pending.number() == 1);
                assertTrue(previousAttempts(4).contains(FEEDBACK));
                assertTrue(message.input().contains(FEEDBACK));
                if (next == Next.DAMAGED_RECEIPT) {
                    var ctx = new Stage.Context(book, home, profile, book.run(id).orElseThrow(), 1, 70, revision);
                    assertTrue(ProofStage.current(ctx));
                    ProfileFiles.write(profile, "proof-checks", ProofStageInventory.key(ctx) + ".json", new byte[]{0});
                    assertFalse(ProofStage.current(ctx));
                }
                if (next != Next.INCOMPLETE) return complete(false);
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
                return StageHistory.read(profile, id, step, "synthetic", "offline");
            }
        };
        String previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        var checks = new ArrayList<String>();
        var stage = new ProofStage((root, inventory) -> {
            checks.add(inventory.session());
            return LocalProofVerifier.verifyForProfile(profile, root, inventory);
        });
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, stage), ignored -> {})) {
            var proposed = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.BLOCKED, proposed.status(), proposed.gaps()::toString);
            String form = ClaimDesk.template(book, id, 1, home, profile);
            assertTrue(form.contains("Example.zero") && form.contains(WEAK));
            ClaimDesk.save(book, id, 1, home, profile, form.replace("启用候选=否", "启用候选=是")
                    .replace("全文核定=否", "全文核定=是"));
            assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
            var resumed = pilot.change(id, ResearchRun::recover);
            var stopped = pilot.start(resumed, 70, revision, channel).toCompletableFuture().get(300, TimeUnit.SECONDS);
            assertEquals(next == Next.INCOMPLETE ? 4 : 5, calls.size(), stopped.gaps()::toString);
            assertEquals(next == Next.DAMAGED_RECEIPT ? 2 : 1, checks.size());
            assertEquals(checks.size(), checks.stream().distinct().count());
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            assertEquals(4, stopped.step());
            assertTrue(stopped.history().stream().noneMatch(e -> e.step() == 5 || e.action() == ResearchRun.Action.PASS));
            var decisions = stopped.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY).toList();
            assertEquals(2, decisions.size());
            var rejected = decisions.getFirst().report();
            assertEquals(StepReport.Meaning.INCOMPLETE, rejected.meaning());
            assertTrue(rejected.localGaps().contains(FEEDBACK));
            assertTrue(rejected.receipts().isEmpty());
            var reopened = new Notebook(home, profile);
            assertEquals(stopped, reopened.run(id).orElseThrow());
            assertTrue(ProofStage.current(new Stage.Context(reopened, home, profile, stopped, 1, 70, revision)));
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }
}
