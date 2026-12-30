package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskGraph.State;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioDeskGraph.graph;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskGraphTest {
    private static final String FIRST = "v1-" + "a".repeat(64);
    private static final String SECOND = "v2-" + "b".repeat(64);
    private static final String PRIVATE = "private source and model reply";

    @Test void onlyAMatchingLiveTurnMakesAReservationActive() {
        var pending = ResearchRun.start("p", 1).dispatch("opening-p", PRIVATE);
        String live = "第 1 步 · 第 1 组 · 第 1 轮 · 研究与公开检索";
        for (String line : List.of("", live.replace("1 步", "2 步"), live.replace("1 组", "2 组"),
                live.replace("1 轮", "2 轮"))) {
            var node = graph(pending, 0, true, line).nodes().get(1);
            assertEquals(State.WAIT, node.state());
            assertEquals("原请求待核对", node.label());
        }
        var active = graph(pending, 0, true, live);
        assertSame(active, graph(pending, 0, true, live));
        assertEquals(State.ACTIVE, active.nodes().get(1).state());
        assertEquals("研究与公开检索", active.nodes().get(1).work());
        assertEquals(State.WAIT, graph(pending, 0, true, "").nodes().get(1).state());
        assertEquals("已暂停", graph(pending.pause(), 0, true, live).nodes().get(1).label());
        var unknown = pending.uncertain(pending.pending().id(), ResearchRun.TransportIssue.CODEX_INTERRUPTED);
        var node = graph(unknown, 0, true, live).nodes().get(1);
        assertEquals("原请求待核对", node.label());
        assertTrue(node.work().contains("Codex 本轮调用中断"));
        var interrupted = unknown.interrupted(pending.pending().id(), PRIVATE);
        var lost = graph(interrupted, 0, true, live).nodes().get(1);
        assertEquals(State.INTERRUPTED, lost.state());
        assertEquals("没有收到本轮结束回执", lost.work());
        assertFalse(lost.toString().contains(PRIVATE));
    }

    private static ResearchRun complete(ResearchRun ready, String revision) {
        int step = ready.step();
        var pending = ready.dispatch(revision, PRIVATE);
        String text = switch (step) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "本步已完成。";
        };
        var checks = EnumSet.copyOf(StepReport.required(step));
        if (step == 3) checks.add(Check.TARGET);
        var receipts = checks.stream().map(check ->
                new Receipt(check, revision, UUID.randomUUID().toString(), PRIVATE + UUID.randomUUID())).toList();
        var report = new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), receipts);
        if (step == 4 || step == 6) report = report.withOpinion(step, UUID.randomUUID(), "a".repeat(64));
        return pending.finish(pending.pending().id(), report);
    }

    @Test void lastGrantedRoundKeepsTheReviewBreakdownWithoutDisclosingPrivateNotes() {
        var sent = ResearchRun.start("p", 5, 1).dispatch(FIRST, PRIVATE);
        var report = new StepReport(FIRST, PRIVATE, StepReport.Meaning.BLOCKED, "",
                List.of(PRIVATE, PRIVATE), List.of(), 1);
        var limit = sent.finish(sent.pending().id(), report);
        var node = graph(limit, 1, true, "").nodes().get(5);
        assertEquals(State.WAIT, node.state());
        assertEquals("等待续组", node.label());
        assertTrue(node.work().contains("答复列出 1 条"));
        assertFalse(node.toString().contains(PRIVATE));
    }

    private static ResearchRun edit(ResearchRun ready, int local) {
        var pending = ready.dispatch(FIRST, PRIVATE);
        var report = new StepReport(SECOND, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), local);
        return pending.finish(pending.pending().id(), SECOND, report);
    }

    private static ResearchRun supplement(ResearchRun ready, boolean scored) {
        var calls = ResearchRun.CallIds.random();
        var sent = ready.dispatch(SECOND, PRIVATE, calls);
        var reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        var lead = ResearchRun.automaticReviewer(calls.coordinator().toString());
        String path = "research/reviews/" + reviewer + ".json";
        var review = new Receipt(Check.REVIEW, SECOND, reviewer, path);
        var clear = new Receipt(Check.NO_IMPROVEMENTS, SECOND, reviewer, path);
        var report = scored
                ? new StepReport(SECOND, PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE, List.of(),
                    List.of(review, new Receipt(Check.EQUAL_REVIEWS, SECOND, "ReviewScorer", path), clear,
                            new Receipt(Check.RECHECKED, SECOND, lead, path)))
                    .withReviewDecision("c".repeat(64), "d".repeat(64))
                : new StepReport(SECOND, PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE,
                    List.of(PRIVATE), List.of(review, clear), 1);
        return sent.finish(sent.pending().id(), report);
    }

    @Test void twoIndependentSupplementaryReviewsRestoreTheReviewNodeOnTheRevisedPaper() {
        var ready = ResearchRun.start("p", 1);
        for (int step : List.of(1, 2, 3, 4, 5, 5)) {
            assertEquals(step, ready.step());
            ready = complete(ready, FIRST);
        }
        assertEquals(6, ready.step());
        var afterProof = complete(edit(ready, 1), SECOND);
        var first = supplement(afterProof, false);
        assertEquals(State.WAIT, graph(first, 2, true, "").nodes().get(5).state());
        var reviewed = supplement(first, true);
        var shelved = complete(complete(reviewed, SECOND), SECOND);
        assertEquals(ResearchRun.Status.SHELVED, shelved.status());
        var graph = graph(shelved, 2, true, "");
        assertEquals(8, graph.nodes().stream().filter(node -> node.state() == State.DONE).count());
        assertEquals("补审通过", graph.nodes().get(5).label());
        assertTrue(graph.nodes().get(5).evidence().contains("第 2 版"));
        assertTrue(graph.nodes().get(1).evidence().contains("第 1 版"));
    }

    @Test void proofFollowsTheActualRevisionAndDoesNotCarryOverAnOldPass() {
        var review = complete(ResearchRun.start("p", 4), FIRST);
        var citation = complete(complete(review, FIRST), FIRST);
        assertEquals(6, citation.step());
        for (var ready : List.of(review, citation)) {
            assertEquals(State.DONE, graph(ready, 1, true, "").nodes().get(4).state());
            assertEquals(State.WAIT, graph(ready, 2, true, "").nodes().get(4).state());
            assertEquals(0, graph(edit(ready, 0), 2, true, "").returnFrom(), "a quoted gap cannot reroute the graph");
            for (var revised : List.of(edit(ready, 1), ready.reproveIfChanged(SECOND))) {
                var graph = graph(revised, 2, true, "");
                assertEquals(ready.step(), graph.returnFrom());
                assertTrue(graph.returnReason().contains("第 2 版"));
                assertTrue(graph.nodes().get(4).evidence().contains("历史记录 · 第 1 版"));
                assertEquals("新版待核", graph.nodes().get(ready.step()).label());
                if (ready.step() == 6) assertEquals("新版待补审", graph.nodes().get(5).label());
                assertFalse(graph.toString().contains(PRIVATE));
                var wrong = revised.dispatch("v2-" + "c".repeat(64), PRIVATE);
                assertEquals(0, graph(wrong, 2, true, "").returnFrom(), "same edition number, different manuscript");
                var verified = graph(complete(revised, SECOND), 2, true, "");
                assertEquals(0, verified.returnFrom());
                assertEquals(State.DONE, verified.nodes().get(4).state());
                assertTrue(verified.nodes().get(4).evidence().startsWith("第 2 版"));
            }
        }
    }

    @Test void skipsAndReopenedAuditsDoNotLookLikePasses() {
        var sent = ResearchRun.start("p", 2, 1).dispatch(FIRST, PRIVATE);
        var skipped = sent.finish(sent.pending().id(), StepReport.unverified(FIRST, PRIVATE)).skip();
        var nodes = graph(skipped, 1, false, "").nodes();
        assertEquals(State.WAIT, nodes.get(0).state());
        assertEquals("无验收记录", nodes.get(1).label());
        assertEquals("已跳过", nodes.get(2).label());
        assertEquals(State.WAIT, nodes.get(2).state());
        var lessons = complete(ResearchRun.start("p", 6), FIRST);
        var shelved = complete(lessons, FIRST);
        assertEquals("已上架", graph(shelved, 1, true, "").nodes().get(7).label());
        var blocked = shelved.deferForAudit();
        assertEquals("待重核", graph(blocked, 1, true, "").nodes().get(6).label());
        var reopened = graph(blocked.reaudit(), 1, true, "").nodes();
        assertFalse(reopened.get(6).evidence().contains("通过"));
        assertEquals(State.FUTURE, reopened.get(7).state());
    }

    @Test void onlyUniqueSameRevisionReceiptsAppearInTheSummary() {
        var pending = ResearchRun.start("p", 1).dispatch(FIRST, PRIVATE);
        var build = new Receipt(Check.BUILD, FIRST, PRIVATE, PRIVATE);
        var report = new StepReport(FIRST, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE, List.of(PRIVATE),
                List.of(build, build, new Receipt(Check.PDF, SECOND, PRIVATE, PRIVATE),
                        new Receipt(Check.PRIOR_WORK, FIRST, PRIVATE, PRIVATE)));
        var retry = pending.finish(pending.pending().id(), report);
        assertEquals("第 1 版回执 · 前作检索与对照", graph(retry, 1, true, "").nodes().get(1).evidence());
    }

    @Test void everyExpandedRowKeepsAllEightReadOnlyTargetsInsideThePane(@TempDir Path home) throws Exception {
        var canvas = new StudioCanvas();
        var checkpoint = edit(ResearchRun.start("p", 5), 1);
        canvas.g = canvas.frame.createGraphics();
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.run = checkpoint;
            session.kind = Notebook.Kind.NOTES;
            session.paper = new Paper("p", "Paths", home, List.of());
            for (int selected = -1; selected <= 7; selected++) {
                canvas.controls.clear();
                StudioDeskGraph.paint(canvas, session, selected, 945, 193, 434, 608);
                assertSame(checkpoint, session.run);
                assertEquals(8, canvas.controls.size());
                int top = 193;
                for (int i = 0; i < 8; i++) {
                    var control = canvas.find("desk_step_" + i);
                    assertNotNull(control);
                    assertFalse(control.nativeOnly());
                    assertTrue(control.x() >= 945 && control.x() + control.w() <= 1379);
                    assertTrue(control.y() >= top && control.y() + control.h() <= 801);
                    assertEquals(control.id(), canvas.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
                    top = control.y() + control.h();
                }
            }
            canvas.controls.clear();
            session.run = ResearchRun.start("other-paper", 1);
            StudioDeskGraph.paint(canvas, session, 1, 945, 193, 434, 608);
            assertTrue(canvas.controls.isEmpty());
        } finally {
            canvas.g.dispose();
        }
    }
}
