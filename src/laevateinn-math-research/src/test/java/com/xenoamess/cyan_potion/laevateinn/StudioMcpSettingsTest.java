package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

@Timeout(30)
class StudioMcpSettingsTest {
    private static final String ENDPOINT = "https://catalog.example.org/mcp";
    private static final URI LINK = URI.create("https://identity.example.org/verify?state=one-time-example");

    private static ResearchSession open(Path home, String language) throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("Synthetic"));
        assertTrue(advisor.followPriority());
        assertTrue(room.language.texts().setLanguage(language));
        room.execute("press", JSON.createObjectNode().put("id", "settings"));
        return room;
    }

    private static void await(ResearchSession room, BooleanSupplier waiting) throws InterruptedException {
        while (waiting.getAsBoolean()) {
            room.tick();
            Thread.sleep(2);
        }
    }

    private static void click(ResearchSession room, String id) {
        var state = room.state();
        assertFalse(state.toString().contains("example.org"));
        var control = state.path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(control.path("nativeOnly").asBoolean(), id);
        int x = control.path("x").asInt(), y = control.path("y").asInt();
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertThrows(RuntimeException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        room.nativeRelease(x, y);
    }

    @ParameterizedTest @ValueSource(strings = {"zh-CN", "en"})
    void localControlsSaveDisabledUntilConfirmedAndHidePrivateFields(String language, @TempDir Path home)
            throws Exception {
        try (var room = open(home, language)) {
            click(room, "capabilities");
            click(room, "mcp_settings");
            var page = room.mcpSettings;
            await(room, page::busy);
            assertTrue(page.showing());
            assertTrue(page.entries.isEmpty());
            byte[] masked = room.screenshot();
            click(room, "mcp_add_http");
            assertTrue(room.form.showing());
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText(language.equals("en") ? "Name=catalog\nURL=" + ENDPOINT + "\nWeb hosts=verify.example.org"
                    : "名称=catalog\n地址=" + ENDPOINT + "\n网页域名=verify.example.org");
            click(room, "form_confirm");
            await(room, page::busy);
            assertFalse(room.form.showing());
            assertEquals(ENDPOINT, page.selected.url());
            assertEquals(Set.of("verify.example.org"), page.selected.urlHosts());
            assertFalse(page.selected.enabled());
            assertArrayEquals(masked, room.screenshot());
            click(room, "mcp_toggle");
            click(room, "mcp_cancel");
            assertFalse(page.selected.enabled());
            click(room, "mcp_toggle");
            click(room, "mcp_confirm");
            await(room, page::busy);
            assertTrue(page.selected.enabled());
            assertTrue(page.selected.tools().isEmpty());
            click(room, "mcp_toggle");
            await(room, page::busy);
            assertFalse(page.selected.enabled());
            click(room, "mcp_edit");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText(new StudioMcpEditor(false, page.selected).template(room.language)
                    .replace(ENDPOINT, ENDPOINT + "/v2"));
            click(room, "form_confirm");
            await(room, page::busy);
            assertEquals(ENDPOINT + "/v2", page.selected.url());
            click(room, "mcp_back");
            click(room, "mcp_settings");
            await(room, page::busy);
            assertEquals(ENDPOINT + "/v2", page.selected.url());
            click(room, "mcp_remove");
            click(room, "mcp_confirm");
            await(room, page::busy);
            assertTrue(page.entries.isEmpty());
            click(room, "mcp_add_stdio");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            var local = new Entry("local", "", false, Set.of(), Set.of(),
                    home.resolve("tools/catalog.exe").toString(), List.of("--transport", "stdio", "two words"));
            room.chatText(new StudioMcpEditor(true, local).template(room.language));
            click(room, "form_confirm");
            await(room, page::busy);
            assertEquals(local, page.selected);
            click(room, "mcp_toggle");
            assertTrue(page.confirmation.subject().contains("two words"));
            click(room, "mcp_cancel");
            assertFalse(page.selected.enabled());
            assertTrue(room.language.texts().missing().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"zh-CN", "en"})
    void preservesLiteralStdioArgumentsAndResetsAccessOnDestinationChange(String language) {
        var texts = new StudioLanguage();
        assertTrue(texts.texts().setLanguage(language));
        var before = new Entry("local", "", true, Set.of("find"), Set.of("service.example.org"),
                "/opt/catalog", List.of("--transport", "stdio", "a value=1", "  literal  "));
        var editor = new StudioMcpEditor(true, before);
        String text = editor.template(texts);
        assertEquals(before, editor.parse(texts, text));
        var changed = editor.parse(texts, text.replace("/opt/catalog", "/opt/other"));
        assertFalse(changed.enabled());
        assertTrue(changed.tools().isEmpty());
        assertEquals(before.args(), changed.args());
        assertThrows(IllegalArgumentException.class, () -> editor.parse(texts, text.replace("local", "two words")));
        assertThrows(IllegalArgumentException.class, () -> editor.parse(texts, "bad template"));
    }

    private static final class Remote implements StudioMcpSettings.Remote {
        final CountDownLatch complete = new CountDownLatch(1);
        final AtomicReference<String> call = new AtomicReference<>();
        @Override public Status inspect(String name, Consumer<URI> login) throws IOException {
            if (login != null) {
                login.accept(LINK);
                try {
                    complete.await();
                } catch (InterruptedException stopped) {
                    throw new IOException(stopped);
                }
            }
            return new Status("connected", login == null ? "notLoggedIn" : "oAuth", List.of("find"));
        }
        @Override public String call(String name, String tool, String arguments) {
            call.set(name + "/" + tool + "/" + arguments);
            return "Synthetic result";
        }
    }

    private static void prepare(ResearchSession room, StudioMcpSettings page) throws Exception {
        var owner = room.advisor.selectedAccount().orElseThrow();
        var store = new CodexMcpServices(room.profile, owner);
        store.save(null, new Entry("catalog", ENDPOINT, true, Set.of(), Set.of()));
        page.open(room);
        await(room, page::busy);
    }

    @Test void opensOnlyTheChosenLinkAndWaitsForConfirmationBeforeToolUse(@TempDir Path home) throws Exception {
        var remote = new Remote();
        var opened = new AtomicReference<URI>();
        try (var room = open(home, "en"); var page = new StudioMcpSettings(remote, opened::set)) {
            prepare(room, page);
            page.press(room, "mcp_login");
            await(room, () -> page.origin().isEmpty());
            assertEquals("https://identity.example.org", page.origin());
            assertNull(opened.get());
            page.press(room, "mcp_open_browser");
            await(room, () -> page.browsing);
            assertEquals(LINK, opened.get());
            assertNull(page.status);
            remote.complete.countDown();
            await(room, page::busy);
            assertEquals("oAuth", page.status.authStatus());
            assertEquals("", page.origin());
            page.press(room, "mcp_allow_0");
            assertTrue(page.selected.tools().isEmpty());
            page.press(room, "mcp_confirm");
            await(room, page::busy);
            assertEquals(Set.of("find"), page.selected.tools());
            page.press(room, "mcp_trial_0");
            assertTrue(room.form.showing());
            click(room, "form_confirm");
            assertNull(remote.call.get());
            page.press(room, "mcp_confirm");
            await(room, page::busy);
            assertEquals("catalog/find/{}", remote.call.get());
            click(room, "form_cancel");
            page.press(room, "mcp_toggle");
            await(room, page::busy);
            assertFalse(page.selected.enabled());
            page.press(room, "mcp_allow_0");
            await(room, page::busy);
            assertTrue(page.selected.tools().isEmpty());
            assertFalse(page.selected.enabled());
            assertTrue(room.language.texts().missing().isEmpty());
        }
    }

    @Test void cancellingOrSwitchingAccountsRetiresAuthorizationLinks(@TempDir Path home) throws Exception {
        var opened = new AtomicReference<URI>();
        try (var room = open(home, "en"); var page = new StudioMcpSettings(new Remote(), opened::set)) {
            prepare(room, page);
            page.press(room, "mcp_login");
            await(room, () -> page.origin().isEmpty());
            page.press(room, "mcp_stop");
            await(room, page::busy);
            assertTrue(page.origin().isEmpty());
            assertEquals("stopped", page.notice);
            page.press(room, "mcp_login");
            await(room, () -> page.origin().isEmpty());
            room.advisor.logout(room.advisor.selectedAccount().orElseThrow());
            page.press(room, "mcp_open_browser");
            assertFalse(page.showing());
            assertNull(opened.get());
            assertEquals("", page.origin());
        }
    }

    @Test void confirmationCannotEnableAReplacementWithTheSameName(@TempDir Path home) throws Exception {
        try (var room = open(home, "en")) {
            var page = room.mcpSettings;
            prepare(room, page);
            page.press(room, "mcp_toggle");
            await(room, page::busy);
            page.press(room, "mcp_toggle");
            assertEquals(ENDPOINT, page.confirmation.subject());
            var store = new CodexMcpServices(room.profile, room.advisor.selectedAccount().orElseThrow());
            var replacement = new Entry("catalog", ENDPOINT + "/replacement", false, Set.of(), Set.of());
            store.save("catalog", replacement);
            page.press(room, "mcp_confirm");
            await(room, page::busy);
            assertEquals("saveFailed", page.notice);
            assertEquals(List.of(replacement), store.list());
        }
    }

    @Test void noAccountShowsTheLocalSetupHintWithoutCreatingAServer(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("player"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            click(room, "capabilities");
            click(room, "mcp_settings");
            assertTrue(room.mcpSettings.needsAccount);
            assertFalse(room.mcpSettings.busy());
            click(room, "mcp_back");
            assertFalse(room.mcpSettings.showing());
        }
    }
}
