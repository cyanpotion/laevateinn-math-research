package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Instruction;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.MessageKind;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskLanguageTest {
    private static final Paper PAPER = new Paper("trees", "Trees", Path.of("unused"), List.of());
    private static final String VERSION = "v1-" + "a".repeat(64);
    private final StudioLanguage language = new StudioLanguage();

    StudioDeskLanguageTest() {
        assertTrue(language.texts().setLanguage("en"));
    }

    @Test void tourDeskKeepsPlayerTextAndChangesOnlyItsLabels() {
        var card = new Card("card", "Trees", "已记录", "", "手录", "待评", true, false,
                PAPER.id(), "已暂停", "来源", "", "");
        var run = ResearchRun.start(PAPER.id(), 4, 1).instruct("initial",
                StudioInstructionMaterials.withAttachments("研究设置", UUID.randomUUID(), 2));
        var before = StudioDeskEntries.build(PAPER, run, card, "", Map.of(), "");
        var rows = ReportText.project(language, () -> StudioDeskEntries.build(PAPER, run, card, "", Map.of(), ""));
        assertEquals("Step 0 · Your topic", rows.getFirst().title());
        assertEquals("已记录", rows.getFirst().text());
        assertEquals("Step 0 · Topic selection notes", rows.get(1).title());
        assertEquals("Source · Manual entry\nSearch and overlap check · 已暂停\nRating · Unrated\nRationale · 来源",
                rows.get(1).text());
        assertEquals("You · Step 4 · Recorded", rows.getLast().title());
        assertEquals("研究设置\nAttachments · 2", rows.getLast().text());
        assertEquals(before, StudioDeskEntries.build(PAPER, run, card, "", Map.of(), ""));
        assertEquals("第 0 步 · 自拟题", before.getFirst().title());
        assertTrue(language.texts().missing().isEmpty());
    }

    @Test void deliveryAndReplyLinksDoNotDependOnTranslatedStatusText() {
        var question = Instruction.chat("已撤回", false);
        var run = ResearchRun.start(PAPER.id(), 4, 1).dispatch(VERSION, "rules").post(question);
        var live = ReportText.project(language, () -> StudioDeskEntries.build(PAPER, run, null, "", Map.of(),
                "第 4 步 · 第 1 组 · 第 1 轮 · 研究与公开检索", Set.of(UUID.fromString(question.id()))));
        assertEquals("Research log · Step 4 · Group 1 · Round 1", live.getFirst().title());
        assertEquals("You · Step 4 · Delivered this round · Awaiting reply", live.get(1).title());
        assertEquals("已撤回", live.get(1).text());
        var answer = new Instruction("answer", "来源", MessageKind.ANSWER, question.id(), null);
        var rows = ReportText.project(language, () -> StudioDeskEntries.build(PAPER, run.post(answer), null, "", Map.of(), ""));
        assertEquals("You · Step 4 · Answered", rows.get(1).title());
        assertEquals("answer", rows.get(1).replyId());
        assertEquals("来源", rows.getLast().text());
        assertEquals("Lævateinn · Step 4 · Reply", rows.getLast().title());
    }

    @Test void graphCacheAndDiagnosticsFollowTheRoom() {
        var ready = ResearchRun.start(PAPER.id(), 4, 1);
        var chinese = StudioDeskGraph.graph(ready, 1, true, "");
        var english = ReportText.project(language, () -> StudioDeskGraph.graph(ready, 1, true, ""));
        assertEquals("Next · Group 1 · Round 1", english.nodes().get(4).work());
        assertEquals("Pending · Local Lean, Comparator and independent review", english.nodes().get(4).evidence());
        assertEquals("Waiting for step 4 to finish", english.nodes().get(5).work());
        assertEquals(chinese, StudioDeskGraph.graph(ready, 1, true, ""));
        assertEquals("下一轮 · 第 1 组第 1 轮", chinese.nodes().get(4).work());
        assertEquals("Local checks for v2 · 33 claims", StudioActivityStyle.progress(language, "本机核验第 2 版的 33 项数学结论"));
        for (var check : StepReport.Check.values()) assertNotEquals(check.description(), language.reportLabel(check.description()));
        var pending = ready.dispatch(VERSION, "rules");
        for (var issue : ResearchRun.TransportIssue.values()) {
            var uncertain = pending.uncertain(pending.pending().id(), issue);
            String notice = ReportText.display(language, () -> StudioReview.interruptionNotice(uncertain));
            assertTrue(notice.startsWith("Interrupted · "), notice);
            assertFalse(notice.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN), notice);
        }
        assertTrue(language.texts().missing().isEmpty());
    }

    @Test void proofAndCitationNoticesKeepVersionsAndReferenceNumbersAcrossLanguages() {
        var sent = ResearchRun.start(PAPER.id(), 6, 3).dispatch(VERSION, "rules", ResearchRun.CallIds.random());
        var audit = new StepReport.Receipt(StepReport.Check.COMMIT, VERSION, "reference-audit-git", "sha256:" + "b".repeat(64));
        var retry = sent.finish(sent.pending().id(), new StepReport(VERSION, "Draft", StepReport.Meaning.INCOMPLETE,
                "Draft", List.of("C88 缺原文", "C7 摘录与所填 PDF 页码不符"), List.of(audit), 1));
        assertEquals("Last round · C7 excerpt did not match the given PDF page. Source PDF registered",
                ReportText.display(language, () -> StudioResearch.notice(retry)));
        assertEquals("上轮 C7 摘录与所填 PDF 页码不符，来源 PDF 已登记", StudioResearch.notice(retry));

        String revised = "v2-" + "b".repeat(64);
        var report = new StepReport(revised, "Revised", StepReport.Meaning.INCOMPLETE, "Revised",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var ready = sent.finish(sent.pending().id(), revised, report);
        String canonical = StudioDesk.proofProgress(ready);
        assertEquals("第 6 步核验引用时修订了稿件，新版待补证。", canonical);
        assertEquals("Revised in step 6. Proof checks pending.", ReportText.display(language, () -> StudioDesk.proofProgress(ready)));
        assertEquals(canonical, StudioDesk.proofProgress(ready));
        var pending = ready.dispatch(revised, "rules");
        assertEquals("Round 1 reserved, not yet counted   ·   Checks pending · 1",
                ReportText.display(language, () -> StudioResearch.notice(pending)));
    }

    @Test void decisionHintsFollowTheScreenWithoutChangingCanonicalChoices() {
        for (int step : List.of(1, 4, 6)) {
            var ready = ResearchRun.start(PAPER.id(), step, 1);
            var sent = ready.dispatch(VERSION, "rules");
            var limit = sent.finish(sent.pending().id(), StepReport.localRetry(VERSION, "retry"));
            var extended = limit.extend(3);
            String choice = StudioResearch.guidance(limit, false, true);
            for (var run : List.of(ready, sent, ready.pause(), limit, limit.stop(), extended)) {
                String hint = StudioResearch.displayGuidance(language, run, false, true);
                assertFalse(hint.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN), hint);
            }
            assertTrue(StudioResearch.displayGuidance(language, limit, false, true).contains("Adjust rounds"));
            assertTrue(StudioResearch.displayGuidance(language, extended, false, true).contains("Rounds 3"));
            assertEquals(choice, StudioResearch.guidance(limit, false, true));
        }
    }

    @Test void inboxUsesLocalTitlesAndNeverFallsBackToARoutingId(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Why a tree?"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            var store = room.notebook.store();
            String id = room.paper.id();
            String title = StudioQuestionSource.title(room, store, id, -1);
            assertEquals("Trees", title);
            assertEquals("", StudioQuestionSource.title(room, store, UUID.randomUUID().toString(), -1));
            assertEquals("Research chat · Trees", StudioQuestionSource.label(language, StudioQuestionScope.RESEARCH, 0, title));
            assertEquals("Submission · v2 · Trees", StudioQuestionSource.label(language, StudioQuestionScope.SUBMISSION, 2, title));
            for (var scope : StudioQuestionScope.values()) {
                String origin = StudioQuestionSource.label(language, scope, 0, "");
                assertFalse(origin.isBlank());
                assertFalse(origin.contains(id));
            }
            assertTrue(language.texts().setLanguage("zh-CN"));
            assertEquals("预印本对话 · 第 2 版 · Trees", StudioQuestionSource.label(language, StudioQuestionScope.PREPRINT, 2, title));
            assertTrue(language.texts().missing().isEmpty());
        }
    }
}
