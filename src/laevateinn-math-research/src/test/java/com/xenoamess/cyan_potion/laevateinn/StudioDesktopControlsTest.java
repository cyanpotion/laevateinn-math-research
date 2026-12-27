package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDesktopControlsTest {
    @TempDir Path home;

    private static ObjectNode button(ResearchSession room, String name) {
        var node = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(name)).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", node.path("x").asInt()).put("y", node.path("y").asInt());
    }

    private static void click(ResearchSession room, String name) {
        assertTrue(room.input("ui_click", button(room, name)).path("ok").asBoolean(), name);
    }

    @Test void roomExitRunsTheDesktopGuardAndTheHeaderUsesOneButtonSize() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var exits = new AtomicInteger();
            room.nativeExit(exits::incrementAndGet);
            var point = button(room, "exit_game");
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            assertEquals(0, exits.get());
            click(room, "exit_game");
            assertEquals(1, exits.get());
            assertFalse(room.quitting(), "A deferred or declined native exit must keep the room open");
            var canvas = new StudioCanvas();
            canvas.paint(room);
            var first = canvas.find("pool");
            for (String id : new String[]{"library", "daily", "last_page", "story", "exit_game"}) {
                var other = canvas.find(id);
                assertEquals(first.w(), other.w());
                assertEquals(first.h(), other.h());
            }
            click(room, "settings");
            canvas.paint(room);
            var anchor = canvas.find("more");
            for (String id : new String[]{"room", "pool", "library", "settings", "usage"}) {
                var other = canvas.find(id);
                assertEquals(anchor.w(), other.w());
                assertEquals(anchor.h(), other.h());
                assertEquals(anchor.y(), other.y());
            }
            assertEquals(14, anchor.x() - canvas.find("usage").x() - anchor.w());
        }
    }

    @Test void browserChoiceRequiresAnotherLocalClickAndCannotFollowAReorderedRow() throws Exception {
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 1))) {
            var owner = room.advisor.addAccount("Alpha");
            room.advisor.addAccount("Beta");
            click(room, "settings");
            click(room, "accounts");
            click(room, "account_login_0");
            assertTrue(room.accounts.login.active());
            assertTrue(room.progress.isEmpty());
            for (String name : new String[]{"account_login_copy", "account_login_default", "account_login_cancel"}) {
                var point = button(room, name);
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
                assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", name)));
            }
            click(room, "account_login_cancel");
            assertFalse(room.accounts.login.active());
            click(room, "account_login_0");
            room.advisor.moveAccount(owner, 1);
            click(room, "account_login_copy");
            assertTrue(room.progress.isEmpty());
            assertFalse(room.accounts.login.active());
            assertTrue(room.advisor.profiles().stream().allMatch(p -> p.identity().isEmpty()));
            click(room, "account_login_1");
            assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
            assertFalse(room.accounts.login.active());
            assertTrue(room.progress.isEmpty());
        }
    }
}
