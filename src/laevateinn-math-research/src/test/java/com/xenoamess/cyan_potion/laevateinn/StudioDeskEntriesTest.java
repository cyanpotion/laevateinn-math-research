package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Version;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.InstructionReceipt;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDeskEntriesTest {
    private static final String PRIVATE = "Bearer hidden-receipt-contents";
    private static final String V1 = "v1-" + "a".repeat(64);
    private static final String V2 = "v2-" + "b".repeat(64);
    private static final Paper PAPER = new Paper("trees", "Trees", Path.of("unused"), List.of(
            new Version(1, Path.of("src"), Optional.of(Path.of("draft.pdf"))),
            new Version(2, Path.of("src"), Optional.empty())));

    private static List<Entry> entries(ResearchRun run) {
        return StudioDeskEntries.build(PAPER, run, null, "", Map.of(), "");
    }

    private static StepReport reply(String text) {
        return new StepReport(V1, text, StepReport.Meaning.INCOMPLETE, text, List.of(PRIVATE), List.of());
    }

    @Test void originPrecedesEveryInstructionAndOnlyKnownTimesAreShown() {
        var card = new Card("card", "Trees", "原题全文", "组合", "https://example.org/trees", "B",
                true, false, PAPER.id(), "检索范围与原文定位", "评级理由", "待复评条件", "batch");
        var run = ResearchRun.start(PAPER.id(), 1);
        for (int i = 0; i < 40; i++) run = run.instruct("note" + i, "第 " + i + " 条意见");
        var list = StudioDeskEntries.build(PAPER, run, card, "别篇原题", Map.of("note0", Instant.EPOCH), "");
        assertEquals(42, list.size());
        assertEquals("原题全文", list.getFirst().text());
        assertTrue(list.getFirst().title().contains("自拟题"));
        for (String field : List.of(card.source(), card.grade(), card.evidence(), card.reason(), card.condition())) {
            assertTrue(list.get(1).text().contains(field));
        }
        assertEquals(0, list.get(1).step());
        assertEquals("note0", list.get(2).id());
        assertFalse(list.get(2).time().isBlank());
        assertEquals(1, list.stream().filter(e -> !e.time().isEmpty()).count());
        assertEquals("第 39 条意见", list.getLast().text());
        assertTrue(list.getLast().player());
        assertTrue(list.getLast().title().contains("已记录"));
        assertTrue(entries(ResearchRun.start("other", 1).instruct("note", "另一篇的指令")).isEmpty());
        assertThrows(UnsupportedOperationException.class, list::clear);
    }

    @Test void onlyConfirmedSteersShowDeliveryAndOnlyANewAnswerAfterIsolationCanBeLinked() throws Exception {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var run = ResearchRun.start(PAPER.id(), 5).dispatch(V1, PRIVATE, ResearchRun.CallIds.random())
                .instruct(first.toString(), "保留旧答复。").instruct(second.toString(), "请先核对单点树。");
        var attempt = run.pending();
        var before = entries(run);
        assertTrue(before.stream().noneMatch(e -> e.title().contains("已送达")));
        var live = StudioDeskEntries.build(PAPER, run, null, "", Map.of(), "", Set.of(second));
        assertFalse(live.get(1).title().contains("已送达"));
        assertTrue(live.get(2).title().contains("本轮已送达"));
        assertFalse(live.get(2).title().contains("已回应"));
        assertTrue(live.get(2).replyId().isEmpty());
        assertEquals(before, entries(run), "A live acknowledgement cannot modify the journal");
        var isolated = run.finish(attempt.id(), reply("仍在研究。")).withInstructionReceipt(attempt,
                new InstructionReceipt(attempt.calls().coordinator(), true, List.of(second)));
        var old = entries(isolated);
        assertEquals(first.toString(), old.get(1).id());
        assertFalse(old.get(1).title().contains("已送达"));
        assertTrue(old.get(2).title().contains("本轮已送达"));
        assertTrue(old.get(2).replyId().isEmpty());
        assertEquals("仍在研究。", old.get(3).text());
        assertTrue(old.get(3).title().contains("已隔离"));
        var again = isolated.dispatch(V1, PRIVATE, ResearchRun.CallIds.random());
        assertEquals(entries(again), StudioDeskEntries.build(PAPER, again, null, "", Map.of(), "", Set.of(first)));
        var next = again.pending();
        String answer = "已检查单点树。\n" + "逐项论证。".repeat(3000);
        var done = again.finish(next.id(), reply(answer)).withInstructionReceipt(next,
                new InstructionReceipt(next.calls().coordinator(), true, List.of()));
        var restored = entries(JSON.readValue(JSON.writeValueAsBytes(done), ResearchRun.class));
        assertEquals(2, restored.stream().filter(Entry::player).count());
        for (Entry e : restored.stream().filter(Entry::player).toList()) {
            assertTrue(e.title().contains("已回应"));
            var target = restored.stream().filter(item -> item.id().equals(e.replyId())).findFirst().orElseThrow();
            assertEquals(answer, target.text());
            assertEquals(1, target.version());
            assertFalse(e.toString().contains(e.text()));
        }
    }

    @Test void liveAcknowledgementsCannotApplyToEarlierPausedOrUncertainInstructions() {
        var before = UUID.randomUUID();
        var current = UUID.randomUUID();
        var held = UUID.randomUUID();
        var run = ResearchRun.start(PAPER.id(), 4).instruct(before.toString(), "开头要求")
                .dispatch(V1, PRIVATE).instruct(current.toString(), "本轮补充")
                .pause().instruct(held.toString(), "暂停时补充");
        var snapshot = Set.of(before, current, held);
        var notes = StudioDeskEntries.build(PAPER, run, null, "", Map.of(), "", snapshot)
                .stream().filter(Entry::player).toList();
        assertFalse(notes.getFirst().title().contains("已送达"));
        assertTrue(notes.get(1).title().contains("本轮已送达"));
        assertTrue(notes.getLast().title().contains("已暂停，下一轮送达"));
        var interrupted = run.resume().recover();
        assertEquals(entries(interrupted), StudioDeskEntries.build(PAPER, interrupted, null, "", Map.of(), "", snapshot));
    }

    @Test void unrelatedPrivateOrUnverifiedMaterialNeverProvesAResponse() {
        var pending = ResearchRun.start(PAPER.id(), 5).instruct("local", PRIVATE)
                .dispatch(V1, PRIVATE, ResearchRun.CallIds.random());
        var attempt = pending.pending();
        var blind = pending.finish(attempt.id(), reply("未收到主笔的回执。")).withInstructionReceipt(attempt,
                new InstructionReceipt(attempt.calls().independent(), true, List.of()));
        assertFalse(entries(blind).getFirst().title().contains("已送达"));
        for (var report : List.of(reply(PRIVATE), StepReport.unverified(V1, "未判读原文"),
                StepReport.localRetry(V1, "内部诊断"))) {
            var done = pending.finish(attempt.id(), report).withInstructionReceipt(attempt,
                    new InstructionReceipt(attempt.calls().coordinator(), true, List.of()));
            var list = entries(done);
            assertTrue(list.getFirst().replyId().isEmpty());
            assertTrue(list.stream().noneMatch(e -> e.title().contains("莱雯婷") || e.text().contains(PRIVATE)
                    || e.text().contains(report.reply()) || e.text().contains(attempt.calls().coordinator().toString())));
        }
    }

    @Test void onlyMatchingUniqueReceiptsAreListedAndMissingPdfsNeverBecomeLinks() {
        var run = ResearchRun.start(PAPER.id(), 6).dispatch(V1, PRIVATE);
        var report = new StepReport(V2, "修改正文。", StepReport.Meaning.INCOMPLETE, "修改正文",
                List.of(PRIVATE, ResearchRun.REVISION_PROOF_GAP), List.of(
                new Receipt(Check.BUILD, V2, PRIVATE, PRIVATE),
                new Receipt(Check.INITIAL, V1, PRIVATE, PRIVATE),
                new Receipt(Check.BLIND, V2, PRIVATE, PRIVATE),
                new Receipt(Check.BLIND, V2, PRIVATE, PRIVATE)), 1);
        var list = entries(run.finish(run.pending().id(), V2, report));
        assertEquals(1, list.getFirst().version());
        assertEquals(0, list.getLast().version());
        assertEquals(6, list.getLast().step());
        String result = list.getLast().text();
        assertTrue(result.contains(Check.BUILD.description()));
        assertTrue(result.contains("返回第 4 步"));
        for (var hidden : List.of(PRIVATE, Check.INITIAL.description(), Check.BLIND.description(), V1, V2)) {
            assertFalse(result.contains(hidden));
        }
    }

    @Test void liveEventsMustBelongToThePendingRoundAndDisappearOnInterruption() {
        var run = ResearchRun.start(PAPER.id(), 4).dispatch(V1, PRIVATE);
        String status = "第 4 步 · 第 1 组 · 第 1 轮 · 正在检查声明";
        var live = StudioDeskEntries.build(PAPER, run, null, "", Map.of(), status);
        assertEquals("正在检查声明", live.getLast().text());
        assertEquals(entries(run), StudioDeskEntries.build(PAPER, run, null, "", Map.of(),
                status.replace("第 1 轮", "第 2 轮")));
        var interrupted = run.uncertain(run.pending().id(), ResearchRun.TransportIssue.CODEX_INTERRUPTED);
        var list = StudioDeskEntries.build(PAPER, interrupted, null, "", Map.of(), status);
        assertTrue(list.getLast().text().contains("原请求待核对"));
        assertTrue(list.getLast().text().contains("Codex 本轮调用中断"));
        assertFalse(list.getLast().text().contains("正在检查声明"));
        assertTrue(entries(run.recover()).getLast().text().contains("没有收到本轮结束回执"));
    }

    @Test void aPendingInstructionGetsAReasonOnlyFromThisRoundsState() {
        var pending = ResearchRun.start(PAPER.id(), 5).dispatch(V1, PRIVATE, ResearchRun.CallIds.random());
        String prefix = "第 5 步 · 第 1 组 · 第 1 轮 · ";
        var note = pending.instruct("note", "核对单点树。");
        var reviewing = StudioDeskEntries.build(PAPER, note, null, "", Map.of(), prefix + "独立只读复核与公开检索");
        assertTrue(reviewing.get(1).title().contains("独立复核中，下一轮送达"));
        var writing = StudioDeskEntries.build(PAPER, note, null, "", Map.of(), prefix + "主笔复核审稿意见");
        assertFalse(writing.get(1).title().contains("独立复核"));
        assertFalse(writing.get(1).title().contains("已送达"));
        assertTrue(entries(pending.pause().instruct("note", "暂停时发送")).getLast().title().contains("已暂停，下一轮送达"));
        var unknown = pending.recover().instruct("note", "中断时发送");
        assertTrue(entries(unknown).getLast().title().contains("原请求待核对，下一轮送达"));
    }

    @Test void changingTheTargetNeverAssignsAnOldNoteToTheNewAnswer() {
        var original = ResearchRun.start(PAPER.id(), 1).instruct("old", "原题要求").dispatch(V1, PRIVATE);
        var overlap = new StepReport(V1, "已有结果。", StepReport.Meaning.COLLISION, "已有结果", List.of(),
                List.of(new Receipt(Check.OVERLAP, V1, PRIVATE, PRIVATE)));
        var changed = original.finish(original.pending().id(), overlap).derive().pause().instruct("new", "衍生题要求");
        assertFalse(entries(changed).getFirst().title().contains("下一轮送达"));
        var pending = changed.resume().dispatch(V1, PRIVATE);
        var result = pending.finish(pending.pending().id(), reply("已检查衍生问题。"))
                .withInstructionReceipt(pending.pending(), new InstructionReceipt(UUID.randomUUID(), true, List.of()));
        var notes = entries(result).stream().filter(Entry::player).toList();
        assertEquals(2, notes.size());
        assertTrue(notes.getFirst().replyId().isEmpty());
        assertFalse(notes.getFirst().title().contains("已送达"));
        assertFalse(notes.getLast().replyId().isEmpty());
    }
}
