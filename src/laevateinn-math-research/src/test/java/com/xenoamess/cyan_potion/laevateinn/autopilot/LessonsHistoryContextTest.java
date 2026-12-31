package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LessonsHistoryContextTest {
    private static final Path HOME = Path.of("").toAbsolutePath();
    private static final String PRIVATE = "SYNTHETIC_PRIVATE";
    private static final String REV = PRIVATE + "-revision";
    @TempDir Path root;

    private static Receipt record(Check check) {
        return new Receipt(check, REV, PRIVATE + "-reviewer", PRIVATE + "-path");
    }

    private static ResearchRun settle(ResearchRun run, String before, Meaning meaning, Receipt... receipts) {
        var sent = run.dispatch(before, PRIVATE + "-rules");
        var reply = new StepReport(REV, PRIVATE + " 已通过全部盲核", meaning, PRIVATE,
                List.of(PRIVATE + "-gap"), List.of(receipts));
        return sent.finish(sent.pending().id(), REV, reply);
    }

    @Test void onlyApprovedCountsReachTheActualCoordinator() throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var other = book.start(book.topics().add("Cycles", "Are cycles simple?").id(), "", 1).id();
        var otherAudit = settle(ResearchRun.start(other, 6, 1), REV, Meaning.INCOMPLETE, record(Check.BLIND));
        book.saveRun(other, LegacySkip.skip(otherAudit));
        var id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", "An earlier draft " + PRIVATE);
        book.saveDraft(id, 1, "Trees", "Every tree is connected.");
        var run = ResearchRun.start(id, 3, 1);
        run = settle(run, "old", Meaning.BLOCKED, record(Check.REVISIONS)).skip();
        run = LegacySkip.skip(settle(run, REV, Meaning.UNCLEAR));
        run = settle(run, REV, Meaning.INCOMPLETE, record(Check.REVIEW)).skip();
        run = LegacySkip.skip(settle(run, REV, Meaning.INCOMPLETE, record(Check.INITIAL),
                new Receipt(Check.BLIND, "different", PRIVATE, PRIVATE)));
        book.saveRun(id, run);

        var sent = new AtomicReference<ResearchInstructions.Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, ResearchInstructions.Message message, boolean search,
                                         boolean independent, int step) {
                assertEquals(7, step);
                assertFalse(search || independent);
                assertTrue(sent.compareAndSet(null, message));
                return """
                        {"status":"BLOCKED","summary":"缺少依据","quote":"缺少依据","gaps":["是否允许补充私人笔记？"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
                        """;
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(7, new LessonsStage()), ignored -> {})) {
            pilot.start(run, 70, Stage.revisionOf(book, id), channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        assertNotNull(sent.get());
        String input = sent.get().input();
        String notes = JsonMapper.builder().build().readTree(input).path("本篇获准资料").asText();
        assertTrue(notes.contains("第 3 步记录 1 轮，退回续查 0 轮，受阻 1 轮，稿件版本变化 1 轮"));
        assertTrue(notes.contains("含修订前后证据回执 1 轮"));
        assertTrue(notes.contains("第 5 步记录 1 轮，退回续查 1 轮"));
        assertTrue(notes.contains("含独立审稿原分回执 1 轮"));
        assertTrue(notes.contains("第 6 步记录 1 轮") && notes.contains("含全量初核表回执 1 轮"));
        assertFalse(notes.contains("含独立只读全量盲核表回执"));
        assertTrue(notes.contains("[3, 4, 5, 6]") && notes.contains("跳过的工作不能写作已完成"));
        assertFalse(input.contains(PRIVATE) || input.contains("已通过全部盲核") || input.contains("An earlier draft"));
        assertFalse(input.contains(other) || input.contains("Cycles"));
    }

    @Test void resetsDiscardSupersededRoundsAndQuarantinesNeverCount() throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add("Paths", "Are paths finite?").id(), "", 1).id();
        book.saveDraft(id, 0, "Paths", "Every path in a tree is finite.");
        var run = settle(ResearchRun.start(id, 5, 1), REV, Meaning.INCOMPLETE, record(Check.REVIEW)).skip();
        run = settle(run, REV, Meaning.COLLISION, record(Check.OVERLAP)).derive();
        run = settle(run, REV, Meaning.INCOMPLETE, record(Check.DERIVATIVE)).skip();
        for (int step = 2; step < 5; step++) run = LegacySkip.skip(settle(run, REV, Meaning.UNCLEAR));
        var sent = run.dispatch("other", PRIVATE);
        var stale = new StepReport(REV, PRIVATE, Meaning.UNCLEAR, "", List.of(), List.of(record(Check.REVIEW)));
        run = sent.finish(sent.pending().id(), stale).skip();
        run = LegacySkip.skip(settle(run, REV, Meaning.INCOMPLETE, record(Check.BLIND))).reaudit();
        run = LegacySkip.skip(settle(run, REV, Meaning.INCOMPLETE, record(Check.INITIAL), record(Check.INITIAL)));
        var stage = new LessonsStage();
        var ctx = new Stage.Context(book, HOME, profile, run, 1, 70, Stage.revisionOf(book, id));
        String notes = stage.context(ctx);
        assertTrue(notes.contains("第 6 步记录 1 轮"));
        assertFalse(notes.contains("第 5 步记录") || notes.contains("审稿原分") || notes.contains("盲核表"));
        assertFalse(notes.contains("初核表") || notes.contains(PRIVATE));
    }
}
