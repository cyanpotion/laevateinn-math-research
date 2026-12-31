package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectTimelineTest {
    private static final String TITLE = "Paths and trees";
    private static final String QUESTION = "How many paths join two vertices of a tree?";
    private static final Instant AT = Instant.parse("2025-04-07T06:05:04.123Z");
    @TempDir Path home;
    private Notebook book;
    private Path profile, collection;
    private String id;

    @BeforeEach void open() throws IOException {
        profile = home.resolve("玩家");
        book = new Notebook(home, profile);
        collection = book.collection();
        id = book.start(book.topics().add(TITLE, QUESTION, "自拟题记录").id(), "stable").id();
    }

    private String render(ResearchRun run) throws IOException {
        return ProjectTimeline.render(book, profile, collection, id, run);
    }

    private static StepReport reply(String answer, String gap) {
        return new StepReport("draft", answer, StepReport.Meaning.INCOMPLETE, answer.lines().findFirst().orElseThrow(),
                List.of(gap), List.of());
    }

    @Test void retainsTheWholeReplyOnceInDeskOrderIncludingMarkdownAndKnownTimes() throws Exception {
        var sent = book.run(id).orElseThrow().instruct("a", "先核对单点树。")
                .instruct("b", "再证明唯一性。").dispatch("draft", "rules");
        var answer = "已证唯一性。\n~~~~\n## 这仍是回复\n" + "逐项核对。\n".repeat(6000) + "保留末句。";
        var run = sent.finish(sent.pending().id(), reply(answer, "还需说明空路径约定。"))
                .withInstructionReceipt(sent.pending(), new ResearchRun.InstructionReceipt(UUID.randomUUID(), true, List.of()));
        book.saveRun(id, run);
        StudioDeskTimes.record(profile, collection, id, "a", AT);
        List<Instant> activityTimes;
        try (var log = new StudioDeskActivity(profile, collection, id)) {
            log.add(1, 1, "正在查阅单点树的定义。");
            log.add(3, 1, "核对路径的唯一性。");
            activityTimes = log.times().values().stream().sorted().toList();
        }
        String text = render(run);
        assertEquals(2, activityTimes.size());
        assertEquals(activityTimes, text.lines().filter(line -> line.contains("研究进度 · 第 1 步"))
                .map(line -> Instant.parse(line.substring(line.lastIndexOf(' ') + 1))).sorted().toList());
        int previous = -1;
        for (String fragment : List.of(TITLE, QUESTION, "自拟题记录", AT.toString(), "先核对单点树。",
                "正在查阅单点树的定义。", "再证明唯一性。", "预留请求", "核对路径的唯一性。",
                "莱雯婷 · 第 1 步 · 第 1 组 · 第 1 轮 · 时间未记录", "~~~~~text\n" + answer + "\n~~~~~",
                "回复明确未完成", "还需说明空路径约定。")) {
            int index = text.indexOf(fragment);
            assertTrue(index > previous);
            assertEquals(index, text.lastIndexOf(fragment));
            previous = index;
        }
        assertEquals(2, text.lines().filter(line -> line.contains("已回应")).count());
        assertFalse(text.contains("本轮未决"));
        assertEquals(text, render(run));
        assertEquals(run, book.run(id).orElseThrow());
    }

    @Test void anUnsettledRequestSurvivesAPauseWithoutInventingADeliveryOrAReply() throws Exception {
        var first = book.run(id).orElseThrow().dispatch("draft", "rules");
        var updated = first.instruct("during", "补证一般情形。");
        var old = updated.finish(first.pending().id(), reply("旧版仅有一个例子。", "旧稿问题"));
        var pending = book.saveRun(id, old.dispatch("draft", "rules"));
        String waiting = render(pending);
        assertTrue(waiting.contains("本轮未决"));
        assertTrue(waiting.contains("第 2 轮尚未计入"));
        assertTrue(waiting.contains("旧答复已隔离"));
        assertFalse(waiting.contains("已回应"));
        var unknown = book.saveRun(id, pending.uncertain(pending.pending().id(),
                ResearchRun.TransportIssue.CODEX_INTERRUPTED).pause());
        String paused = render(unknown);
        assertTrue(paused.contains("已暂停"));
        assertTrue(paused.contains("受理情况待核对"));
        assertTrue(paused.contains("Codex 本轮调用中断"));
        assertFalse(paused.contains("受理后中断"));
        assertEquals(1, paused.lines().filter(line -> line.contains("莱雯婷 ·")).count());
        assertEquals(unknown, book.run(id).orElseThrow());
    }

    @Test void openingAnUntouchedPaperNeedsNeitherAnActivityLogNorInstructionTimes() throws Exception {
        var run = book.run(id).orElseThrow();
        assertTrue(run.history().isEmpty());
        String empty = render(run);
        assertTrue(empty.contains(TITLE));
        assertTrue(empty.contains(QUESTION));
        assertFalse(empty.contains("本轮未决"));
        assertFalse(empty.contains("莱雯婷 ·"));
        String untimed = render(book.saveRun(id, run.instruct("legacy", "早期插话。")));
        assertTrue(untimed.contains("早期插话。"));
        assertTrue(untimed.lines().anyMatch(line -> line.contains("你 ·") && line.contains("时间未记录")));
    }

    @Test void aDifferentProfileSeesOnlyTheDeskCarriedByThisProject() throws Exception {
        var run = book.saveRun(id, book.run(id).orElseThrow().instruct("same", "原工程插话。"));
        StudioDeskTimes.record(profile, collection, id, "same", AT);
        try (var log = new StudioDeskActivity(profile, collection, id)) {
            log.add(1, 1, "原工程进度。");
        }
        Path next = home.resolve("另一档案");
        var reopened = new Notebook(home, next, collection);
        String text = ProjectTimeline.render(reopened, next, collection, id, reopened.run(id).orElseThrow());
        assertEquals(render(run), text);
        assertTrue(text.contains(AT.toString()));
        assertTrue(text.contains("原工程进度。"));
        assertEquals(text.indexOf("原工程进度。"), text.lastIndexOf("原工程进度。"));
    }

    @Test void theSameInstructionIdInAnotherCollectionOrPaperCannotSupplyMetadata() throws Exception {
        var run = book.saveRun(id, book.run(id).orElseThrow().instruct("same", "本篇插话。"));
        Path other = Files.createDirectory(home.resolve("另一论文集"));
        record Scope(Path player, Path shelf, String paper) {}
        for (var scope : List.of(new Scope(profile, other, id), new Scope(profile, collection, "another"))) {
            StudioDeskTimes.record(scope.player(), scope.shelf(), scope.paper(), "same", AT);
            try (var log = new StudioDeskActivity(scope.player(), scope.shelf(), scope.paper())) {
                log.add(0, 1, "另一研究的进度。");
            }
        }
        String text = render(run);
        assertTrue(text.contains("本篇插话。"));
        assertFalse(text.contains(AT.toString()));
        assertFalse(text.contains("另一研究的进度。"));
        assertThrows(IOException.class, () -> ProjectTimeline.render(book, profile, other, id, run));
        assertThrows(IOException.class, () -> render(ResearchRun.start("another", 1)));
        book.saveRun(id, run.pause());
        assertThrows(IOException.class, () -> render(run));
    }

    @Test void localDiagnosticsAndHiddenFieldsNeverBecomeDoctorMessages() throws Exception {
        String hidden = "Bearer private-fixture";
        var first = book.run(id).orElseThrow().instruct("private", hidden).dispatch("draft", hidden);
        var retry = first.finish(first.pending().id(), StepReport.localRetry("draft", "本机诊断")).dispatch("draft", hidden);
        var run = book.saveRun(id, retry.finish(retry.pending().id(), reply(hidden, hidden)));
        String text = render(run);
        assertFalse(text.contains(hidden));
        assertFalse(text.contains("莱雯婷 ·"));
        assertTrue(text.contains("本机检查未通过"));
        assertTrue(text.contains("私人信息已隐藏"));
    }

    @Test void keepsOlderRoundsAndSeparatesUninterpretedTextFromConfirmedReplies() throws Exception {
        var first = book.run(id).orElseThrow().dispatch("draft", "rules");
        var run = first.finish(first.pending().id(), StepReport.unverified("draft", "旧档尚未判读的文本。"));
        for (int i = 2; i <= 32; i++) {
            var sent = run.dispatch("draft", "rules");
            run = sent.finish(sent.pending().id(), reply("第 " + i + " 次证明。", "需要补证。"));
        }
        String text = render(book.saveRun(id, run));
        assertTrue(text.contains("工作流留存文本（未判读）"));
        assertTrue(text.contains("旧档尚未判读的文本。"));
        assertEquals(31, text.lines().filter(line -> line.contains("莱雯婷 ·")).count());
        assertTrue(text.contains("第 2 次证明。"));
        assertTrue(text.contains("第 32 次证明。"));
        assertEquals(text.indexOf("需要补证。"), text.lastIndexOf("需要补证。"));
    }

    @Test void damagedActivityCannotBeMistakenForAnEmptyJournal() throws Exception {
        var run = book.run(id).orElseThrow();
        String scope = StudioDeskTimes.scope(profile, collection, id, "desk-activity");
        ProfileFiles.updateDeskActivity(profile, scope, ignored -> new byte[]{1, 2});
        assertThrows(IOException.class, () -> render(run));
        assertArrayEquals(new byte[]{1, 2}, ProfileFiles.readDeskActivity(profile, scope).orElseThrow());
    }
}
