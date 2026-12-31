package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Capture the editable desk forms without approving a request or launching Codex. */
final class StudioDiscussionPreviewTest {
    @TempDir Path home;

    @ParameterizedTest @ValueSource(ints = {1, 6})
    void onlyOpeningAdviceRequiresSearchOnADefaultCodexPaper(int step) throws Exception {
        var profile = home.resolve("profile");
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "").id();
        book.saveDraft(paper, 0, "Trees", "Let T be a finite tree.");
        book.saveRun(paper, ResearchRun.start(paper, step).instruct("scope", "核对边界情形"));

        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> { });
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("测试账号"));
            assertTrue(advisor.followPriority());
            for (String id : List.of("library", "book_0", "paper_tools", "manuscript")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
            }
            var titles = new ArrayList<String>();
            var materials = new ArrayList<String>();
            room.editor = (title, initial, submit) -> {
                titles.add(title);
                materials.add(initial);
                room.form.request(title, initial, ignored -> fail("Preview must not authorize a request"));
            };
            for (String id : List.of("discuss", "codex")) {
                click(room, id);
                assertTrue(room.form.showing(), () -> room.message);
                assertTrue(room.state().path("controls").valueStream()
                        .noneMatch(c -> c.path("id").asText().equals("form_next")));
                click(room, "form_cancel");
            }
            assertEquals(2, titles.size(), () -> room.message);
            String advice = titles.getFirst(), discussion = titles.getLast();
            assertTrue(advice.contains("问莱雯婷") && advice.contains("Codex 保留本机会话")
                    && advice.contains("不可插话"), advice);
            assertTrue(advice.contains(step == 1 ? "必须联网检索" : "不联网检索"), advice);
            assertTrue(discussion.contains("论文讨论") && discussion.contains("Codex 只读讨论")
                    && discussion.contains("不联网检索") && discussion.contains("保留本机会话"), discussion);
            for (String title : titles) {
                assertTrue(title.contains("第 " + step + " 步") && title.contains("测试账号"), title);
                assertTrue(title.contains("框内内容和本步所选规范") && title.contains("确认前可删改"), title);
                assertTrue(title.contains("可能消耗 ChatGPT 方案用量"), title);
            }
            assertEquals(materials.getFirst(), materials.getLast());
            String material = materials.getFirst();
            assertTrue(material.contains("核对边界情形") && material.contains("Let T be a finite tree."));
            assertFalse(material.contains("Responses") || material.contains("Codex"));
            assertNull(room.consent.binding(paper));
            assertFalse(room.researchInProgress());
        }
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    @Test void handoffKeepsTheRouteAndScopeOnTheFirstPinnedLine() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            var rows = StudioTransferPanel.wrap(canvas.metrics(18), StudioHandoff.DISCUSSION_SUMMARY);
            assertEquals(2, rows.size(), rows::toString);
            // A manually disabled account adds a warning above this line.
            String first = rows.getFirst();
            assertTrue(first.contains("Codex 只读") && first.contains("不联网检索"), first);
            assertTrue(first.contains("向 ChatGPT 发送下文和本步所选规范"), first);
            assertTrue(rows.getLast().contains("不复制原账号记录") && rows.getLast().contains("不自动采纳"));
        } finally {
            canvas.g.dispose();
        }
    }
}
