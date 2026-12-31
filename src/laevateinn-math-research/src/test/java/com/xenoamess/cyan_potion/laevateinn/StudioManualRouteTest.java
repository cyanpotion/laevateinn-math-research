package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the two desktop entry points without authorizing any transmission. */
final class StudioManualRouteTest {
    @TempDir Path home;
    private ResearchSession room;
    private final List<String> previews = new ArrayList<>();

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void open(StudioExecution.Mode mode, int step) throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, mode);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Paths", "How many edges?");
        String id = book.startReviewed(card, "", ResearchRun.UNLIMITED, Notebook.Harness.valueOf(mode.name())).id();
        book.saveRun(id, ResearchRun.start(id, step).instruct("scope", "核对边界情形"));
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> fail("No browser"));
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("测试账号"));
        assertTrue(advisor.followPriority());
        for (String name : List.of("library", "book_0", "paper_tools", "manuscript")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", name)).path("ok").asBoolean());
        }
        assertEquals(mode, room.activePaperMode);
        assertFalse(room.codex.installed());
        room.editor = (title, initial, submit) -> {
            previews.add(title);
            room.form.request(title, initial, ignored -> fail("No submission"));
        };
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    private String preview(String id) {
        click(id);
        assertTrue(room.form.showing(), () -> room.message);
        assertFalse(room.state().path("controls").valueStream()
                .anyMatch(c -> c.path("id").asText().equals("form_next")));
        click("form_cancel");
        return previews.getLast();
    }

    @ParameterizedTest @ValueSource(ints = {1, 6})
    void directPaperNeedsNoCodexEvenAfterChangingTheNewPaperPreference(int step) throws Exception {
        open(DIRECT, step);
        room.execution.save(StudioExecution.Feature.RESEARCH, CODEX);
        assertTrue(StudioDesk.paperChannel(room.activePaperMode).contains("Responses 直连"));
        String advice = preview("discuss");
        String discussion = preview("codex");
        for (String title : List.of(advice, discussion)) {
            assertTrue(title.contains("Responses 直连") && title.contains("不可插话"), title);
            assertFalse(title.contains("Codex") || title.contains("保留本机会话"), title);
        }
        assertTrue(advice.contains("问莱雯婷") && advice.contains(step == 1 ? "必须联网检索" : "不联网检索"));
        assertTrue(discussion.contains("论文讨论") && discussion.contains("不联网检索")
                && discussion.contains("保留本机请求登记"));
        assertFalse(room.researchInProgress());
        assertNull(room.consent.binding(room.paper.id()));
    }

    @ParameterizedTest @ValueSource(strings = {"discuss", "codex"})
    void aCodexPaperRequiresInstallationForEitherAction(String id) throws Exception {
        open(CODEX, 1);
        room.execution.save(StudioExecution.Feature.RESEARCH, DIRECT);
        assertTrue(StudioDesk.paperChannel(room.activePaperMode).contains("Codex"));
        click(id);
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        assertTrue(room.message.contains("本篇固定使用 Codex"), () -> room.message);
        assertTrue(room.message.contains("检查发行目录") && room.message.contains("检查 Codex"), () -> room.message);
        assertEquals(CODEX, room.activePaperMode);
        assertTrue(previews.isEmpty());
    }

    @Test void pendingDiscussionBlocksOnlyTheDiscussionOnADirectPaper() throws Exception {
        open(DIRECT, 1);
        var owner = room.advisor.selectedAccount().orElseThrow();
        var ledger = new DiscussionLedger(home.resolve("profile"));
        String paper = room.paper.id();
        var receipt = ledger.begin(owner, paper);
        assertTrue(preview("discuss").contains("问莱雯婷"));
        assertTrue(preview("codex").contains("上轮可能已送达"));
        assertEquals(receipt, ledger.pending(owner, paper).orElseThrow());
    }

    @Test void anUnverifiedChannelCannotOpenAPreview() throws Exception {
        open(DIRECT, 1);
        room.activePaperMode = null;
        assertTrue(StudioDesk.paperChannel(null).contains("待核对"));
        click("discuss");
        assertTrue(room.message.contains("核对本篇固定通道"));
        assertTrue(previews.isEmpty());
    }
}
