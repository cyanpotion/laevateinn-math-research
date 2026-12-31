package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioJournalAdviceConsentTest {
    @TempDir Path home;

    @ParameterizedTest
    @CsvSource({
            "DIRECT, 2, discuss, true",
            "CODEX,  2, discuss, true",
            "DIRECT, 3, discuss, false",
            "CODEX,  3, discuss, false",
            "DIRECT, 2, codex,   false",
            "CODEX,  2, codex,   false"
    })
    void searchScopeIsVisibleBeforeApprovingTheDeskRequest(Notebook.Harness route, int step,
                                                           String action, boolean search) throws Exception {
        if (route == Notebook.Harness.CODEX) {
            var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
            for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        }
        var profile = home.resolve("profile");
        if (route == Notebook.Harness.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges?");
        String paper = book.startReviewed(card, "", ResearchRun.UNLIMITED, route).id();
        var run = ResearchRun.start(paper, step).instruct("scope", "核对边界情形");
        assertTrue(run.unlimited());
        book.saveRun(paper, run);
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> fail("No browser"));
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("测试账号"));
            assertTrue(advisor.followPriority());
            room.nativeEditor();
            room.approval.bind((title, initial, accept) -> {
                assertTrue(title.contains("第 " + step + " 步"), title);
                assertTrue(title.contains(action.equals("discuss") ? "问莱雯婷" : "论文讨论"), title);
                assertTrue(title.contains(route == Notebook.Harness.CODEX ? "Codex" : "Responses 直连"), title);
                assertEquals(search, title.contains("必须联网检索"), title);
                assertEquals(!search, title.contains("不联网检索"), title);
                assertTrue(initial.contains("核对边界情形"));
                room.form.request(title, initial, accept);
            });
            click(room, "library");
            click(room, "book_0");
            click(room, "paper_tools");
            click(room, "manuscript");
            click(room, action);
            assertTrue(room.form.showing(), () -> room.message);
            var controls = room.state().path("controls");
            assertTrue(controls.valueStream().anyMatch(c -> c.path("id").asText().equals("form_confirm")
                    && c.path("nativeOnly").asBoolean()));
            assertFalse(controls.valueStream().anyMatch(c -> c.path("id").asText().equals("form_next")));
            click(room, "form_cancel");
            assertFalse(room.form.showing());
            assertNull(room.consent.binding(paper));
            assertFalse(room.researchInProgress());
            assertEquals(run, book.run(paper).orElseThrow());
        }
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
        room.nativeRelease(point.path("x").asInt(), point.path("y").asInt());
    }
}
