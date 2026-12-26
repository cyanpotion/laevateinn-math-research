package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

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
                    new Shortcut("account_rename_0", "LEFT"), new Shortcut("account_next", "RIGHT"))) {
                var button = control(session.state(), shortcut.control());
                session.hover(button.get("x").intValue(), button.get("y").intValue());
                for (boolean local : List.of(false, true)) {
                    var args = key(shortcut.key());
                    var result = local ? session.input("ui_key", args) : session.execute("ui_key", args);
                    assertTrue(result.path("ok").asBoolean(), shortcut::toString);
                    var state = session.state();
                    assertEquals("ACCOUNTS", state.path("screen").asText());
                    assertFalse(state.path("busy").asBoolean());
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
                    key("SPACE").put("id", "account_login_0"), key("account_select_0"))) {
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
                }
            }
            assertTrue(session.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void delayedReleaseAfterKeyboardNavigationCannotReorderOrActivateAnotherAccount() throws IOException {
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
                var args = key(route.key());
                if (route.local()) session.input("ui_key", args);
                else session.execute("ui_key", args);
                assertEquals(route.screen(), session.state().path("screen").asText());
                accounts(session);
                // The OS may deliver the previous pointer-up only after the player reopens this view.
                session.nativeRelease(target.get("x").intValue(), target.get("y").intValue());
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
            for (String action : List.of("account_select_0", "account_resume_1", "chat")) {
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

    private static void accounts(ResearchSession session) {
        session.execute("press", id("more"));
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
