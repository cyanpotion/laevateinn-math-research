package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceBlindRetryJourneyTest {
    private static final String SEALED = "初核独有的版本比对";
    private static final String OLD = "退回表独有的判断";
    private static final String BLIND_GAP = "独审仍缺勘误通知";
    private static final String MAIN_GAP = "主笔还要对照出版方记录";
    private static final String ISSUE = "I1-R1-PENDING";
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id, revision, rules;
    private final ReferenceStage stage = new ReferenceStage();

    private Stage.Context reserve(ResearchRun run) throws IOException {
        var pending = book.saveRun(id, run.dispatch(revision, rules, ResearchRun.CallIds.random()));
        return new Stage.Context(book, home, profile, pending, 1, 70, revision);
    }

    private static Stage.Answer reader(Stage.Context context, ObjectNode data, boolean blind, Meaning meaning) {
        var calls = context.run().pending().calls();
        var start = Instant.EPOCH.plusSeconds(context.run().history().size() * 5L + (blind ? 0 : 2));
        return new Stage.Answer(data, (blind ? calls.independent() : calls.coordinator()).toString(),
                true, start, start.plusMillis(1), blind, meaning, List.of(ORIGIN));
    }

    private ResearchRun finish(Stage.Context context, Stage.Evidence checked, List<String> gaps) throws IOException {
        var unresolved = new ArrayList<>(gaps);
        unresolved.addAll(checked.gaps());
        if (!gaps.isEmpty()) unresolved.add(ResearchPilot.INDEPENDENT_INCOMPLETE);
        var report = new StepReport(revision, "本轮尚未查清。",
                checked.requiresPlayer() ? Meaning.BLOCKED : Meaning.INCOMPLETE, "", unresolved,
                checked.receipts(), unresolved.size() - gaps.size());
        return book.saveRun(id, context.run().finish(context.run().pending().id(), report));
    }

    private ResearchRun afterSeal() throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Is a tree connected?").id(), "", 4).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        revision = Stage.revisionOf(book, id);
        rules = book.rules().snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var run = afterProofSkip(id, revision, 4);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未审阅"));
        }
        var first = reserve(run.skip());
        var sealed = stage.apply(first, reader(first, audit(SEALED, ORIGIN), false, Meaning.INCOMPLETE), null);
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        return finish(first, sealed, List.of());
    }

    private ResearchRun incomplete(Meaning comparisonStatus) throws Exception {
        var second = reserve(afterSeal());
        var data = audit(OLD, ORIGIN);
        data.withArray("pending").add("R1");
        var comparison = compare();
        comparison.withArray("pending").add("R1");
        var failure = stage.apply(second, reader(second, comparison, false, comparisonStatus),
                reader(second, data, true, Meaning.INCOMPLETE));
        assertEquals(List.of(Check.COMMIT), failure.receipts().stream().map(StepReport.Receipt::check).toList(),
                failure.gaps()::toString);
        return finish(second, failure, List.of(MAIN_GAP, BLIND_GAP));
    }

    @Test void incompleteReadersCannotReplaceTheSealedTableOrTeachTheNextBlindReader() throws Exception {
        resume(incomplete(Meaning.INCOMPLETE));
    }

    @Test void completeComparisonWithAnUnfinishedBlindAuditRetainsOnlyTheInitialSeal() throws Exception {
        resume(afterSeal());
    }

    private static String lesson(String input) {
        var code = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
        assertTrue(code.find());
        return """
                {"status":"COMPLETE","summary":"已完成","quote":"已完成","gaps":[],
                 "data":{"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s",
                 "anchor":"%s","judgment":"起初以为所有树都含至少一条边。",
                 "discovery":"单顶点树没有边，必须区分顶点数量。","scope":"适用于允许单顶点的有限树。",
                 "nextCheck":"先核对单顶点的边界情形。"}}
                """.formatted(code.group(1), SECOND);
    }

    private void resume(ResearchRun ready) throws Exception {
        boolean mixed = ready.history().getLast().attempt().number() == 1;
        book = new Notebook(home, profile);
        assertEquals(ready, book.run(id).orElseThrow());
        var readers = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                String input = message.input();
                if (step == 7) return lesson(input);
                assertEquals(6, step);
                var pending = book.run(id).orElseThrow().pending();
                int turn = pending.number();
                if (!search) {
                    assertEquals(4, turn);
                    assertTrue(independent);
                    assertTrue(input.contains(SEALED) && input.contains(ISSUE));
                    assertFalse(input.contains(OLD));
                    return ReferenceVerdictTest.pass(input);
                }
                if (independent) {
                    assertEquals(pending.calls().independent(), request);
                    readers.add(request);
                    for (String hidden : List.of(SEALED, ISSUE, MAIN_GAP, BLIND_GAP, OLD, "后续缺口"))
                        assertFalse((message.instructions() + input).contains(hidden), hidden);
                    if (turn == 2) {
                        var unfinished = audit(OLD, ORIGIN);
                        unfinished.putArray("omissions");
                        unfinished.withArray("pending").add("R1");
                        ((ObjectNode) unfinished.at("/rows/0/checks/CORRECTIONS")).put("result", "PENDING");
                        return incompleteReply(unfinished, BLIND_GAP);
                    }
                    if (turn == 3) return incompleteReply(audit(OLD, ORIGIN), BLIND_GAP + "，后续缺口");
                    return completeReply(audit("新盲核核实定义。", ORIGIN), "本版独立盲核已完成。");
                }
                if (turn == 2) {
                    assertTrue(input.contains(SEALED) && input.contains(OLD));
                    var comparison = compare();
                    comparison.putArray("omissions");
                    comparison.withArray("rulings").addObject().put("id", "R1").put("metric", "CORRECTIONS")
                            .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS").put("basis", OLD);
                    return completeReply(comparison, "本版全篇参考文献及引用均已核验完成，无遗留问题。");
                }
                assertTrue(input.contains(SEALED) && input.contains(ISSUE), "Must compare against the sealed initial");
                assertTrue(input.contains(BLIND_GAP));
                if (mixed) assertTrue(input.contains("I1-R1-CORRECTIONS"));
                if (!mixed || turn == 4) assertTrue(input.contains(MAIN_GAP));
                if (turn == 3) return incompleteReply(compare(), MAIN_GAP + "，后续缺口");
                assertTrue(input.contains("后续缺口"));
                assertFalse(input.contains(OLD));
                var decision = compare();
                for (String issue : mixed ? List.of(ISSUE, "I1-R1-CORRECTIONS") : List.of(ISSUE)) {
                    decision.withArray("rechecks").addObject().put("id", issue).put("now", "R1")
                            .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS")
                            .put("basis", "核对出版方勘误通知与登记原文，定义未变。");
                }
                return completeReply(decision, "本版全篇参考文献及引用均已核验完成，无遗留问题。");
            }
        };
        ResearchRun done;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, stage, 7, new LessonsStage()), e -> {})) {
            done = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
        assertEquals(mixed ? 3 : 2, readers.stream().distinct().count());
        var rounds = done.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(4, rounds.size());
        var rejected = rounds.get(1);
        assertEquals(ResearchRun.Action.RETRY, rejected.action());
        assertEquals(Meaning.INCOMPLETE, rejected.report().meaning());
        assertEquals(List.of(Check.COMMIT), rejected.report().receipts().stream().map(StepReport.Receipt::check).toList());
        assertEquals(mixed ? "COMPLETE" : "INCOMPLETE",
                ReferenceStageArchive.committed(book, id, rejected).at("/coordinator/meaning").textValue());
        var reopened = new Notebook(home, profile);
        var result = ReferenceStage.verifiedPublication(reopened, id, rounds.getLast());
        assertEquals(rounds.getFirst().attempt().id(), result.comparison().path("initialAttempt").asText());
        assertEquals(readers.getLast().toString(), result.comparison().at("/blind/session").asText());
        assertTrue(result.seal().toString().contains(SEALED));
        assertFalse(result.comparison().toString().contains(OLD));
    }

    @Test void staleInstructionsRulesOrOriginalsCannotResumeTheBlindRound() throws Exception {
        var ready = incomplete(Meaning.INCOMPLETE);
        assertFalse(stage.needsIndependent(new Stage.Context(book, home, profile, ready, 1, 70, revision + "-changed")));
        var edited = ready.instruct("recheck", "从头复点全部引文");
        assertFalse(stage.needsIndependent(new Stage.Context(book, home, profile, edited, 1, 70, revision)));
        var retry = reserve(ready);
        assertTrue(stage.needsIndependent(retry));
        String path = book.rules().snapshot(6, RuleLoader.Role.COORDINATOR).paths().iterator().next();
        var policy = home.resolve("math_research_public").resolve(path);
        String bundled = Files.readString(policy);
        Files.writeString(policy, bundled + "\n修订本轮核验规范。\n");
        assertThrows(IOException.class, () -> stage.needsIndependent(retry));
        Files.writeString(policy, bundled);
        assertTrue(stage.needsIndependent(retry));
        Files.write(home.resolve("local-source.pdf"), PaperPdf.draft("Trees", QUOTE + " in a revised version."));
        assertFalse(stage.needsIndependent(retry));
        assertFalse(stage.context(retry).contains(SEALED));
        assertTrue(stage.context(retry).contains(ISSUE));
    }

    @Test void aCoordinatorClaimingCompletionCannotTurnAnUnfinishedBlindAuditIntoARetryLink() throws Exception {
        var ready = incomplete(Meaning.COMPLETE);
        var context = reserve(ready);
        assertFalse(stage.needsIndependent(context));
        String hint = stage.context(context);
        assertFalse(hint.contains(SEALED));
        assertTrue(hint.contains(ISSUE));
    }

    @Test void unsafeGapsAreWithheldWithoutDroppingTheOtherFindings() {
        var calls = ResearchRun.CallIds.random();
        var attempt = new ResearchRun.Attempt("local-attempt", 6, 1, 2, "edition", "policy", 0, calls);
        String hint = ReferenceStage.retryGaps(List.of(MAIN_GAP, "会话号=synthetic-marker", BLIND_GAP,
                "上次检索 " + calls.independent(), "上轮 " + attempt.id()), attempt);
        assertTrue(hint.contains(MAIN_GAP) && hint.contains(BLIND_GAP));
        assertFalse(hint.contains("synthetic-marker"));
        assertFalse(hint.contains(calls.independent().toString()));
        assertFalse(hint.contains(attempt.id()));
        assertTrue(hint.contains("已隐藏"));
    }

    private static ObjectNode pending(int trial) {
        var data = audit(OLD + trial, ORIGIN);
        data.withArray("pending").add("R1");
        ((ObjectNode) data.at("/rows/0/checks/CORRECTIONS")).put("result", "PENDING");
        if (trial == 2 || trial == 3) ((ObjectNode) data.at("/rows/0/checks/METADATA")).put("result", "PENDING");
        return data;
    }

    @Test void aResealAfterAnOlderUnlinkedBlindFailureDoesNotEraseItsBestCoverage() throws Exception {
        var earlier = reserve(afterSeal());
        var index = ReferenceStageInventory.read(earlier);
        // Older clients wrote a rejection with a COMMIT only, without an unfinishedBlind link.
        var packet = ReferenceStageArchive.packet(earlier, reader(earlier, compare(), false, Meaning.COMPLETE),
                reader(earlier, pending(1), true, Meaning.INCOMPLETE), Set.of(ISSUE, "I1-R1-CORRECTIONS"));
        packet.put("manifest", index.manifest()).put("pdf", index.pdfHash()).put("gap", ReferenceStageArchive.BLIND_GAP);
        var sites = packet.putObject("manuscriptSites");
        index.sites().forEach((id, site) -> sites.put(id, site.locator()));
        var rejected = new Stage.Evidence(revision, List.of(ReferenceStageArchive.save(earlier, packet)),
                List.of(ReferenceStageArchive.BLIND_GAP));
        var reseal = reserve(finish(earlier, rejected, List.of(BLIND_GAP)));
        assertFalse(stage.needsIndependent(reseal));
        var sealed = stage.apply(reseal, reader(reseal, audit("重核", ORIGIN), false, Meaning.INCOMPLETE), null);
        var ready = finish(reseal, sealed, List.of());
        for (int trial : List.of(2, 3)) {
            if (ready.status() == ResearchRun.Status.LIMIT) ready = book.saveRun(id, ready.extend());
            var ctx = reserve(ready);
            assertTrue(stage.needsIndependent(ctx));
            assertFalse(stage.context(ctx).contains(SEALED));
            var evidence = stage.apply(ctx, reader(ctx, compare(), false, Meaning.INCOMPLETE),
                    reader(ctx, pending(trial), true, Meaning.INCOMPLETE));
            assertEquals(trial == 3, evidence.requiresPlayer());
            ready = finish(ctx, evidence, List.of(BLIND_GAP + trial));
        }
        assertTrue(ready.awaitingReferenceChoice());
        assertTrue(ready.referenceChoiceReason().contains("6/7"), ready.referenceChoiceReason());
    }

    @Test void noNewBestPausesAndManualRetryKeepsOnlyTheSealAcrossGroupsAndRestarts() throws Exception {
        var ready = afterSeal();
        var readers = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                String input = message.input();
                if (step == 7) return lesson(input);
                assertEquals(6, step);
                if (!search) {
                    assertEquals(5, readers.size());
                    assertTrue(independent && input.contains(SEALED) && !input.contains(OLD));
                    return ReferenceVerdictTest.pass(input);
                }
                if (independent) {
                    readers.add(request);
                    for (String hidden : List.of(SEALED, OLD, BLIND_GAP, ISSUE, ResearchRun.REFERENCE_CHOICE))
                        assertFalse((message.instructions() + input).contains(hidden), hidden);
                    if (readers.size() < 5) return incompleteReply(pending(readers.size()), BLIND_GAP + readers.size());
                    return completeReply(audit("重新查明。", ORIGIN), "本版独立盲核已完成。");
                }
                assertTrue(input.contains(SEALED), "Re-running the initial audit would discard previous progress");
                if (readers.size() < 5) return incompleteReply(compare(), MAIN_GAP + readers.size());
                var decision = compare();
                for (var key : List.of(ISSUE, "I1-R1-CORRECTIONS", "I1-R1-METADATA")) {
                    assertTrue(input.contains(key), key);
                    decision.withArray("rechecks").addObject().put("id", key).put("now", "R1")
                            .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS")
                            .put("basis", "按出版方原始书目与勘误记录核实，定义未变。");
                }
                return completeReply(decision, "本版全篇参考文献及引用均已核验完成，无遗留问题。");
            }
        };
        for (int trial : List.of(3, 4, 5)) {
            try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, stage, 7, new LessonsStage()), e -> {})) {
                ready = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
            }
            assertEquals(trial, readers.size());
            assertEquals(trial, readers.stream().distinct().count());
            book = new Notebook(home, profile);
            assertEquals(ready, book.run(id).orElseThrow());
            if (trial == 5) break;
            assertTrue(ready.awaitingReferenceChoice(), ready.gaps()::toString);
            var rejected = ready.history().getLast();
            assertEquals(ResearchRun.Action.BLOCK, rejected.action());
            assertEquals(List.of(Check.COMMIT), rejected.report().receipts().stream().map(StepReport.Receipt::check).toList());
            String gap = rejected.report().localGaps().getFirst();
            assertTrue(gap.startsWith(ResearchRun.REFERENCE_CHOICE) && gap.contains(trial + " 次")
                    && gap.contains("6/7") && gap.contains("R1") && gap.contains("撤稿及勘误"), gap);
            assertFalse(gap.contains(OLD));
            ready = book.saveRun(id, ready.retryReferences());
            assertEquals(trial == 3 ? ResearchRun.Action.EXTEND : ResearchRun.Action.RECOVER,
                    ready.history().getLast().action());
        }
        assertEquals(ResearchRun.Status.SHELVED, ready.status(), ready.gaps()::toString);
        var rounds = ready.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        var result = ReferenceStage.verifiedPublication(book, id, rounds.getLast());
        assertEquals(rounds.getFirst().attempt().id(), result.comparison().path("initialAttempt").asText());
        assertEquals(readers.getLast().toString(), result.comparison().at("/blind/session").asText());
    }

    private static String incompleteReply(ObjectNode data, String gap) {
        var result = JSON.createObjectNode().put("status", "INCOMPLETE").put("summary", gap).put("quote", gap);
        result.putArray("gaps").add(gap);
        return result.set("data", data).toString();
    }

    private static String completeReply(ObjectNode data, String summary) {
        var result = JSON.createObjectNode().put("status", "COMPLETE").put("summary", summary).put("quote", summary);
        result.putArray("gaps");
        return result.set("data", data).toString();
    }
}
