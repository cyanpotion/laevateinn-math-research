package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** A minimized search keeps its own registration and settings even with no foreground task. */
final class StudioDrawSettingsTest {
    private ResearchSession room;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        advisor.login(advisor.addAccount("图论组"));
        advisor.login(advisor.addAccount("几何组"));
        advisor.addAccount("未登录");
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("synthetic", "Test", List.of("xhigh"))));
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void background() {
        room.drawWait = new StudioDrawWait(10, System.nanoTime());
        room.drawBackground = true;
        assertTrue(room.progress.isEmpty());
        assertTrue(room.drawing() && room.researchInProgress());
    }

    private void settings() {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "F4")).path("ok").asBoolean());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElse(null);
    }

    private void click(String id) {
        var position = control(id);
        assertNotNull(position, id);
        click(position);
    }

    private void click(JsonNode position) {
        var point = JSON.createObjectNode().put("x", position.path("x").asInt()).put("y", position.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
    }

    @Test void returningByShortcutCannotEditTheDrawFromEitherSchedulingPage() {
        settings();
        var protectedActions = List.of("collection", "copy_collection", "schedule", "models",
                "model", "effort", "step_models", "account_test");
        var oldLocations = protectedActions.stream().map(this::control).toList();
        oldLocations.forEach(position -> assertNotNull(position));
        background();
        settings();
        for (String id : protectedActions) assertNull(control(id), id);
        for (var position : oldLocations) click(position);
        assertFalse(room.picker.showing() || room.formOpen() || room.accounts.test != null);
        assertNull(control("rule_library"));
        for (String id : List.of("identity", "accounts", "network", "usage", "lean", "zenodo_settings")) {
            assertNotNull(control(id), id);
        }

        click("more");
        click("resources");
        assertNull(control("schedule"));
        for (String id : List.of("resource_refresh", "account_limits", "budget_history", "budget_settings")) {
            assertNotNull(control(id), id);
        }
        room.drawWait.requestCancel();
        settings();
        assertNull(control("schedule"), "The cancellation is still draining");
        room.drawWait = null;
        room.drawBackground = false;
        settings();
        for (String id : protectedActions) assertNotNull(control(id), id);
    }

    @Test void aLateDropAndDirectAccountActionsCannotChangeTheOwnerOrPriority() throws Exception {
        settings();
        click("accounts");
        var before = room.advisor.profiles();
        click("account_drag_0");
        background();
        room.accounts.release(room, StudioAccounts.LEFT + 32, StudioAccounts.TOP + StudioAccounts.STEP + 12);
        assertFalse(room.accounts.saving());
        assertTrue(room.message.contains("抽卡"));
        settings();
        click("accounts");
        for (String id : List.of("account_drag_0", "account_down_0", "account_up_1", "account_login_2",
                "account_logout_0", "account_delete_0", "models")) {
            assertNull(control(id), id);
            room.message = "";
            room.accounts.press(room, id);
            assertTrue(room.message.contains("抽卡"), id);
            assertFalse(room.accounts.login.active() || room.accounts.alias.active()
                    || room.accounts.saving() || room.accounts.refreshingModels(), id);
        }
        assertFalse(room.accounts.pointerMove(120, 360));
        assertEquals(before, room.advisor.profiles());
        assertNull(control("account_usage"));
        for (String id : List.of("account_limits", "account_add", "account_rename_0",
                "account_toggle_1", "account_logout_1")) assertNotNull(control(id), id);
        room.message = "";
        click("account_add");
        assertTrue(room.message.contains("抽卡"));
        assertFalse(room.accounts.login.active() || room.accounts.alias.active() || room.accounts.saving());
        assertNull(control("account_delete_confirm"));
        assertEquals(before, room.advisor.profiles());
        assertTrue(room.accounts.saveAlias(room, before.getFirst().id(), "图论"));
        assertEquals(before.getFirst().id(), room.advisor.selectedAccount().orElseThrow());
    }
}
