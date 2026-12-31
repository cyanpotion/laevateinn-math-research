package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraft;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraftTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StudioJournalGuidanceTest {
    private static final String PRIVATE = "private manuscript https://synthetic.invalid/secret";
    private static final String LEGACY_BLOCK = "博士报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。";

    private static String reportedBlock() throws IOException {
        // A blocked survey must stop before accessing the notebook or reserving a journal.
        var run = ResearchRun.start("paper", 2).dispatch("v1", "rules");
        var context = new Stage.Context(null, null, null, run, 1, 70, "v1");
        var answer = new Stage.Answer(JsonNodeFactory.instance.objectNode(), "request", true,
                Instant.EPOCH, Instant.EPOCH, false, StepReport.Meaning.BLOCKED, List.of("https://synthetic.invalid"));
        var evidence = new JournalStage().apply(context, answer, null);
        assertTrue(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        return evidence.gaps().getFirst();
    }

    private static ResearchRun finish(int step, int limit, StepReport.Meaning meaning, String reason, int local) {
        var run = ResearchRun.start("paper", step, limit).dispatch("v1", "rules");
        var report = new StepReport("v1", PRIVATE, meaning, PRIVATE, List.of(PRIVATE, reason), List.of(), local);
        return run.finish(run.pending().id(), report);
    }

    @Test void bothViewsExplainTheBlockedSurveyWithoutChangingTheDecision() throws IOException {
        String reason = reportedBlock();
        assertEquals("莱雯婷报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。", reason.lines().findFirst().orElseThrow());
        for (int limit : List.of(1, 2)) {
            var run = finish(2, limit, StepReport.Meaning.BLOCKED, reason, 1);
            String form = StudioReview.template(run);
            for (String view : List.of(form, StudioTimeline.report(run))) {
                for (String label : List.of("草案未通过字段或隐私检查，未保存", "未登记首投", "作者指南", "必付费用", "AI 政策", "分区",
                        "其他期刊", "不得编造", "未核实")) assertTrue(view.contains(label), view);
                assertFalse(view.contains("private"));
                assertFalse(view.contains("synthetic.invalid"));
            }
            String decision = limit == 1 ? "续组" : "重试本轮";
            assertTrue(form.contains("「" + decision + "」"), form);
            var next = StudioReview.apply(run, form.replaceFirst("选择=", "选择=" + decision));
            assertEquals(limit == 1 ? run.extend() : run.recover(), next);
            assertEquals(run.gaps(), next.gaps());
            assertTrue(StudioReview.guidance(next).isEmpty());
        }
    }

    @Test void legacyBlocksKeepTheirOriginalTextAndOnlyExactLocalReasonsQualify() throws IOException {
        String current = reportedBlock();
        String previous = LEGACY_BLOCK + current.substring(current.indexOf('\n'));
        var old = finish(2, 1, StepReport.Meaning.BLOCKED, previous, 1);
        var expected = StudioReview.guidance(finish(2, 1, StepReport.Meaning.BLOCKED, current, 1));
        assertFalse(expected.isEmpty());
        assertEquals(expected, StudioReview.guidance(old));
        for (String view : List.of(StudioReview.template(old), StudioTimeline.report(old))) {
            assertTrue(view.contains(expected.getFirst()), view);
        }
        var event = old.history().getLast();
        assertEquals(List.of(previous), event.report().localGaps());
        assertEquals(LEGACY_BLOCK, JournalDraft.reason(event, previous));
        for (var invalid : List.of(finish(2, 1, StepReport.Meaning.BLOCKED, previous, 0),
                finish(2, 1, StepReport.Meaning.BLOCKED, LEGACY_BLOCK + PRIVATE, 1),
                finish(2, 1, StepReport.Meaning.BLOCKED, "莱雯婷" + LEGACY_BLOCK, 1),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, LEGACY_BLOCK, 1),
                finish(3, 1, StepReport.Meaning.BLOCKED, LEGACY_BLOCK, 1))) {
            assertTrue(StudioReview.guidance(invalid).isEmpty());
        }
    }

    @Test void aModelQuoteOrAnotherStageCannotSupplyTheLocalDiagnosis() throws IOException {
        String reason = reportedBlock();
        for (var run : List.of(finish(2, 1, StepReport.Meaning.BLOCKED, reason, 0),
                finish(2, 1, StepReport.Meaning.BLOCKED, reason + PRIVATE, 1),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, reason, 1),
                finish(3, 1, StepReport.Meaning.BLOCKED, reason, 1))) {
            assertTrue(StudioReview.guidance(run).isEmpty());
        }
    }

    @Test void aRetainedSurveyKeepsTheSameGuidanceWithoutPublishingItsContents(@TempDir Path profile)
            throws IOException {
        Path home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var card = book.topics().add("Trees", "Is a path unique?");
        String id = book.start(card.id(), "stable", 1).id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        String revision = Stage.revisionOf(book, id);
        var pending = book.saveRun(id, ResearchRun.start(id, 2, 1).dispatch(revision, "rules"));
        var context = new Stage.Context(book, home, profile, pending, 1, 70, revision);
        var answer = new Stage.Answer(JournalDraftTest.sample(), "request", true, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.BLOCKED, List.of("https://synthetic.invalid/evidence"));
        var evidence = new JournalStage().apply(context, answer, null);
        var report = new StepReport(revision, PRIVATE, answer.meaning(), PRIVATE, evidence.gaps(), evidence.receipts(), 1);
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(pending.history().size(), JournalDraft.latestIndex(saved));
        var expected = StudioReview.guidance(finish(2, 1, answer.meaning(), LEGACY_BLOCK, 1));
        assertFalse(expected.isEmpty());
        assertEquals(expected, StudioReview.guidance(saved));
        assertTrue(StudioReview.guidance(finish(2, 1, answer.meaning(), reportedBlock(), 1)).getFirst()
                .endsWith(expected.getFirst()));
        for (String view : List.of(StudioReview.template(saved), StudioTimeline.report(saved))) {
            assertTrue(view.contains(expected.getFirst()));
            for (String hidden : List.of("记录摘要", "Example 1", "synthetic.invalid", "private", "未保存", "回读失败"))
                assertFalse(view.contains(hidden), view);
        }
        String marked = evidence.gaps().getFirst();
        assertTrue(StudioReview.guidance(finish(2, 1, answer.meaning(), marked, 0)).isEmpty());
        assertTrue(StudioReview.guidance(finish(2, 1, answer.meaning(), marked + PRIVATE, 1)).isEmpty());
    }

    @Test void aLocalWriteFailureIsVisibleOnlyForTheMatchingAttemptWithoutExposingItsDetails() {
        String reason = "本轮选刊答复尚未完成，请继续逐刊核查。";
        String notice = "选刊草案已通过字段检查，但本机保存或回读失败。";
        String gap = reason + "\n" + notice;
        var run = finish(2, 1, StepReport.Meaning.INCOMPLETE, gap, 1);
        assertEquals(List.of(notice), StudioReview.guidance(run));
        for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
            assertTrue(view.contains(notice));
            assertFalse(view.contains("private"));
            assertFalse(view.contains("synthetic.invalid"));
        }
        for (var invalid : List.of(finish(2, 1, StepReport.Meaning.INCOMPLETE, gap, 0),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, gap, 2),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, gap + PRIVATE, 1),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, PRIVATE + gap, 1),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, reason, 1),
                finish(3, 1, StepReport.Meaning.INCOMPLETE, gap, 1))) {
            assertTrue(StudioReview.guidance(invalid).isEmpty());
        }
    }

    @Test void labelGuidanceAcceptsLegacyAndIndexedLocalChecksInBothViews() {
        for (String reason : List.of("期刊或路线标签需先在本机核对。", "第 1 条的期刊标签需先在本机核对。",
                "第 10 条的路线标签需先在本机核对。", "第 136 条的分区标签需先在本机核对。")) {
            var run = finish(2, 1, StepReport.Meaning.COMPLETE, reason, 1);
            assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                for (String part : List.of(reason, "正式刊名", "简短路线名", "分区标签", "来源字段"))
                    assertTrue(view.contains(part), view);
                assertFalse(view.contains("private"));
                assertFalse(view.contains("synthetic.invalid"));
            }
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, reason, 0)).isEmpty());
            assertTrue(StudioReview.guidance(finish(3, 1, StepReport.Meaning.COMPLETE, reason, 1)).isEmpty());
        }
    }

    @Test void labelGuidanceRejectsOtherFieldsOutOfRangeNumbersAndExtraText() {
        String label = "第 1 条的期刊标签需先在本机核对。";
        for (String reason : List.of(label.replace("1", "0"), label.replace("1", "01"), label.replace("1", "1234567890123456"),
                label.replace("期刊", "费用"), PRIVATE + label, label + PRIVATE, "期刊或路线标签需先在本机核对。" + PRIVATE)) {
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, reason, 1)).isEmpty());
        }
    }

    @Test void bothViewsGiveSpecificRecoveryAdviceWithoutRepeatingPrivateSurveyText() {
        var examples = Map.of("选刊结果包含异常字段或私人信息。", "逐栏核对",
                "第 1 条的理由含控制字符。", "单行文字",
                "第 3 条的同类成果来源含身份或联系信息。", "姓名、邮箱和电话",
                "第 10 条的费用来源含私人路径。", "公开网页",
                "第 136 条的AI研究来源含凭据标记。", "密钥、令牌");
        examples.forEach((warning, advice) -> {
            var run = finish(2, 1, StepReport.Meaning.COMPLETE, warning, 1);
            var hints = StudioReview.guidance(run);
            assertEquals(1, hints.size(), warning);
            assertFalse(hints.getFirst().contains("重发"));
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                assertTrue(view.contains(warning), view);
                assertTrue(view.contains(advice), view);
                assertFalse(view.contains("private"));
                assertFalse(view.contains("synthetic.invalid"));
            }
            assertTrue(StudioReview.guidance(run.extend()).isEmpty());
        });
    }

    @Test void fieldWarningsMustBeExactLocalChecksForTheCurrentSurvey() {
        String warning = "第 1 条的理由含控制字符。";
        for (String invalid : List.of("选刊结果包含异常字段或私人信息。" + PRIVATE,
                warning.replace("1", "01"), warning.replace("1", "1234567890123456"), warning.replace("理由", "其他"),
                warning.replace("控制字符", "敏感内容"), warning + PRIVATE, PRIVATE + warning,
                warning + "\n" + PRIVATE, warning.replace("理由", "理由\u200b"))) {
            var run = finish(2, 1, StepReport.Meaning.COMPLETE, invalid, 1);
            assertTrue(StudioReview.guidance(run).isEmpty());
            assertFalse(StudioReview.template(run).contains(PRIVATE));
            assertFalse(StudioTimeline.report(run).contains(PRIVATE));
        }
        for (var run : List.of(finish(2, 1, StepReport.Meaning.COMPLETE, warning, 0),
                finish(2, 1, StepReport.Meaning.COMPLETE, warning, 2),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, warning, 1),
                finish(2, 1, StepReport.Meaning.BLOCKED, warning, 1),
                finish(3, 1, StepReport.Meaning.COMPLETE, warning, 1))) {
            assertTrue(StudioReview.guidance(run).isEmpty());
        }
    }

    @Test void onlyLocalReviewAndReservationWarningsReachTheJournalViews() {
        for (String warning : List.of("第 3 条的费用有据未获确认，请重新审阅该路线的条款与费用证据。",
                "登记期间名额、费用或路线发生变化。请重新核对本版候选。未自动改投其他期刊。")) {
            var run = finish(2, 1, StepReport.Meaning.COMPLETE, warning, 1);
            assertEquals(List.of(warning), StudioReview.guidance(run));
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                assertTrue(view.contains(warning), view);
                assertFalse(view.contains(PRIVATE));
            }
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, warning, 0)).isEmpty());
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, warning + PRIVATE, 1)).isEmpty());
        }
    }

    @Test void aWarningInTheModelSlotCannotStandInForAMissingLocalGapOrAnotherRevision() {
        String warning = "第 2 条的期刊含身份或联系信息。";
        var pending = ResearchRun.start("paper", 2, 1).dispatch("v1", "rules");
        var report = new StepReport("v1", PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE,
                List.of(warning, warning), List.of(), 1);
        var run = pending.finish(pending.pending().id(), report);
        assertEquals(1, StudioReview.guidance(run).size());

        var gaps = run.gaps().subList(1, run.gaps().size());
        var event = new ResearchRun.Event(ResearchRun.Action.RETRY, 2, 1, pending.pending(), null, report, gaps);
        var mismatched = new ResearchRun("paper", 1, 2, 1, 1, run.phase(), run.hold(), null, gaps,
                List.of(pending.history().getLast(), event));
        assertTrue(StudioReview.guidance(mismatched).isEmpty());

        var changed = new StepReport("v2", PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE,
                List.of(warning), List.of(), 1);
        var revised = pending.finish(pending.pending().id(), "v2", changed);
        assertEquals(ResearchRun.Action.RETRY, revised.history().getLast().action());
        assertTrue(StudioReview.guidance(revised).isEmpty());
    }
}
