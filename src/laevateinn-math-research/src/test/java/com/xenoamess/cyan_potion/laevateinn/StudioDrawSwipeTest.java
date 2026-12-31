package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawPool.ALGEBRA;
import static com.xenoamess.cyan_potion.laevateinn.StudioDrawPool.MIXED;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Native mouse events on the real studio controls, with an empty local profile. */
final class StudioDrawSwipeTest {
    @TempDir Path home;
    private ResearchSession room;

    private void open(int port) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, port);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        if (port != 0) {
            advisor.login(advisor.addAccount("合成切池测试"));
            assertTrue(advisor.followPriority());
            assertTrue(advisor.planEnabled());
        }
        button("pool", 0);
        button("deck_draw", 0);
        assertEquals(MIXED, room.drawPool);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void down(int x, int y) {
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
    }

    private void button(String id, int dx) {
        var control = room.state().required("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        int x = control.required("x").asInt(), y = control.required("y").asInt();
        down(x, y);
        room.nativeRelease(x + dx, y);
    }

    @Test void missingAccountGoesStraightToAccountManagementAndBackToTheSameBanner() throws Exception {
        open(0);
        button("draw_pool_next", 0);
        for (var id : java.util.List.of("draw_1", "draw_10", "draw_30", "draw_100", "draw_custom")) {
            button(id, 0);
            assertEquals(ResearchSession.Screen.ACCOUNTS, room.screen, id);
            assertTrue(room.state().path("controls").valueStream()
                    .anyMatch(item -> item.path("id").asText().equals("account_add")));
            assertFalse(room.drawing() || room.formOpen() || room.approval.showing());
            button("pool", 0);
            assertTrue(room.drawPoolOpen());
            assertEquals(ALGEBRA, room.drawPool);
            assertTrue(room.notebook.topics().inventory().batches().isEmpty());
        }
        button("settings", 0);
        button("accounts", 0);
        button("pool", 0);
        assertTrue(room.deckOpen());
    }

    @Test void eachHorizontalDragChangesThePoolOnceOnRelease() throws Exception {
        open(0);
        down(600, 350);
        room.hover(480, 358);
        room.hover(390, 360);
        assertEquals(MIXED, room.drawPool);
        long before = room.revision();
        room.nativeRelease(390, 360);
        assertEquals(ALGEBRA, room.drawPool);
        assertTrue(room.revision() > before);
        assertEquals(ALGEBRA.name(), room.state().required("drawPool").asText());
        room.nativeRelease(390, 360);
        assertEquals(ALGEBRA, room.drawPool);
        down(390, 360);
        room.nativeRelease(600, 350);
        assertEquals(MIXED, room.drawPool);
        assertFalse(room.state().required("drawing").asBoolean());
    }

    @Test void distanceSlopeAndPressRegionAreCheckedInLogicalCoordinates() throws Exception {
        open(0);
        down(600, 350);
        room.nativeRelease(521, 350);
        assertEquals(MIXED, room.drawPool);
        down(600, 350);
        room.nativeRelease(520, 391);
        assertEquals(MIXED, room.drawPool);
        down(35, 350);
        room.nativeRelease(235, 350);
        assertEquals(MIXED, room.drawPool);
        down(600, 350);
        room.nativeRelease(520, 390);
        assertEquals(ALGEBRA, room.drawPool);
    }

    @Test void focusLossOrLeavingAndReopeningThePageCancelsTheOriginalPress() throws Exception {
        open(0);
        down(600, 350);
        room.cancelChatDrag();
        room.nativeRelease(390, 360);
        assertEquals(MIXED, room.drawPool);
        down(600, 350);
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertTrue(room.state().required("deckOpen").asBoolean());
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", "deck_draw")).path("ok").asBoolean());
        room.nativeRelease(390, 360);
        assertEquals(MIXED, room.drawPool);
        down(600, 350);
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "RIGHT")).path("ok").asBoolean());
        room.nativeRelease(390, 360);
        assertEquals(ALGEBRA, room.drawPool);
    }

    @Test void buttonPressesAndAutomationClicksCannotAlsoStartDrags() throws Exception {
        open(0);
        button("draw_pool_next", -150);
        assertEquals(ALGEBRA, room.drawPool);
        button("draw_pool_prev", 150);
        assertEquals(MIXED, room.drawPool);
        button("draw_pool_back", 0);
        button("deck_draw", -150);
        assertEquals(MIXED, room.drawPool);
        assertTrue(room.execute("ui_click", JSON.createObjectNode().put("x", 600).put("y", 350))
                .path("ok").asBoolean());
        room.nativeRelease(390, 360);
        assertEquals(MIXED, room.drawPool);
    }

    @Test void ninePoolsWrapInBothDirections() throws Exception {
        open(0);
        var pools = StudioDrawPool.values();
        assertEquals(9, pools.length);
        for (int direction : new int[]{1, -1}) {
            for (int i = 1; i <= pools.length; i++) {
                down(600, 350);
                room.nativeRelease(600 - direction * 160, 350);
                assertEquals(pools[Math.floorMod(i * direction, pools.length)], room.drawPool);
            }
            assertEquals(MIXED, room.drawPool);
        }
    }

    @Test void changingCharacterAndEnteringTheSingleDrawEditorStayLocal() throws Exception {
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.close();
        });
        server.start();
        try {
            open(server.getAddress().getPort());
            down(600, 350);
            room.nativeRelease(390, 360);
            assertEquals(ALGEBRA, room.drawPool);
            var state = room.state();
            assertEquals(StudioDrawBanner.members(ALGEBRA).size(), state.required("drawSubjects").size());
            assertFalse(state.required("controls").valueStream().anyMatch(button ->
                    java.util.Set.of("draw_pool_character", "weights").contains(button.path("id").asText())));
            button("draw_1", -150);
            assertTrue(room.formOpen());
            assertFalse(room.approval.showing());
            assertFalse(room.drawing());
            assertEquals(ALGEBRA, room.drawPool);
            assertTrue(room.notebook.topics().inventory().batches().isEmpty());
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }
}
