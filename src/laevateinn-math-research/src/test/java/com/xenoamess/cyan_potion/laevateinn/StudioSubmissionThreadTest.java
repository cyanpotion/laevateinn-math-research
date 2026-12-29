package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionThreadTest {
    private static final Page PAGE = new Page("https://journal.test", "Final review", "private-stamp",
            List.of(new Field("f1", "click", "Submit", List.of())));
    private static final String ACTION = "{\"reply\":\"请核对。\",\"action\":{\"field\":\"f1\",\"value\":\"\"}}";
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String paper;
    private StudioSubmissionThread desk;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = start("Stars");
        desk = open(paper, 1);
    }

    private String start(String title) throws IOException {
        var id = book.start(book.topics().add(title, "How many leaves? " + title).id(), "stable").id();
        book.saveDraft(id, title, "A synthetic draft.");
        return id;
    }

    private StudioSubmissionThread open(String id, int version) throws IOException {
        return new StudioSubmissionThread(home, profile, book, id, version);
    }

    private static void stale(StudioSubmissionThread target, StudioSubmissionThread.Prompt old) {
        var before = target.history();
        assertThrows(IOException.class, () -> target.answer(old, old.body(),
                (rules, body, stream) -> fail("Forwarded a stale prompt"), ignored -> {}));
        assertEquals(before, target.history());
        assertNull(target.plan());
    }

    @Test void evenAnEmptyHistoryBindsToOnePaperAndOneOpening() throws Exception {
        var old = desk.preview("只发给第一篇。", null);
        stale(open(start("Trees"), 1), old);
        stale(open(paper, 1), old);
    }

    @Test void theSameHistoryHeadCannotTransferAnApprovalToANewerEdition() throws Exception {
        desk.note("CHECKED", "期刊收英文稿。");
        var old = desk.preview("请核对第一版。", PAGE);
        book.saveDraft(paper, "Stars", "Second draft.");
        stale(desk, old);
        var next = open(paper, 2);
        assertEquals(old.head(), next.history().head());
        stale(next, old);
    }

    @Test void changingTheRegisteredJournalInvalidatesAPreviewEvenWithoutAWorkspaceEntry() throws Exception {
        var old = desk.preview("请帮我准备附信。", PAGE);
        var form = StudioSubmissions.template(profile, paper).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=Test Journal").replace("\n版本=", "\n版本=1");
        assertTrue(StudioSubmissions.record(profile, paper, form).startsWith("已在本机登记"));
        stale(desk, old);
    }

    @Test void aWorkerInterruptedInsideTheModelPreservesThePartialTurnAndInterruptStatus() throws Exception {
        var question = desk.preview("本轮还没有答复。", PAGE);
        var worker = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, () -> desk.answer(question, question.body(), (rules, body, preview) -> {
                preview.accept("不要保留临时片段");
                Thread.currentThread().interrupt();
                throw new InterruptedException();
            }, ignored -> {}));
            return Thread.currentThread().isInterrupted();
        });
        Thread.startVirtualThread(worker);
        assertTrue(worker.get());
        var cold = open(paper, 1);
        assertEquals(List.of("PLAYER", "PAGE", "INTERRUPTED"), cold.history().entries().stream().map(Entry::kind).toList());
        var next = cold.preview("继续讨论。", null);
        assertTrue(next.body().contains(question.question()));
        assertFalse(next.body().contains("不要保留临时片段"));
        assertNull(cold.plan());
    }

    @Test void anEditionSavedDuringInferenceCannotProduceAStaleClickPlan() throws Exception {
        var old = desk.preview("请给出建议。", PAGE);
        assertThrows(IOException.class, () -> desk.answer(old, old.body(), (rules, body, preview) -> {
            book.saveDraft(paper, "Stars", "A new draft.");
            return ACTION;
        }, ignored -> {}));
        assertNull(desk.plan());
        var cold = open(paper, 2);
        assertNull(cold.plan());
        assertTrue(cold.history().entries().stream().allMatch(e -> e.edition() == 1));
        assertFalse(cold.history().entries().stream().anyMatch(e -> "PROPOSED".equals(e.kind())));
    }

    @Test void aFormulaInTheModelReplySurvivesAColdFollowUp() throws Exception {
        String formula = "在附信中可写 \\(x\\in\\mathbb{R}\\)，也可以给出 \\ldots。";
        String result = JSON.writeValueAsString(java.util.Map.of("reply", formula));
        var prompt = desk.preview("可以写...吗？", null);
        desk.answer(prompt, prompt.body(), (rules, body, preview) -> result, ignored -> {});
        var cold = open(paper, 1);
        assertEquals(result, cold.history().entries().getLast().text());
        String body = cold.preview("继续。", null).body();
        String history = body.split("本篇投稿历史\n", 2)[1].split("\n当前网页  ", 2)[0];
        assertEquals(formula, StudioSubmissionThread.visible(JSON.readTree(history).at("/1/text").textValue()));
    }

    @Test void aMathQuestionRemainsReplayableAfterJsonEscapingAndColdReopen() throws Exception {
        String question = "附信中能写 \\(x\\in\\mathbb{R}\\) 吗？";
        var prompt = desk.preview(question, null);
        desk.answer(prompt, prompt.body(), (rules, body, preview) -> "可以。", ignored -> {});
        var cold = open(paper, 1);
        assertEquals(question, cold.history().entries().getFirst().text());
        var body = cold.preview("继续。", null).body();
        assertTrue(StudioSubmissionModel.safe(body));
        String history = body.split("本篇投稿历史\n", 2)[1].split("\n当前网页  ", 2)[0];
        assertEquals(question, JSON.readTree(history).at("/0/text").textValue());
        cold.note("CHECKED", "\\\\server\\private");
        assertThrows(IOException.class, () -> cold.preview("继续。", null));
    }

    public static class PowerLoss {
        private static final int EXIT = 73;
        private static final String FIRST = "先不要重投。";
        private static final String SECOND = "请先查稿号。\n再核对状态。";
        private static final List<String> BEFORE_STOP = List.of(
                "ACTION_APPROVED", "PLAYER", "PAGE", "STEERING", "STEERED", "STEERING");

        public static void main(String[] args) throws Exception {
            Path home = Path.of(URI.create(args[0]));
            Path profile = home.resolve("profile");
            var desk = new StudioSubmissionThread(home, profile, new Notebook(home, profile), args[1], 1);
            var prompt = desk.preview("如何核对上次操作？", PAGE);
            desk.answer(prompt, prompt.body(), (instructions, body, preview) -> {
                preview.accept("只在内存中的片段");
                // Power fails between persisting the second correction and receiving its acknowledgement.
                desk.note("STEERING", FIRST);
                desk.note("STEERED", "本轮已收到插话。");
                desk.note("STEERING", SECOND);
                desk.reload();
                assertEquals(BEFORE_STOP, desk.history().entries().stream().map(Entry::kind).toList());
                Runtime.getRuntime().halt(EXIT);
                return ACTION;
            }, ignored -> {});
        }
    }

    @Test void aHardStopDuringStreamingRetainsTheQuestionAndDoesNotRetryAnUnconfirmedAction() throws Exception {
        // Simulate the durable state after authorization and before the browser returns.
        desk.note("ACTION_APPROVED", "点击提交，结果待核对。");
        var other = open(start("Trees"), 1);
        other.recordProgress("另一篇已上传附信。");
        var output = home.resolve("worker.log");
        Path java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        var builder = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Djava.io.tmpdir=" + home, "-Duser.home=" + home, "-Djava.awt.headless=true",
                PowerLoss.class.getName(), home.toUri().toASCIIString(), paper)
                .redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));
        for (var key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            builder.environment().put(key, home.toString());
        var child = builder.start();
        try {
            assertTrue(child.waitFor(60, TimeUnit.SECONDS));
            assertEquals(PowerLoss.EXIT, child.exitValue(), Files.readString(output));
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
        book.saveDraft(paper, "Stars", "Second draft.");
        var cold = open(paper, 2);
        var saved = cold.history();
        assertEquals(PowerLoss.BEFORE_STOP, saved.entries().stream().map(Entry::kind).toList());
        assertEquals(List.of(PowerLoss.FIRST, PowerLoss.SECOND), saved.entries().stream()
                .filter(e -> e.kind().equals("STEERING")).map(Entry::text).toList());
        assertTrue(saved.entries().stream().allMatch(e -> e.edition() == 1));
        var next = cold.preview("接着说。", PAGE);
        assertTrue(next.body().contains("上轮尚未保存完整回复"));
        assertTrue(next.body().contains("如何核对上次操作？"));
        assertFalse(next.body().contains("只在内存中的片段"));
        assertFalse(next.body().contains("另一篇已上传附信。"));
        var replay = JSON.readTree(next.body().split("本篇投稿历史\n", 2)[1].lines().findFirst().orElseThrow());
        assertEquals(PowerLoss.BEFORE_STOP, replay.valueStream().map(e -> e.path("role").textValue()).toList());
        assertEquals(saved.entries().stream().map(Entry::text).toList(),
                replay.valueStream().map(e -> e.path("text").textValue()).toList());
        assertEquals(saved, cold.history());
        assertTrue(cold.uncertain());
        assertNull(cold.plan());
        cold.answer(next, next.body(), (rules, body, preview) -> ACTION, ignored -> {});
        assertNull(cold.plan());
        assertTrue(cold.uncertain());
        assertEquals(List.of("PLAYER", "PAGE", "CODEX"),
                cold.history().entries().stream().skip(saved.size()).map(Entry::kind).toList());
        assertFalse(cold.preview("再核对。", null).body().contains("上轮尚未保存完整回复"));
        assertEquals(other.history(), open(other.id, 1).history());
    }
}
