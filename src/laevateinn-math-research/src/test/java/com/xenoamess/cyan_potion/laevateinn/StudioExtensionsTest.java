package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExtensions.Action;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Offscreen desktop events, synthetic registrations, no live model or external marketplace. */
@Timeout(90)
final class StudioExtensionsTest {
    @TempDir Path home;

    private ResearchSession room() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var s = new ResearchSession(home, profile, false, advisor);
        s.accounts.refresh.close();
        var id = advisor.addAccount("Local lab");
        advisor.login(id);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Test", List.of("high", "low"))));
        advisor.select("fixture", "high");
        s.nativeEditor();
        return s;
    }

    private static void open(ResearchSession s) {
        s.execute("press", JSON.createObjectNode().put("id", "settings"));
        click(s, "capabilities");
        click(s, "ext_open");
        assertTrue(s.extensions.showing());
    }

    private static void click(ResearchSession s, String id) {
        var button = s.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + s.extensions.tab() + " " + s.extensions.notice()));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", at));
        assertTrue(s.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private static void confirm(ResearchSession s) throws InterruptedException {
        assertTrue(s.extensions.confirming());
        click(s, "ext_confirm");
        while (s.extensions.busy()) {
            s.tick();
            Thread.sleep(10);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"en", "zh-CN"})
    void nativeOnlySheetAndPreviewsKeepMessagesOutOfAutomation(String language) throws Exception {
        try (var s = room()) {
            s.language.texts().setLanguage(language);
            open(s);
            s.nativeCapture(() -> fail("A native preview cannot be captured by automation"));
            byte[] mask = s.screenshot();
            for (String tab : List.of("skills", "apps", "plugins")) {
                click(s, "ext_tab_" + tab);
                click(s, "plugins".equals(tab) ? "ext_online" : "ext_refresh");
                assertTrue(s.extensions.confirming());
                click(s, "ext_cancel");
                assertFalse(s.extensions.busy());
            }
            click(s, "ext_tab_agents");
            String question = "Count the edges in a tree. ".repeat(65);
            s.editor = (title, initial, answer) -> answer.accept(question);
            click(s, "ext_spawn");
            click(s, "ext_next");
            click(s, "ext_prev");
            String state = s.state().toString();
            assertFalse(state.contains("Count the edges"));
            assertFalse(state.contains("Local lab"));
            assertFalse(state.contains(s.advisor.selectedAccount().orElseThrow().toString()));
            assertArrayEquals(mask, s.screenshot());
            s.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertFalse(s.extensions.confirming());
            assertTrue(s.extensions.showing());
            assertFalse(s.extensions.busy());
            s.editor = (title, initial, answer) -> answer.accept("token=not-for-sending");
            click(s, "ext_spawn");
            assertEquals("private", s.extensions.notice());
            assertFalse(s.extensions.confirming());
            assertTrue(s.language.texts().missing().isEmpty(), () -> s.language.texts().missing().toString());
            click(s, "ext_back");
            assertFalse(s.extensions.showing());
        }
    }

    @Test void noAccountOrMissingDistributionCannotGrantAnExtension() throws Exception {
        try (var s = new ResearchSession(home, home.resolve("blank"), false)) {
            open(s);
            click(s, "ext_allow");
            assertEquals("account", s.extensions.notice());
            assertFalse(s.extensions.hasSession());
        }
        try (var s = room()) {
            open(s);
            click(s, "ext_tab_plugins");
            click(s, "ext_local");
            while (s.extensions.busy()) {
                s.tick();
                Thread.sleep(10);
            }
            assertEquals("codex", s.extensions.notice());
            assertFalse(s.extensions.loaded());
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities());
        }
    }

    @Test void delegationRequiresConfirmationAndCannotMigrateAcrossOwnersOrBooks() throws Exception {
        try (var s = room()) {
            var id = s.advisor.selectedAccount().orElseThrow();
            var store = s.notebook.store();
            s.paper = new PaperStore.Paper("imported-id", "A", home.resolve("a"), List.of());
            s.kind = Notebook.Kind.IMPORTED;
            open(s);
            click(s, "ext_allow");
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities());
            confirm(s);
            var grant = s.extensions.capabilities();
            assertTrue(grant.multiAgent() && grant.valid());
            assertSame(grant, s.extensions.capabilities(id, s.paper.id(), store));
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities(UUID.randomUUID(), s.paper.id(), store));
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities(id, "other", store));
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities(id, s.paper.id(), new PaperStore(s.collection)));
            click(s, "ext_back");
            assertTrue(grant.valid());
            click(s, "ext_open");
            click(s, "ext_revoke");
            assertFalse(grant.valid());
            click(s, "ext_allow");
            confirm(s);
            assertFalse(grant.valid());
            var again = s.extensions.capabilities();
            s.paper = null;
            s.tick();
            assertFalse(again.valid());
            assertSame(CodexCapabilities.NONE, s.extensions.capabilities());
            click(s, "ext_allow");
            confirm(s);
            var last = s.extensions.capabilities();
            var second = s.advisor.addAccount("Second fixture");
            s.advisor.login(second);
            s.advisor.moveAccount(second, 0);
            assertTrue(s.advisor.followPriority());
            s.tick();
            assertFalse(last.valid());
            assertFalse(s.extensions.hasSession());
        }
    }

    @Test void changingModelInvalidatesEvenAPreviewAndResetRevokesCapturedContext() throws Exception {
        try (var s = room()) {
            open(s);
            click(s, "ext_allow");
            s.advisor.select("fixture", "low");
            confirm(s);
            assertEquals("changed", s.extensions.notice());
            assertFalse(s.extensions.capabilities().enabled());
            click(s, "ext_allow");
            confirm(s);
            var grant = s.extensions.capabilities();
            click(s, "ext_reset");
            assertTrue(grant.valid());
            confirm(s);
            assertFalse(grant.valid());
            assertFalse(s.extensions.hasSession());
        }
    }

    @Test void actionDiscoveryDistinguishesInstallEnableUseAndConnect() {
        assertEquals(List.of(Action.INSTALL), StudioExtensions.actions(
                new Entry(Kind.PLUGIN, "id", "Plugin", "", false, false, false, true, false)));
        assertEquals(List.of(Action.ENABLE, Action.UNINSTALL), StudioExtensions.actions(
                new Entry(Kind.PLUGIN, "id", "Plugin", "", true, false, false, true, false)));
        assertEquals(List.of(Action.SELECT, Action.DISABLE), StudioExtensions.actions(
                new Entry(Kind.SKILL, "id", "Skill", "", true, true, false, true, false)));
        assertEquals(List.of(Action.DESELECT, Action.DISABLE), StudioExtensions.actions(
                new Entry(Kind.APP, "id", "App", "", true, true, true, true, false)));
        assertEquals(List.of(Action.AUTHORIZE), StudioExtensions.actions(
                new Entry(Kind.APP, "id", "App", "", false, false, false, true, true)));
        assertTrue(StudioExtensions.actions(
                new Entry(Kind.PLUGIN, "id", "Plugin", "", false, false, false, false, false)).isEmpty());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void localMarketplaceAndSkillsRoundTripThroughTheRealCodexCatalog() throws Exception {
        SinglePaperSteeringJourneyTest.install(home);
        var market = Files.createDirectory(home.resolve("market"));
        Files.writeString(Files.createDirectories(market.resolve(".agents/plugins")).resolve("marketplace.json"), """
                {"name":"local-market","plugins":[{"name":"local-lesson","source":{"source":"local","path":"./plugins/local-lesson"},
                "policy":{"installation":"AVAILABLE","authentication":"ON_INSTALL"},"category":"Math"}]}
                """);
        var plugin = market.resolve("plugins/local-lesson");
        Files.writeString(Files.createDirectories(plugin.resolve(".codex-plugin")).resolve("plugin.json"), """
                {"name":"local-lesson","version":"1.0.0","description":"Local fixture","skills":"./skills/"}
                """);
        skill(plugin.resolve("skills/lesson"), "lesson");
        var extras = home.resolve("extras");
        for (int i = 0; i < 9; i++) skill(extras.resolve("fixture-" + i), "fixture-" + i);
        try (var s = room()) {
            open(s);
            click(s, "ext_tab_plugins");
            s.editor = (title, initial, answer) -> answer.accept(market.toString());
            click(s, "ext_market");
            confirm(s);
            assertEquals("done", s.extensions.notice());
            click(s, "ext_install");
            confirm(s);
            assertFalse(s.extensions.capabilities().enabled());
            click(s, "ext_select");
            confirm(s);
            var grant = s.extensions.capabilities();
            assertTrue(grant.enabled() && grant.valid());
            click(s, "ext_deselect");
            while (s.extensions.busy()) {
                s.tick();
                Thread.sleep(10);
            }
            assertFalse(grant.valid());
            assertFalse(s.extensions.capabilities().enabled());
            click(s, "ext_uninstall");
            confirm(s);
            assertTrue(s.extensions.actions().contains(Action.INSTALL));
            click(s, "ext_tab_skills");
            s.editor = (title, initial, answer) -> answer.accept(extras.toString());
            click(s, "ext_root");
            confirm(s);
            assertTrue(s.extensions.size() >= 9);
            click(s, "ext_after");
            assertEquals(6, s.extensions.index());
            click(s, "ext_before");
            click(s, "ext_row_0");
            click(s, "ext_disable");
            confirm(s);
            click(s, "ext_enable");
            confirm(s);
            click(s, "ext_select");
            confirm(s);
            assertTrue(s.extensions.capabilities().enabled());
            assertTrue(s.extensions.capabilities().valid());
            assertTrue(s.language.texts().missing().isEmpty(), () -> s.language.texts().missing().toString());
        }
    }

    private static void skill(Path folder, String name) throws IOException {
        Files.writeString(Files.createDirectories(folder).resolve("SKILL.md"),
                "---\nname: " + name + "\ndescription: A local fixture\n---\nAnswer briefly.\n");
    }
}
