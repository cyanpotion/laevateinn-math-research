package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Offline keyboard and pointer dispatch. No OS clipboard, editor, browser or live subscription. */
final class DesktopPrivacyTest {
    @TempDir Path home;

    @Test void accountShortcutsDoNotActivateTheHoveredControl() throws IOException {
        try (var session = open()) {
            for (int i = 0; i < 5; i++) session.advisor.addAccount("Lab " + i);
            accounts(session);
            var before = session.advisor.profiles();
            record Shortcut(String control, String key) { }
            for (var shortcut : List.of(new Shortcut("account_add", "CTRL+V"),
                    new Shortcut("account_down_0", "ENTER"), new Shortcut("account_up_1", "SPACE"),
                    new Shortcut("account_drag_1", "UP"), new Shortcut("account_down_1", "DOWN"),
                    new Shortcut("account_rename_0", "LEFT"), new Shortcut("account_delete_0", "ENTER"),
                    new Shortcut("account_next", "RIGHT"))) {
                var button = control(session.state(), shortcut.control());
                session.hover(button.get("x").intValue(), button.get("y").intValue());
                for (boolean local : List.of(false, true)) {
                    var args = key(shortcut.key());
                    var result = local ? session.input("ui_key", args) : session.execute("ui_key", args);
                    assertTrue(result.path("ok").asBoolean(), shortcut::toString);
                    var state = session.state();
                    assertEquals("ACCOUNTS", state.path("screen").asText());
                    assertFalse(state.path("busy").asBoolean());
                    assertFalse(session.accounts.saving(), shortcut::toString);
                    assertTrue(control(state, "account_next").path("nativeOnly").asBoolean());
                    assertEquals(before, session.advisor.profiles(), shortcut::toString);
                    assertTrue(session.advisor.selectedAccount().isEmpty());
                }
            }
        }
    }

    @Test void automationCannotClaimDesktopPrivilegesOrPasteIntoAnEditor() throws IOException {
        try (var session = open()) {
            session.advisor.addAccount("Private lab");
            accounts(session);
            for (var args : List.of(key("ENTER").put("local", true), key("CTRL+V").put("nativeOnly", false),
                    key("SPACE").put("id", "account_login_0"), key("account_toggle_0"))) {
                assertThrows(IllegalArgumentException.class, () -> session.execute("ui_key", args));
                assertFalse(session.input("ui_key", args).path("ok").asBoolean());
            }
            assertFalse(session.input("press", id("account_add")).path("ok").asBoolean());
            session.execute("ui_key", key("TAB"));
            for (String editor : List.of("add", "edit")) {
                var state = session.state();
                assertTrue(control(state, editor).path("nativeOnly").asBoolean());
                assertThrows(IllegalArgumentException.class, () -> session.execute("ui_key", key("CTRL+V")));
                var after = session.state();
                for (String field : List.of("screen", "cards", "papers", "edition", "busy")) {
                    assertEquals(state.get(field), after.get(field), field);
                }
                if (editor.equals("add")) {
                    session.execute("add_topic", JSON.createObjectNode().put("title", "Local question")
                            .put("question", "Which finite paths have a perfect matching?"));
                    session.execute("ui_key", key("ENTER"));
                    assertTrue(control(session.state(), "desk_input").path("nativeOnly").asBoolean());
                    assertThrows(IllegalArgumentException.class, () -> session.execute("press", id("desk_input")));
                    session.execute("press", id("paper_tools"));
                    session.execute("press", id("manuscript"));
                }
            }
            assertTrue(session.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void screenshotsHideAccountAliasesAndUsageButAllowEmptySetupPages() throws Exception {
        var profile = home.resolve("profile");
        try (var advisor = SyntheticAdvisor.open(home, profile, 0);
             var session = new ResearchSession(home, profile, false, advisor)) {
            var frame = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
            frame.setRGB(0, 0, 0xff12ab34);
            session.nativeCapture(() -> frame);
            for (String page : List.of("settings", "accounts")) {
                session.execute("press", id(page));
                var screenshot = ImageIO.read(new ByteArrayInputStream(session.screenshot()));
                assertEquals(frame.getRGB(0, 0), screenshot.getRGB(0, 0), page);
            }

            session.nativeCapture(() -> fail("Private account screens must bypass native capture"));
            assertTrue(session.input("ui_click", point(control(session.state(), "account_add"))).path("ok").asBoolean());
            assertTrue(session.accounts.login.active());
            assertTrue(advisor.profiles().isEmpty());
            var mask = session.screenshot();
            assertNotNull(ImageIO.read(new ByteArrayInputStream(mask)));
            assertTrue(session.input("ui_key", key("ESCAPE")).path("ok").asBoolean());
            assertFalse(session.accounts.login.active());
            assertTrue(advisor.profiles().isEmpty());

            var owner = advisor.addAccount("Private lab");
            accounts(session);
            assertArrayEquals(mask, session.screenshot());
            advisor.login(owner);
            session.execute("press", id("settings"));
            assertArrayEquals(mask, session.screenshot());
            session.execute("press", id("accounts"));
            assertArrayEquals(mask, session.screenshot());
            var delete = control(session.state(), "account_delete_0");
            assertTrue(session.input("ui_click", point(delete)).path("ok").asBoolean());
            var confirmation = session.state();
            for (String sensitive : List.of("Private lab", "same@example.test", owner.toString())) {
                assertFalse(confirmation.toString().contains(sensitive));
            }
            assertArrayEquals(mask, session.screenshot());
            var cancel = control(confirmation, "account_delete_cancel");
            assertTrue(session.input("ui_click", point(cancel)).path("ok").asBoolean());
            assertEquals(owner, advisor.profiles().getFirst().id());
            assertTrue(advisor.profiles().getFirst().identity().isPresent());
            var usage = control(session.state(), "account_limits");
            assertTrue(usage.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", point(usage)));
            assertTrue(session.input("ui_click", point(usage)).path("ok").asBoolean());
            assertEquals("REPORT", session.state().path("screen").asText());
            assertTrue(session.report.contains("Private lab"));
            assertFalse(session.state().toString().contains("Private lab"));
            assertArrayEquals(mask, session.screenshot());
        }
    }

    @Test void onlyDesktopClicksMayDisableOrReenableAnAccount() throws Exception {
        var profile = home.resolve("profile");
        try (var advisor = SyntheticAdvisor.open(home, profile, 0);
             var session = new ResearchSession(home, profile, false, advisor)) {
            var owner = advisor.addAccount("Private lab");
            advisor.login(owner);
            accounts(session);
            for (boolean enabled : List.of(true, false)) {
                var before = advisor.profiles();
                assertEquals(enabled, before.getFirst().enabled());
                var state = session.state();
                assertFalse(state.toString().contains("Private lab"));
                assertFalse(state.toString().contains(owner.toString()));
                assertFalse(state.path("controls").valueStream()
                        .anyMatch(row -> row.path("id").asText().startsWith("account_select_")));
                var toggle = control(state, "account_toggle_0");
                assertTrue(toggle.path("nativeOnly").asBoolean());
                var at = point(toggle);
                session.hover(at.get("x").intValue(), at.get("y").intValue());
                assertThrows(IllegalArgumentException.class, () -> session.execute("press", id("account_toggle_0")));
                assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", at));
                assertThrows(IllegalArgumentException.class,
                        () -> session.execute("ui_click", at.deepCopy().put("local", true)));
                session.execute("ui_key", key("ENTER"));
                session.execute("ui_key", key("SPACE"));
                assertFalse(session.accounts.saving());
                assertEquals(before, advisor.profiles());
                assertTrue(session.input("ui_click", at).path("ok").asBoolean());
                assertTrue(session.accounts.saving());
                awaitAccountSave(session);
                var after = advisor.profiles().getFirst();
                assertNotEquals(enabled, after.enabled());
                assertSame(before.getFirst().identity().orElseThrow(), after.identity().orElseThrow());
            }
        }
    }

    @Test void delayedReleaseAfterKeyboardNavigationCannotReorderOrActivateAnotherAccount() throws Exception {
        try (var session = open()) {
            session.advisor.addAccount("Original");
            session.advisor.addAccount("Other");
            var before = session.advisor.profiles();
            accounts(session);
            record Route(String key, String screen, boolean local) { }
            for (var route : List.of(new Route("TAB", "POOL", true), new Route("ALT+3", "LIBRARY", false),
                    new Route("ALT+4", "SETTINGS", true), new Route("ESCAPE", "ROOM", false))) {
                var state = session.state();
                var handle = point(control(state, "account_drag_0"));
                var target = control(state, "account_login_1");
                assertTrue(session.input("ui_click", handle).path("ok").asBoolean());
                session.hover(target.get("x").intValue(), target.get("y").intValue());
                assertEquals(before, session.advisor.profiles());
                var args = key(route.key());
                if (route.local()) session.input("ui_key", args);
                else session.execute("ui_key", args);
                assertEquals(route.screen(), session.state().path("screen").asText());
                accounts(session);
                // The OS may deliver the previous pointer-up only after the player reopens this view.
                session.nativeRelease(target.get("x").intValue(), target.get("y").intValue());
                assertFalse(session.accounts.saving(), route::toString);
                awaitAccountSave(session);
                assertEquals(before, session.advisor.profiles(), route::toString);
                assertTrue(session.advisor.selectedAccount().isEmpty());
                assertFalse(session.state().path("busy").asBoolean());
            }
        }
    }

    @Test void staleOwnerCannotFollowPriorityOrSurviveLogoutAndRestart() throws Exception {
        var roster = SyntheticAccounts.open(home.resolve("profile"));
        var owner = roster.add("First private alias");
        var other = roster.add("Second private alias");
        roster.login(owner);
        roster.login(other);
        roster.select(owner);
        var original = roster.accessToken(owner);
        roster.move(other, 0);
        assertEquals(original, roster.accessToken(owner));
        assertThrows(IOException.class, () -> roster.accessToken(other));
        roster.markUsageLimited(owner);
        for (var id : List.of(owner, other)) assertThrows(IOException.class, () -> roster.accessToken(id));
        roster.select(other);
        assertNotEquals(original, roster.accessToken(other));
        assertThrows(IOException.class, () -> roster.accessToken(owner));
        roster.logout(other);
        roster.login(other);
        assertThrows(IOException.class, () -> roster.accessToken(other));

        try (var session = open()) {
            accounts(session);
            var rows = session.advisor.profiles();
            assertEquals(List.of(other, owner), rows.stream().map(Profile::id).toList());
            assertTrue(rows.getLast().usageLimited());
            assertTrue(rows.stream().allMatch(row -> row.lastVerifiedAt().isPresent()
                    && row.identity().isEmpty() && !row.selected()));
            var state = session.state();
            for (var row : rows) {
                assertFalse(state.toString().contains(row.id().toString()));
                assertFalse(state.toString().contains(row.alias()));
            }
            for (String action : List.of("account_select_0", "account_toggle_0", "account_resume_1", "chat")) {
                assertThrows(IllegalArgumentException.class, () -> session.execute("press", id(action)), action);
            }
            // Even a genuine local chat click must return to setup instead of using a previous binding.
            assertTrue(session.input("ui_click", point(control(state, "chat"))).path("ok").asBoolean());
            var after = session.state();
            assertEquals("SETTINGS", after.path("screen").asText());
            assertFalse(after.path("busy").asBoolean());
            assertTrue(session.advisor.selectedAccount().isEmpty());
        }
    }

    private ResearchSession open() throws IOException {
        return new ResearchSession(home, home.resolve("profile"), false);
    }

    private static void awaitAccountSave(ResearchSession session) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            session.tick();
            if (!session.accounts.saving()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        fail("Account save did not finish");
    }

    private static void accounts(ResearchSession session) {
        session.execute("press", id("settings"));
        session.execute("press", id("accounts"));
        assertEquals("ACCOUNTS", session.state().path("screen").asText());
    }

    private static JsonNode control(JsonNode state, String name) {
        for (var control : state.path("controls")) if (name.equals(control.path("id").asText())) return control;
        return fail("Missing control " + name);
    }

    private static ObjectNode key(String key) { return JSON.createObjectNode().put("key", key); }
    private static ObjectNode id(String id) { return JSON.createObjectNode().put("id", id); }

    private static ObjectNode point(JsonNode control) {
        return JSON.createObjectNode().put("x", control.get("x").intValue()).put("y", control.get("y").intValue());
    }
}
