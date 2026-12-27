package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise desktop clicks and MCP navigation against a disposable profile. Never start a network probe. */
class StudioNetworkTest {
    private static final String HOST = "192.0.2.47";
    private static final String ADDRESS = HOST + ":58123";
    private static final String EXAMPLE = "127.0.0.1:10808";
    @TempDir Path root;

    private ResearchSession room() throws IOException {
        return new ResearchSession(root.resolve("研究室"), root.resolve("测试档案"), true);
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void open(ResearchSession room) {
        press(room, "settings");
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        press(room, "network");
        assertEquals(ResearchSession.Screen.NETWORK, room.screen);
        assertEquals("NETWORK", room.state().path("screen").asText());
        assertPrivateAndIdle(room);
    }

    private static void back(ResearchSession room) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        assertPrivateAndIdle(room);
    }

    private static void assertPrivateAndIdle(ResearchSession room) {
        var state = room.state();
        assertFalse(state.toString().contains(HOST));
        assertFalse(state.toString().contains("private-marker"));
        assertFalse(state.path("busy").asBoolean());
        assertTrue(room.progress.isEmpty());
    }

    private static ObjectNode localControl(ResearchSession room, String id) {
        var matches = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).toList();
        assertEquals(1, matches.size(), id);
        var button = matches.getFirst();
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void clickSetting(ResearchSession room, String id) {
        assertNotEquals("network_test", id);
        assertTrue(room.input("ui_click", localControl(room, id)).path("ok").asBoolean(), id);
        assertPrivateAndIdle(room);
    }

    private static void enterAddress(ResearchSession room) {
        room.editor = (title, text, accept) -> {
            assertEquals(EXAMPLE, text);
            accept.accept(ADDRESS);
        };
        clickSetting(room, "network_manual");
        assertEquals(ADDRESS, room.network.setting());
    }

    @Test void desktopChoicesPersistAcrossRestartsAndEscapeReturnsToSettings() throws IOException {
        try (var room = room()) {
            open(room);
            assertEquals("系统", room.network.setting());
            enterAddress(room);
            back(room);
        }
        try (var room = room()) {
            open(room);
            assertEquals(ADDRESS, room.network.setting());
            clickSetting(room, "network_direct");
            assertEquals("直连", room.network.setting());
        }
        try (var room = room()) {
            open(room);
            assertEquals("直连", room.network.setting());
            clickSetting(room, "network_system");
            assertEquals("系统", room.network.setting());
        }
        try (var room = room()) {
            open(room);
            assertEquals("系统", room.network.setting());
        }
    }

    @Test void invalidTextCancellationAndDelayedSubmissionCannotOverwriteAValidAddress() throws IOException {
        try (var room = room()) {
            open(room);
            enterAddress(room);
            for (String invalid : List.of("", "直连", " 系统 ", "192.0.2.8", "192.0.2.8:0", "192.0.2.8:65536",
                    "192.0.2.8:invalid", "https://192.0.2.8:8080", "user:private-marker@192.0.2.8:8080",
                    "192.0.2.8:8080\nprivate-marker")) {
                room.editor = (title, text, accept) -> {
                    assertEquals(ADDRESS, text);
                    accept.accept(invalid);
                };
                clickSetting(room, "network_manual");
                assertEquals(ADDRESS, room.network.setting());
                assertFalse(room.message.contains("private-marker"));
            }
            var delayed = new AtomicReference<Consumer<String>>();
            room.editor = (title, text, accept) -> delayed.set(accept);
            clickSetting(room, "network_manual");
            assertNotNull(delayed.get());
            assertEquals(ADDRESS, room.network.setting());
            back(room);
            delayed.get().accept("192.0.2.8:3128");
            assertEquals(ADDRESS, room.network.setting());
        }
        try (var room = room()) {
            open(room);
            assertEquals(ADDRESS, room.network.setting());
        }
    }

    @Test void aPendingManualEditCannotUndoANewerDesktopChoice() throws IOException {
        try (var room = room()) {
            open(room);
            room.editor = (title, text, accept) -> accept.accept("http://" + ADDRESS);
            clickSetting(room, "network_manual");
            assertEquals(ADDRESS, room.network.setting());
            var delayed = new AtomicReference<Consumer<String>>();
            room.editor = (title, text, accept) -> delayed.set(accept);
            clickSetting(room, "network_manual");
            clickSetting(room, "network_direct");
            delayed.get().accept("192.0.2.8:3128");
            assertEquals("直连", room.network.setting());
        }
    }

    @Test void conflictingSaveReportsTheActualModeWithoutRevealingTheOtherWindowsAddress() throws IOException {
        try (var room = room()) {
            open(room);
            String old = "授权服务和公钥可达，尚未验证账号。";
            room.connections.checked(room, old);
            assertEquals(old, room.connections.checkStatus(room));
            var other = new NetworkProxy(room.profile);
            other.save(ADDRESS);
            clickSetting(room, "network_direct");
            assertEquals(ADDRESS, room.network.setting());
            assertEquals("尚未测试当前连接。", room.connections.checkStatus(room));
            assertTrue(room.message.contains("未保存") && room.message.contains("手动 HTTP 代理"), room.message);
            assertFalse(room.message.contains(HOST));

            room.connections.checked(room, old);
            other.save("192.0.2.18:80");
            clickSetting(room, "network_direct");
            assertEquals("192.0.2.18:80", room.network.setting());
            assertFalse(room.message.contains("192.0.2.18"));
            assertEquals("尚未测试当前连接。", room.connections.checkStatus(room));

            room.connections.checked(room, old);
            clickSetting(room, "network_direct");
            assertEquals("直连", room.network.setting());
            assertEquals("尚未测试当前连接。", room.connections.checkStatus(room));
            assertTrue(room.message.contains("已保存") && room.message.contains("直接连接"), room.message);
        }
    }

    @Test void mcpCanVisitButCannotWriteOpenDialogsOrRunConnectivityChecks() throws IOException {
        try (var room = room()) {
            open(room);
            enterAddress(room);
            room.editor = (title, text, accept) -> fail("MCP reached the desktop editor");
            for (String id : List.of("network_system", "network_direct", "network_manual", "network_test")) {
                // Check the native-only gate before attempting either remote action.
                var point = localControl(room, id);
                assertThrows(IllegalArgumentException.class, () -> press(room, id), id);
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point), id);
                assertEquals(ResearchSession.Screen.NETWORK, room.screen);
                assertEquals(ADDRESS, room.network.setting());
                assertPrivateAndIdle(room);
            }
            back(room);
        }
    }
}
