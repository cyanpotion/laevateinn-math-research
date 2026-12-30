package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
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

    @Test void roomExitRunsTheDesktopGuardAndTheMenuKeepsTwoColumns() throws Exception {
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
            assertNull(canvas.find("daily"));
            var first = canvas.find("identity");
            assertTrue(first.nativeOnly());
            for (String id : List.of("career", "story", "exit_game")) {
                var other = canvas.find(id);
                assertEquals(first.w(), other.w());
                assertEquals(first.h(), other.h());
            }
            var resume = canvas.find("last_page");
            assertEquals(first.x(), resume.x());
            assertEquals(canvas.find("career").x() + first.w(), resume.x() + resume.w());
        }
    }

    private static void header(StudioCanvas canvas, ResearchSession room, boolean desk) {
        canvas.paint(room);
        var ids = List.of("room", "pool", "library", "settings", "desk", "more");
        int[] xs = {36, 190, 344, 498, 652, 1256};
        assertEquals("", canvas.hit(1170, 51), "The old usage shortcut must not launch a browser");
        assertNull(canvas.find("account_usage"));
        assertEquals(room.screen == ResearchSession.Screen.SETTINGS, canvas.find("usage") != null);
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            if (!desk && id.equals("desk")) {
                assertNull(canvas.find(id));
                continue;
            }
            assertEquals(1, canvas.controls.stream().filter(c -> id.equals(c.id())).count(), id);
            assertEquals(new StudioCanvas.Control(id, xs[i], 28, 144, 46, false), canvas.find(id));
            assertEquals(id, canvas.hit(xs[i] + 72, 51));
            int red = canvas.frame.getRGB(xs[i] + 9, 51) >> 16 & 255;
            assertEquals(id.equalsIgnoreCase(room.screen.name()), red > 200, id);
        }
    }

    @Test void sameNavigationWorksFromTheRoomAndInteriorBeforeAndAfterOpeningAPaper() throws Exception {
        var profile = home.resolve("profile");
        var pdf = home.resolve("sample.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        new Notebook(home, profile).importPdf(pdf);
        try (var room = new ResearchSession(home, profile, false)) {
            var canvas = new StudioCanvas();
            header(canvas, room, false);
            for (String id : List.of("pool", "library", "settings", "accounts", "more", "guide", "more",
                    "room", "career", "room", "library")) {
                room.execute("ui_click", button(room, id));
                assertEquals(id, room.screen.name().toLowerCase(Locale.ROOT));
                header(canvas, room, false);
                if (id.equals("settings")) {
                    assertTrue(canvas.find("usage").nativeOnly());
                    assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", button(room, "usage")));
                }
            }
            click(room, "book_0");
            assertEquals(ResearchSession.Screen.DESK, room.screen);
            header(canvas, room, true);
            click(room, "room");
            room.reply = "回信";
            header(canvas, room, true);
            assertNotNull(canvas.find("reply"));
            click(room, "desk");
            assertEquals(ResearchSession.Screen.DESK, room.screen);
            room.readerWindowWidth(960);
            click(room, "reader");
            canvas.compactReader = true;
            header(canvas, room, true);
            click(room, "chat");
            assertTrue(room.chatOpen());
            canvas.paint(room);
            assertNull(canvas.find("room"));
            assertNull(canvas.find("usage"));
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
