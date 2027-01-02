package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Offline controller regression. Uses the desktop input route without a window or a real sign-in. */
final class AccountsUiTest {
    private static final String FIRST = "个人研究", SECOND = "实验室";

    @TempDir Path home;

    @Test
    void desktopButtonsAndDragReorderTheSameLocalAccounts() throws Exception {
        Path profile = home.resolve("profile");
        try (var session = new ResearchSession(home, profile, false)) {
            openAccounts(session);
            assertOrder(session, FIRST, SECOND);
            assertNull(control(session, "account_up_0"));
            assertNull(control(session, "account_down_1"));

            click(session, "account_down_0");
            awaitSave(session);
            assertOrder(session, SECOND, FIRST);
            click(session, "account_up_1");
            awaitSave(session);
            assertOrder(session, FIRST, SECOND);

            var target = point(session, "account_drag_1");
            press(session, point(session, "account_drag_0"));
            assertOrder(session, FIRST, SECOND);
            release(session, target);
            awaitSave(session);
            assertOrder(session, SECOND, FIRST);
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            assertOrder(reopened, SECOND, FIRST);
        }
    }

    @Test
    void releaseOutsideTheListOrInAnEmptyRowCancelsTheDrag() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            openAccounts(session);
            var first = point(session, "account_drag_0");
            var second = point(session, "account_drag_1");
            int x = second.get("x").intValue(), y = second.get("y").intValue();
            press(session, first);
            session.nativeRelease(1000, y);
            assertOrder(session, FIRST, SECOND);
            release(session, second);
            assertOrder(session, FIRST, SECOND);

            press(session, first);
            session.nativeRelease(x, y + (y - first.get("y").intValue()));
            assertOrder(session, FIRST, SECOND);

            press(session, first);
            assertTrue(session.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
            assertNotEquals("ACCOUNTS", session.state().path("screen").asText());
            release(session, second);
            assertOrder(session, FIRST, SECOND);
        }
    }

    @Test
    void automationCannotLogInEditDeleteOrDragByNameOrCoordinates() throws IOException {
        var profile = home.resolve("profile");
        try (var advisor = SyntheticAdvisor.open(home, profile, 0);
             var session = new ResearchSession(home, profile, false, advisor)) {
            openAccounts(session);
            for (String id : List.of("account_add", "account_rename_0", "account_down_0", "account_up_1",
                    "account_drag_0", "account_login_1", "account_delete_0")) {
                assertDesktopOnly(session, id);
            }
            release(session, point(session, "account_drag_1"));
            click(session, "account_add");
            for (String id : List.of("account_login_default", "account_login_copy", "account_login_cancel")) {
                assertDesktopOnly(session, id);
            }
            click(session, "account_login_cancel");
            click(session, "account_delete_0");
            assertDesktopOnly(session, "account_delete_confirm");
            assertDesktopOnly(session, "account_delete_cancel");
            click(session, "account_delete_cancel");
            assertOrder(session, FIRST, SECOND);
            String state = session.state().toString();
            assertFalse(state.contains(FIRST));
            assertFalse(state.contains(SECOND));
        }
    }

    @Test
    void deletingASignedOutRowKeepsItsNeighbourAfterRestart() throws Exception {
        var profile = home.resolve("profile");
        try (var session = new ResearchSession(home, profile, false)) {
            openAccounts(session);
            click(session, "account_delete_0");
            assertOrder(session, FIRST, SECOND);
            click(session, "account_delete_confirm");
            awaitSave(session);
            assertOrder(session, SECOND);
            assertNull(control(session, "account_delete_1"));
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            assertOrder(reopened, SECOND);
        }
    }

    private static void assertDesktopOnly(ResearchSession session, String id) {
        var position = point(session, id);
        assertTrue(control(session, id).path("nativeOnly").asBoolean(), id);
        assertThrows(IllegalArgumentException.class,
                () -> session.execute("press", JSON.createObjectNode().put("id", id)), id);
        assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", position), id);
        assertFalse(session.state().path("busy").asBoolean(), id);
    }

    private static void openAccounts(ResearchSession session) throws IOException {
        session.advisor.addAccount(FIRST);
        session.advisor.addAccount(SECOND);
        assertEquals("headless", session.state().path("runtime").asText());
        click(session, "settings");
        assertEquals("SETTINGS", session.state().path("screen").asText());
        click(session, "accounts");
        assertEquals("ACCOUNTS", session.state().path("screen").asText());
    }

    private static void awaitSave(ResearchSession session) throws InterruptedException {
        assertTrue(session.accounts.saving());
        assertFalse(session.state().path("busy").asBoolean());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            session.tick();
            if (!session.accounts.saving()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Account save timed out. " + session.message);
    }

    private static void assertOrder(ResearchSession session, String... expected) {
        assertFalse(session.accounts.saving(), () -> session.message);
        var profiles = session.advisor.profiles();
        assertEquals(List.of(expected), profiles.stream().map(Profile::alias).toList());
        assertTrue(profiles.stream().allMatch(p -> p.identity().isEmpty() && !p.selected()));
    }

    private static JsonNode control(ResearchSession session, String id) {
        for (JsonNode item : session.state().path("controls")) {
            if (id.equals(item.path("id").asText())) return item;
        }
        return null;
    }

    private static ObjectNode point(ResearchSession session, String id) {
        var item = control(session, id);
        assertNotNull(item, id);
        return JSON.createObjectNode().put("x", item.get("x").intValue()).put("y", item.get("y").intValue());
    }

    private static void click(ResearchSession session, String id) {
        var position = point(session, id);
        press(session, position);
        release(session, position);
    }

    private static void press(ResearchSession session, ObjectNode position) {
        assertTrue(session.input("ui_click", position).path("ok").asBoolean(), position::toString);
    }

    private static void release(ResearchSession session, ObjectNode position) {
        session.nativeRelease(position.get("x").intValue(), position.get("y").intValue());
    }
}
