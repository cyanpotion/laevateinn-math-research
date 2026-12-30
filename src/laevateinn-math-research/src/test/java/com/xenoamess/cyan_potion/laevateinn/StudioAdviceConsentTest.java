package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Consent covers the chosen step's actual rule bytes, including uncommitted edits. */
final class StudioAdviceConsentTest {
    @TempDir Path home;
    private static final String FILE = "premises.md";

    private Path rules(String folder) throws IOException {
        Path root = Files.createDirectory(home.resolve(folder));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["premises.md"]}}
                """);
        return Files.writeString(root.resolve(FILE), "Local context\nCheck the hypotheses.");
    }

    @ParameterizedTest
    @CsvSource({"DIRECT,discuss", "DIRECT,codex", "CODEX,discuss", "CODEX,codex"})
    void stalePreviewCannotBindOrStartEitherDeskRequest(Notebook.Harness harness, String action) throws Exception {
        if (harness == Notebook.Harness.CODEX) {
            var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
            for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        }
        var bundled = rules("math_research_public");
        var privateFile = rules("private-library");
        var profile = home.resolve("profile");
        if (harness == Notebook.Harness.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges?");
        var id = book.startReviewed(card, "", 10, harness).id();
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> fail("No browser"));
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("合成账号"));
            assertTrue(advisor.followPriority());
            for (String button : List.of("library", "book_0", "paper_tools", "manuscript")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
            }
            var selection = new RuleSelection(home, profile);
            var before = book.rules().selectionRevision();
            preview(room, action, "内置公共规范");
            Files.writeString(bundled, "Check the new requirements.");
            assertEquals(before, book.rules().selectionRevision());
            reject(room, id);

            selection.choosePrivate(privateFile.getParent());
            selection.approve(selection.preview(FILE, "2"));
            preview(room, action, "仅已核准摘录");
            selection.revoke(FILE);
            reject(room, id);

            preview(room, action, "未就绪");
            selection.approve(selection.preview(FILE, "2"));
            reject(room, id);

            preview(room, action, "仅已核准摘录");
            Files.writeString(privateFile, "Changed local context\nCheck the hypotheses.");
            reject(room, id);
        }
    }

    private static void preview(ResearchSession room, String action, String scope) throws IOException {
        var caption = new AtomicReference<String>();
        room.editor = (title, initial, submit) -> {
            caption.set(title);
            room.form.request(title, initial, submit);
            assertFalse(initial.contains(FILE) || initial.contains("hypotheses") || initial.contains("规范"));
        };
        click(room, action);
        String title = caption.get();
        assertNotNull(title, () -> room.message);
        assertTrue(title.contains(scope), title);
        if (!scope.equals("未就绪")) {
            var snapshot = room.notebook.rules().snapshot(1, RuleLoader.Role.COORDINATOR);
            assertTrue(title.contains(snapshot.digest().substring(0, 12)), title);
        }
        assertFalse(title.contains(FILE) || title.contains("hypotheses") || title.contains("private-library"));
        assertFalse(room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("form_next")));
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
        room.nativeRelease(point.path("x").asInt(), point.path("y").asInt());
    }

    private static void reject(ResearchSession room, String id) throws IOException {
        click(room, "form_confirm");
        assertFalse(room.form.showing());
        assertTrue(room.message.contains("未发送"), () -> room.message);
        assertNull(room.consent.binding(id));
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertFalse(room.researchInProgress());
    }

    @Test void bothTransportsRecheckTheDigestWhenBuildingInstructions() throws Exception {
        var file = rules("math_research_public");
        var profile = home.resolve("profile");
        var loader = RuleLoader.selected(home, profile);
        var digest = loader.snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        Files.writeString(file, "Updated during dispatch.");

        try (Advisor advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> fail("No browser"))) {
            var owner = advisor.addAccount("合成账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            var failure = assertThrows(Advisor.Notice.class,
                    () -> advisor.research(owner, 1, "Trees", ignored -> fail(), digest));
            assertTrue(failure.getMessage().contains("规范"), failure::getMessage);
        }
        var accounts = SyntheticAccounts.open(home.resolve("other-profile"));
        var owner = accounts.add("合成账号");
        accounts.login(owner);
        accounts.select(owner);
        var codex = new SyntheticCodexCheck();
        try (var agent = codex.bind(accounts, owner, home.resolve("unused"), home.resolve("state"),
                UUID.randomUUID(), loader, "chosen", "high", ignored -> {})) {
            var failure = assertThrows(ResearchAgent.RoundFailure.class,
                    () -> agent.run(1, "Trees", Duration.ofSeconds(10), ignored -> fail(), digest));
            assertEquals(ResearchAgent.Delivery.REJECTED, failure.delivery());
            assertNull(codex.pipe);
        } finally {
            accounts.disconnect();
        }
    }
}
