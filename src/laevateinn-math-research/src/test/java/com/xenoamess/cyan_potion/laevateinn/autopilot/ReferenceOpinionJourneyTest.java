package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceOpinionJourneyTest {
    private enum Failure { PENDING, SOURCE_SUPPORT }
    private static final String PROBLEM = "原文未支持本条数学结论。";

    @ParameterizedTest
    @EnumSource(Failure.class)
    void unresolvedComparisonOrRejectedOpinionReachesOnlyTheNextCoordinator(Failure failure, @TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
                + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN);
        AuditJourneyTest.registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, 3);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        book.saveRun(id, run);
        var script = new AuditJourneyTest.Script(book, id, 1, home, profile);
        var requests = new HashSet<UUID>();
        var roles = new ArrayList<String>();
        String feedback = failure == Failure.PENDING ? "裁定待核 · C1" : "模型复核未通过。" + PROBLEM;
        var channel = new ResearchPilot.Channel() {
            private String initial, comparisonToRepair;

            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                throw new AssertionError("Every review request must be observed");
            }

            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) throws IOException {
                assertEquals(6, step);
                assertTrue(search);
                assertFalse(proofFiles);
                assertEquals(revision, current);
                assertTrue(requests.add(request));
                var pending = book.run(id).orElseThrow().pending();
                assertEquals(pending.calls().coordinator(), request);
                roles.add("main");
                assertTrue(message.input().contains("PREVIOUS_REPLAY"));
                if (pending.number() == 3) {
                    assertTrue(previousAttempts(step).contains(feedback));
                    assertTrue(message.input().contains(feedback));
                    return new ResearchPilot.Response(initial, List.of());
                }
                String reply = script.send(request, message, true, false, step);
                if (pending.number() == 1) initial = reply;
                else if (failure == Failure.SOURCE_SUPPORT) {
                    comparisonToRepair = reply;
                    reply = "bad-comparison-json";
                }
                else if (failure == Failure.PENDING) {
                    // Even an unequivocal positive summary cannot override an actual pending citation.
                    var comparison = new JsonMapper().readTree(reply);
                    ((ArrayNode) comparison.at("/data/pending")).add("C1");
                    reply = comparison.toString();
                }
                return new ResearchPilot.Response(reply, List.of());
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                assertEquals(6, step);
                assertTrue(requests.add(request));
                if (!independent) {
                    assertEquals(Failure.SOURCE_SUPPORT, failure);
                    assertFalse(search);
                    assertTrue(message.input().contains(AuditJourneyTest.FIRST));
                    assertTrue(message.input().contains("bad-comparison-json"));
                    assertTrue(message.input().contains("以下为独立只读报告"));
                    assertFalse(message.input().contains("PREVIOUS_REPLAY"));
                    roles.add("repair");
                    return new ResearchPilot.Response(comparisonToRepair, List.of());
                }
                var pending = book.run(id).orElseThrow().pending();
                assertEquals(2, pending.number());
                if (search) {
                    assertEquals(pending.calls().independent(), request);
                    roles.add("blind");
                    return new ResearchPilot.Response(script.send(request, message, true, true, step), List.of());
                }
                assertEquals(Failure.SOURCE_SUPPORT, failure);
                assertNotEquals(pending.calls().coordinator(), request);
                assertNotEquals(pending.calls().independent(), request);
                roles.add("opinion");
                assertFalse(message.input().contains("以下为本篇同一步的历史"));
                assertFalse(message.input().contains("PREVIOUS_REPLAY"));
                assertTrue(message.input().contains(AuditJourneyTest.FIRST));
                var packet = new JsonMapper().readTree(message.input().substring(message.input().lastIndexOf('\n') + 1));
                String context = packet.required("context").textValue();
                assertTrue(context.contains("冻结稿引文索引"));
                assertFalse(context.contains(AuditJourneyTest.FIRST));
                assertFalse(context.contains("初核独有的检索笔记"));
                assertFalse(context.contains("盲核独有的检索笔记"));
                String reply = ReferenceVerdictTest.reject(message.input(), "sourceSupport", "FAIL", PROBLEM);
                return new ResearchPilot.Response(reply, List.of());
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                assertEquals(6, step);
                assertTrue(requests.contains(request));
                assertEquals(revision, current);
                StageHistory.append(profile, id, step, "synthetic", "offline", request.toString(), current, text, evidence);
            }

            @Override public String previousAttempts(int step) throws IOException {
                return "PREVIOUS_REPLAY\n" + "a".repeat(1_048_577) + StageHistory.read(profile, id, step, "synthetic", "offline");
            }
        };
        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            stopped = pilot.start(run, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(failure == Failure.PENDING ? List.of("main", "blind", "main", "main")
                : List.of("main", "blind", "main", "repair", "opinion", "main"), roles);
        assertEquals(ResearchRun.Status.LIMIT, stopped.status());
        assertEquals(6, stopped.step());
        assertEquals(3, stopped.used());
        var decisions = stopped.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(3, decisions.size());
        assertTrue(decisions.stream().allMatch(e -> e.action() == ResearchRun.Action.RETRY));
        assertTrue(decisions.get(1).gaps().stream().anyMatch(gap -> gap.contains(feedback)), decisions.get(1).gaps()::toString);
        var comparison = decisions.get(1).report();
        assertEquals(StepReport.Meaning.INCOMPLETE, comparison.meaning());
        if (failure == Failure.SOURCE_SUPPORT) {
            assertEquals(List.of(StepReport.Check.COMMIT),
                    comparison.receipts().stream().map(StepReport.Receipt::check).toList());
        }
        assertTrue(decisions.stream().flatMap(e -> e.report().receipts().stream())
                .noneMatch(r -> r.check() == StepReport.Check.MODEL_OPINION));
        assertTrue(stopped.history().stream().noneMatch(e -> e.step() == 7));
        var reopened = new Notebook(home, profile);
        assertEquals(stopped, reopened.run(id).orElseThrow());
        assertEquals(Notebook.Kind.NOTES, reopened.kind(id));
        assertEquals(List.of(id), reopened.store().readShelf(10).stream().map(row -> row.id()).toList());
        assertEquals(0, new Career(profile).refresh(reopened).completed());
    }
}
