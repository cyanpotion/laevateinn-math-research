package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionRecoveryTest {
    private static final Page PAGE = new Page("https://journal.test", "Review", "stamp",
            List.of(new Field("f1", "click", "Submit", List.of())));
    private static final String ACTION = "{\"reply\":\"请核对。\",\"action\":{\"field\":\"f1\",\"value\":\"\"}}";
    @TempDir Path home;
    private Path profile;
    private String paper;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
        book.saveDraft(paper, "Trees", "A test manuscript.");
    }

    private StudioSubmissionThread open() throws IOException {
        return new StudioSubmissionThread(home, profile, new Notebook(home, profile), paper, 1);
    }

    @Test void multilineCorrectionsRemainReplayableAfterInterruption() throws Exception {
        var desk = open();
        var prompt = desk.preview("帮我比较两个方案。", PAGE);
        String correction = "方案 A:\n只改题名。\n方案 B：\r\n只改摘要。";
        assertTrue(StudioSubmissionModel.safe(correction));
        assertThrows(IOException.class, () -> desk.answer(prompt, prompt.body(), (rules, body, progress) -> {
            desk.supplement(prompt, "STEERING", correction);
            desk.reload();
            desk.supplement(prompt, "STEERED", "本轮已收到插话。");
            throw new IOException();
        }, ignored -> {}));
        var cold = open();
        var saved = cold.history().entries();
        assertEquals(List.of("PLAYER", "PAGE", "STEERING", "STEERED", "INTERRUPTED"),
                saved.stream().map(Entry::kind).toList());
        var next = cold.preview("继续比较。", null);
        var history = JSON.readTree(next.body().split("本篇投稿历史\n", 2)[1].lines().findFirst().orElseThrow());
        assertEquals(correction, history.at("/2/text").textValue());
        assertEquals(saved, cold.history().entries());
        cold.answer(next, next.body(), (rules, body, progress) -> "只比较题名和摘要。", ignored -> {});
        assertEquals("CODEX", open().history().entries().getLast().kind());
        assertThrows(IOException.class, () -> cold.preview("请读 C:\\Users\\author", null));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void aLateAnswerOrInterruptionCannotCloseAnotherWindowsUnansweredTurn(boolean completed) throws Exception {
        var desk = open();
        var prompt = desk.preview("请核对投稿页。", PAGE);
        assertThrows(IOException.class, () -> desk.answer(prompt, prompt.body(), (rules, body, progress) -> {
            var other = open();
            other.note("PLAYER", "先别递交。");
            other.note("STEERING", "等我确认稿件版次。");
            desk.reload();
            assertThrows(IOException.class, () -> desk.supplement(prompt, "STEERED", "本轮已收到插话。"));
            if (!completed) throw new IOException();
            return ACTION;
        }, ignored -> {}));
        assertNull(desk.plan());
        var cold = open();
        assertEquals(List.of("PLAYER", "PAGE", "PLAYER", "STEERING"),
                cold.history().entries().stream().map(Entry::kind).toList());
        assertTrue(cold.preview("继续。", null).body().contains("上轮尚未保存完整回复"));
    }

    @ParameterizedTest @ValueSource(strings = {
            "{\"reply\":\"请核对。\",\"action\":{\"field\":\"f1\",\"value\":\"\"}",
            "{\"reply\":\" \",\"action\":{\"field\":\"f1\",\"value\":\"\"}}"
    })
    void anIncompleteReplyNeverBecomesAFinishedAnswer(String incomplete) throws Exception {
        var desk = open();
        var prompt = desk.preview("只核对页面。", PAGE);
        assertThrows(IOException.class, () -> desk.answer(prompt, prompt.body(), (rules, body, progress) -> {
            progress.accept(incomplete);
            return incomplete;
        }, ignored -> {}));
        assertNull(desk.plan());
        var cold = open();
        assertEquals(List.of("PLAYER", "PAGE", "INTERRUPTED"),
                cold.history().entries().stream().map(Entry::kind).toList());
        assertFalse(cold.preview("继续。", null).body().contains("请核对。"));
    }
}
