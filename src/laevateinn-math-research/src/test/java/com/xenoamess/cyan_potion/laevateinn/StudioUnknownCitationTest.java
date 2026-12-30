package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.TransportIssue;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Color;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioUnknownCitationTest {
    @TempDir Path home;

    @ParameterizedTest
    @CsvSource({"TIMEOUT,等待回复超时", "CONNECTION,连接失败", "DISCONNECTED,连接中断", "PROCESS_EXIT,本机进程已退出",
            "CODEX_TURN_FAILED,Codex 报告本轮失败，具体原因不明", "CODEX_INTERRUPTED,Codex 本轮调用中断",
            "LOCAL_CHANNEL,本机通信中断", "INVALID_REPLY,回复格式异常", "SERVICE,服务异常", "CANCELLED,本机已取消等待",
            "LOCAL_IO,本机读写出错", "LOCAL_FAILURE,本机处理出错"})
    void interruptionIsDiagnosticOnlyAndCannotFollowAnotherReservation(TransportIssue issue, String label) {
        var calls = ResearchRun.CallIds.random();
        var sent = ResearchRun.start("private-paper", 6).dispatch("private-version", "private-rules", calls);
        var unknown = sent.uncertain(sent.pending().id(), issue).pause().resume();
        var status = StudioReceiptStatus.read(home, unknown);
        var sheet = StudioReview.receiptTemplate(unknown, status);
        var notice = "本轮中断原因 · " + label + "。受理情况仍须核对。";
        assertTrue(sheet.contains("# " + notice + "\n"));
        assertFalse(sheet.contains("private") || sheet.contains(calls.coordinator().toString()));
        assertEquals(unknown, StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=保持未知"), status));
        var lost = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=确认结果丢失"), status);
        assertEquals(1, lost.used());
        assertEquals("", StudioReview.interruptionNotice(lost));
        var rejected = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=确认未受理"), status);
        assertEquals(0, rejected.used());
        var next = rejected.recover().dispatch("private-version", "private-rules", ResearchRun.CallIds.random());
        assertEquals(sent.pending().number(), next.pending().number());
        assertFalse(StudioReview.receiptTemplate(next).contains("本轮中断原因"));
        assertFalse(StudioReview.receiptTemplate(next.uncertain(next.pending().id())).contains("本轮中断原因"));
    }

    @ParameterizedTest
    @CsvSource({"DISCONNECTED,连接中断", "CODEX_TURN_FAILED,Codex 报告本轮失败，具体原因不明",
            "CODEX_INTERRUPTED,Codex 本轮调用中断"})
    void reopenedRecordShowsTheSavedCauseWithoutReplacingLiveDetails(TransportIssue issue, String label) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many leaves does a tree have?");
        String id = book.startReviewed(card, "", 3).id();
        var sent = book.run(id).orElseThrow().dispatch("private-version", "private-rules");
        var unknown = sent.uncertain(sent.pending().id(), issue);
        book.saveRun(id, unknown);
        try (var room = new ResearchSession(home, profile, false)) {
            for (String control : List.of("library", "book_0")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", control)).path("ok").asBoolean());
            }
            assertEquals(unknown, room.run);
            String notice = "本轮中断原因 · " + label + "。受理情况仍须核对。";
            var sheet = new StringBuilder();
            room.editor = (title, initial, confirm) -> sheet.append(initial);
            var button = room.state().path("controls").valueStream()
                    .filter(c -> "desk_receipt".equals(c.path("id").asText())).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
            assertTrue(sheet.toString().contains(notice));
            assertProgress(room, "", notice);
            String live = label + "，请求状态不明，本轮自动接续另计 2 次请求，请核对。";
            assertProgress(room, live, live);
            assertEquals(unknown, book.run(id).orElseThrow());
        }
    }

    private static void assertProgress(ResearchSession room, String live, String caption) throws Exception {
        var actual = new StudioCanvas();
        var expected = new StudioCanvas();
        actual.g = actual.frame.createGraphics();
        expected.g = expected.frame.createGraphics();
        try {
            if (live.isEmpty()) StudioResearch.paint(actual, room);
            else StudioResearch.paint(actual, room, false, live);
            assertNotNull(actual.find("reconcile"));
            assertNull(actual.find("auto_start"));
            expected.lines(caption, 210, 247, 608, 16, 2, new Color(0x143e37));
            assertArrayEquals(expected.frame.getRGB(210, 231, 608, 47, null, 0, 608),
                    actual.frame.getRGB(210, 231, 608, 47, null, 0, 608));
        } finally {
            actual.g.dispose();
            expected.g.dispose();
        }
    }

    @ParameterizedTest
    @CsvSource({"DIRECT,", "CODEX,", "CODEX,CODEX_TURN_FAILED", "CODEX,CODEX_INTERRUPTED"})
    void earlierCitationGapsCannotSettleAnUnknownCoordinatorAfterReopening(Notebook.Harness harness,
            TransportIssue issue) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Finite paths", "How many paths pass through a vertex?");
        String id = book.startReviewed(card, "", 1, harness).id();
        String origin = "https://example.invalid/paper/";
        var body = new StringBuilder("# Introduction\nConsider paths [1,2,3,4,5].\n\n# References\n");
        for (int i = 1; i <= 5; i++) body.append("[" + i + "] Example " + i + ". " + origin + i + "\n");
        book.saveDraft(id, 0, card.title(), body.toString());
        for (int i = 1; i <= 5; i++) {
            var file = Files.write(home.resolve("paper-" + i + ".pdf"), PaperPdf.draft("Reference", "Lemma " + i));
            String form = "操作=登记\n编号=S" + i + "\n题名=Reference\n来源=" + origin + i + "\n版本=v1\n页码=1\nPDF=" + file;
            assertTrue(SourceDesk.save(book, id, 1, home, profile, form).contains("已登记"));
            assertEquals(SourceDesk.Availability.READY, SourceDesk.probe(book, id, 1, profile, origin + i));
        }
        var run = book.run(id).orElseThrow();
        while (run.step() < 6) {
            var previous = run.dispatch("edition", "rules");
            run = LegacySkip.skip(previous.interrupted(previous.pending().id(), "fixture").recover());
        }
        String revision = "v1-" + "a".repeat(64);
        var first = run.dispatch(revision, "rules", ResearchRun.CallIds.random());
        var audit = new StepReport.Receipt(StepReport.Check.COMMIT, revision, "reference-audit-git",
                "sha256:" + "b".repeat(64));
        var prior = first.finish(first.pending().id(), new StepReport(revision, "private", StepReport.Meaning.INCOMPLETE,
                "", List.of("C5 缺原文"), List.of(audit), 1));
        var calls = ResearchRun.CallIds.random();
        var sent = prior.extend().dispatch(revision, "rules", calls);
        var owner = UUID.randomUUID();
        var budget = new StudioBudget(profile);
        try (var ticket = budget.begin(owner, id, 6, false, "private-model", calls.coordinator())) {
            ticket.finish(Outcome.UNKNOWN);
        }
        book.saveRun(id, sent.uncertain(sent.pending().id(), issue));
        var reopened = new Notebook(home, profile);
        assertEquals(harness, reopened.harness(id).orElseThrow());
        var unknown = reopened.run(id).orElseThrow();
        assertEquals(ResearchRun.Status.UNKNOWN, unknown.status());
        assertEquals(issue, unknown.pendingIssue());
        assertEquals(sent.pending(), unknown.pending());
        assertEquals(sent.used(), unknown.used());
        assertEquals(prior.gaps(), unknown.gaps());
        assertTrue(StudioReview.awaitingReceipt(unknown));
        var status = StudioReceiptStatus.read(profile, unknown);
        var sheet = StudioReview.receiptTemplate(unknown, status);
        assertTrue(sheet.contains("协调请求 受理未知") && sheet.contains("不能证明未受理"));
        if (issue == null) assertFalse(sheet.contains("本轮中断原因"));
        else assertTrue(sheet.contains(StudioReview.interruptionNotice(unknown)));
        var held = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=保持未知"), status);
        assertEquals(unknown, held);
        var lost = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=确认结果丢失"), status);
        assertEquals(ResearchRun.Status.BLOCKED, lost.status());
        assertEquals(1, lost.used());
        assertNull(lost.pending());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(Outcome.UNKNOWN, receipts.getFirst().usage().outcome());
        var notice = StudioResearch.notice(unknown);
        assertTrue(notice.contains("受理未知") && notice.contains("勿重发"), notice);
        assertFalse(notice.contains("本步待核") || notice.contains("private"));
        var advice = StudioResearch.guidance(unknown, false, true);
        assertTrue(advice.contains("不能判定本轮失败") && advice.contains("研究记录 → 核对请求"), advice);
        var steps = StudioResearch.receiptGuidance(unknown);
        assertTrue(steps.contains("保持未知") && steps.contains("已受理且结果无法恢复")
                && steps.contains("确认结果丢失"));
        assertFalse(StudioResearch.notice(sent).contains("受理未知"));
        assertFalse(StudioResearch.receiptGuidance(sent).contains("确认结果丢失"));
        assertFalse(StudioResearch.guidance(unknown.pause(), false, true).contains("核对请求"));
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(steps.lines().allMatch(line -> canvas.width(line, 18) <= 743));
            assertTrue(advice.lines().allMatch(line -> canvas.width(line, 17) <= 594));
        } finally {
            canvas.g.dispose();
        }
    }
}
