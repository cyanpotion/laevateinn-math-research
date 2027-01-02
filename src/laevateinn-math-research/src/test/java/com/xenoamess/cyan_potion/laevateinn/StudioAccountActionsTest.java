package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioAccountActionsTest {
    @TempDir Path root;
    private final StudioAccountActions actions = new StudioAccountActions();

    @Test void anotherWindowTakingTheLoginInvalidatesPendingActionsEvenIfTheAliasDidNotChange() {
        var id = UUID.randomUUID();
        var empty = new Profile(id, "甲", Optional.empty(), Optional.empty(), false, false);
        var occupied = new Profile(id, "甲", Optional.empty(), Optional.empty(), false, false,
                Optional.empty(), Optional.empty(), true, true);
        assertFalse(StudioAccountActions.matches(List.of(occupied), 0, 0, empty));
        assertFalse(StudioAccountActions.sameRows(List.of(empty), List.of(occupied)));
        assertTrue(StudioAccountActions.matches(List.of(occupied), 0, 0, occupied));
    }

    private ResearchSession open() throws IOException {
        return new ResearchSession(root, root.resolve("profile"), false);
    }

    private static List<String> aliases(ResearchSession s) {
        return s.advisor.profiles().stream().map(Profile::alias).toList();
    }

    @Test void localAliasOnlyChangesTheChosenRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 1; i <= 5; i++) s.advisor.addAccount("研究组 " + i);
            actions.press(s, "account_next");
            assertEquals(1, actions.page());
            var id = s.advisor.profiles().getFirst().id();
            actions.saveAlias(s, id, "研究组 2");
            assertEquals("研究组 1", aliases(s).getFirst());
            actions.saveAlias(s, id, "  自用  ");
            assertEquals("自用", aliases(s).getFirst());
            assertTrue(s.advisor.profiles().stream().allMatch(row -> row.identity().isEmpty()));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void movingAcrossPagesPreservesTheRegistrationAndOrderOnDisk() throws Exception {
        try (var s = open()) {
            for (int i = 0; i < 6; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_down_3");
            await(s, () -> !actions.saving());
            assertEquals(1, actions.page());
            assertEquals("A3", aliases(s).get(4));
            actions.press(s, "account_up_4");
            await(s, () -> !actions.saving());
            assertEquals(0, actions.page());
            assertEquals("A3", aliases(s).get(3));
            actions.press(s, "account_next");
            actions.press(s, "account_next");
            assertEquals(1, actions.page());
            assertThrows(IllegalArgumentException.class, () -> actions.press(s, "account_down_0"));
            actions.press(s, "account_drag_5");
            actions.release(s, 160, 250);
            actions.release(s, 160, 330);
            await(s, () -> !actions.saving());
            actions.press(s, "account_previous");
            assertEquals(0, actions.page());
        }
        try (var s = open()) {
            assertEquals(List.of("A0", "A1", "A2", "A3", "A5", "A4"), aliases(s));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void aConflictingSaveKeepsTheCurrentPageAndTheOtherWindowsEdits() throws Exception {
        try (var s = open()) {
            accountsPage(s);
            var other = SyntheticAccounts.open(root.resolve("profile"));
            other.rename(other.profiles().getLast().id(), "已改名");
            click(s, point(s, "account_down_3"));
            assertTrue(s.accounts.saving());
            assertFalse(s.state().path("busy").asBoolean());
            assertTrue(s.exitConfirmationRequired(), "Tray exit would interrupt the pending write");
            await(s, () -> !s.accounts.saving());
            assertFalse(s.exitConfirmationRequired());
            assertTrue(s.message.contains("未保存"), () -> s.message);
            assertEquals(0, s.accounts.page());
            assertEquals(List.of("A0", "A1", "A2", "A3", "A4"), aliases(s));
        }
        try (var reopened = open()) {
            assertEquals(List.of("A0", "A1", "A2", "A3", "已改名"), aliases(reopened));
        }
    }

    @Test void staleDragOrDropOutsideTheListNeverMovesAnotherRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 0; i < 5; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_drag_1");
            actions.release(s, 160, 307);
            assertFalse(actions.saving());
            actions.press(s, "account_drag_1");
            actions.cancelDrag();
            actions.release(s, 160, 250);
            assertFalse(actions.saving());
            actions.press(s, "account_drag_1");
            actions.press(s, "account_next");
            actions.release(s, 160, 250);
            assertFalse(actions.saving());
            assertEquals(List.of("A0", "A1", "A2", "A3", "A4"), aliases(s));
            actions.press(s, "account_previous");
            actions.press(s, "account_drag_1");
            s.advisor.moveAccount(s.advisor.profiles().get(2).id(), 0);
            actions.release(s, 160, 250);
            assertFalse(actions.saving());
            assertEquals(List.of("A2", "A0", "A1", "A3", "A4"), aliases(s));
        }
    }

    @Test void busyRequestAllowsTogglingWithoutStartingLoginOrCompletingAPendingDrag() throws Exception {
        var finish = new CountDownLatch(1);
        var profile = root.resolve("profile");
        try (var advisor = SyntheticAdvisor.open(root, profile, (id, browser) -> { });
             var s = new ResearchSession(root, profile, false, advisor)) {
            var owner = s.advisor.addAccount("one");
            s.advisor.addAccount("two");
            advisor.login(owner);
            var grant = advisor.profiles().getFirst().identity().orElseThrow();
            s.accounts.press(s, "account_drag_1");
            s.async("测试处理中", () -> {
                finish.await(10, TimeUnit.SECONDS);
                return () -> { };
            });
            s.accounts.release(s, 160, 250);
            s.accounts.press(s, "account_login_1");
            assertFalse(s.accounts.login.active());
            s.accounts.press(s, "account_down_0");
            assertFalse(s.accounts.saving());
            s.accounts.press(s, "account_add");
            assertFalse(s.accounts.login.active());
            assertFalse(s.accounts.saveAlias(s, owner, "three"));
            assertEquals(List.of("one", "two"), aliases(s));
            s.accounts.press(s, "account_toggle_0");
            await(s, () -> !s.accounts.saving());
            assertFalse(advisor.profiles().getFirst().enabled());
            s.accounts.press(s, "account_toggle_0");
            await(s, () -> !s.accounts.saving());
            assertTrue(advisor.profiles().getFirst().enabled());
            assertSame(grant, advisor.profiles().getFirst().identity().orElseThrow());
            assertEquals("测试处理中", s.progress);
        } finally {
            finish.countDown();
        }
    }

    @Test void unsignedProfilesCannotBeToggledOrResumed() throws IOException {
        try (var s = open()) {
            s.advisor.addAccount("one");
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_toggle_0"));
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_resume_0"));
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_logout_0"));
            assertFalse(actions.saving());
            assertTrue(s.advisor.selectedAccount().isEmpty());
            assertTrue(s.progress.isEmpty());
        }
    }

    @Test void deleteConfirmationCannotFollowAnotherAccountAndNeverRequiresAKeyboard() throws Exception {
        try (var s = open()) {
            accountsPage(s);
            var shown = s.advisor.profiles().getFirst();
            var other = s.advisor.profiles().get(1);
            var remove = point(s, "account_delete_0");
            click(s, remove);
            assertNotNull(s.accounts.deletion);
            assertFalse(s.accounts.alias.active());
            click(s, remove); // A double click cannot also hit Confirm.
            assertNotNull(s.accounts.deletion);
            assertFalse(s.accounts.saving());
            s.input("ui_key", JSON.createObjectNode().put("key", "ENTER"));
            assertNotNull(s.accounts.deletion);
            s.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertNull(s.accounts.deletion);
            assertEquals(shown, s.advisor.profiles().getFirst());
            click(s, remove);
            s.advisor.moveAccount(other.id(), 0);
            click(s, point(s, "account_delete_confirm"));
            assertNull(s.accounts.deletion);
            assertFalse(s.accounts.saving());
            assertEquals(other, s.advisor.profiles().getFirst());
            assertEquals(shown, s.advisor.profiles().get(1));
            assertTrue(s.message.contains("已变化"));

            click(s, point(s, "account_next"));
            click(s, point(s, "account_delete_4"));
            click(s, point(s, "account_delete_confirm"));
            await(s, () -> !s.accounts.saving());
            assertEquals(0, s.accounts.page());
            assertEquals(List.of("A1", "A0", "A2", "A3"), aliases(s));
            assertTrue(s.message.contains("已删除本机账号"));
            assertNotNull(point(s, "account_rename_0"));
        }
    }

    @Test void acknowledgingAUsageStopDoesNotReenableADisabledLogin() throws Exception {
        var profile = root.resolve("profile");
        var roster = SyntheticAccounts.open(profile);
        var owner = roster.add("暂停账号");
        roster.login(owner);
        roster.markUsageLimited(owner);
        try (var advisor = SyntheticAdvisor.open(root, profile, (id, browser) -> { });
             var s = new ResearchSession(root, profile, false, advisor)) {
            advisor.login(owner);
            click(s, point(s, "settings"));
            click(s, point(s, "accounts"));
            click(s, point(s, "account_toggle_0"));
            await(s, () -> !s.accounts.saving());
            assertTrue(advisor.profiles().getFirst().usageLimited());
            click(s, point(s, "account_resume_0"));
            await(s, () -> !s.accounts.saving());
            var row = advisor.profiles().getFirst();
            assertFalse(row.usageLimited());
            assertFalse(row.enabled());
            assertTrue(row.identity().isPresent());
            assertTrue(advisor.selectedAccount().isEmpty());
        }
        var saved = SyntheticAccounts.open(profile).profiles().getFirst();
        assertFalse(saved.enabled());
        assertFalse(saved.usageLimited());
    }

    @Test void unconfirmedLogoutDoesNotClaimThatEitherSideWasCleared() {
        String notice = StudioAccountActions.logoutNotice(false);
        assertTrue(notice.contains("未确认") && notice.contains("本机登录") && notice.contains("远程授权"));
        assertFalse(notice.contains("已退出") || notice.contains("已清除") || notice.contains("已撤销"));
    }

    @Test void confirmedLogoutReportsSuccessOnlyForTheChosenRegistration() throws Exception {
        Path profile = root.resolve("profile");
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(root, profile, 0);
             var s = new ResearchSession(root, profile, false, advisor)) {
            s.nativeAccountInput(new GameWindow(manager));
            s.accounts.refresh.close();
            advisor.login(advisor.addAccount("甲"));
            advisor.login(advisor.addAccount("乙"));
            click(s, point(s, "settings"));
            click(s, point(s, "accounts"));
            click(s, point(s, "account_logout_0"));
            s.chatText("退出");
            click(s, point(s, "account_alias_save"));
            await(s, () -> s.progress.isEmpty());
            assertEquals("此账号已退出。", s.message);
            assertTrue(advisor.profiles().getFirst().identity().isEmpty());
            assertTrue(advisor.profiles().getLast().identity().isPresent());
        }
    }

    @Test void anEditorConfirmationCannotFollowTheSameLabelToAnotherRegistration() throws Exception {
        var roster = SyntheticAccounts.open(root);
        var first = roster.add("A");
        var second = roster.add("B");
        roster.login(first);
        roster.login(second);
        roster.select(first);
        var shown = roster.profiles().getFirst();
        assertTrue(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
        assertFalse(StudioAccountActions.matches(roster.profiles(), 0, 1, shown));
        assertFalse(StudioAccountActions.matches(List.of(), 0, 0, shown));
        roster.move(second, 0);
        assertEquals(shown.identity(), roster.profiles().getFirst().identity());
        assertFalse(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
        assertEquals(first, roster.profiles().stream().filter(Profile::selected).findFirst().orElseThrow().id());
        roster.move(first, 0);
        roster.select(second);
        assertFalse(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
        roster.select(first);
        roster.setEnabled(first, false);
        assertFalse(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
        roster.setEnabled(first, true);
        assertTrue(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
        roster.rename(first, "A2");
        assertFalse(StudioAccountActions.matches(roster.profiles(), 0, 0, shown));
    }

    @Test void editorAndDragCannotFollowANewLoginWithTheSameVisibleDetails() throws Exception {
        var roster = SyntheticAccounts.open(root);
        var owner = roster.add("A");
        roster.add("B");
        roster.login(owner);
        roster.select(owner);
        var rows = roster.profiles();
        assertTrue(StudioAccountActions.sameRows(roster.profiles(), rows));
        var shown = rows.getFirst();
        roster.login(owner);
        // Keep the same millisecond timestamp to model a fresh grant with an identical profile.
        var replacement = new Profile(owner, shown.alias(), roster.profiles().getFirst().identity(),
                shown.lastVerifiedAt(), shown.selected(), shown.usageLimited());
        assertEquals(shown, replacement);
        assertNotSame(shown.identity().orElseThrow(), replacement.identity().orElseThrow());
        var current = List.of(replacement, rows.getLast());
        assertFalse(StudioAccountActions.matches(current, 0, 0, shown));
        assertTrue(StudioAccountActions.matches(current, 1, 0, rows.getLast()));
        assertFalse(StudioAccountActions.sameRows(current, rows));
    }

    @Test void aChangedDropTargetCancelsEvenIfTheUuidOrderIsUnchanged() throws IOException {
        try (var s = open()) {
            s.advisor.addAccount("one");
            s.advisor.addAccount("two");
            actions.press(s, "account_drag_1");
            s.advisor.renameAccount(s.advisor.profiles().getFirst().id(), "changed");
            actions.release(s, 160, 250);
            assertFalse(actions.saving());
            assertEquals(List.of("changed", "two"), aliases(s));
            assertTrue(s.message.contains("未更改"));
        }
    }

    private record Turn(String authorization, String model) { }

    @Test @Timeout(30)
    void newChatsUseTheFirstEnabledAccountAndItsOwnCatalogAfterReordering() throws Exception {
        var profile = root.resolve("profile");
        var roster = SyntheticAccounts.open(profile);
        var personal = roster.add("个人");
        var team = roster.add("实验室");
        var first = new Turn("Bearer synthetic-" + personal, "gpt-6-astra");
        var second = new Turn("Bearer synthetic-" + team, "gpt-7-astra");
        var received = new CopyOnWriteArrayList<Turn>();
        var inspecting = new CountDownLatch(1);
        var respond = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                boolean catalog = exchange.getRequestURI().getPath().equals("/v1/models");
                String token = exchange.getRequestHeaders().getFirst("Authorization");
                boolean personalCatalog = first.authorization().equals(token);
                if (catalog) {
                    inspecting.countDown();
                    try {
                        if (!respond.await(15, TimeUnit.SECONDS)) throw new IOException("Catalog timed out");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException(stopped);
                    }
                    exchange.getResponseHeaders().set("x-codex-primary-used-percent", personalCatalog ? "20" : "75");
                    exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                } else {
                    received.add(new Turn(token, JSON.readTree(exchange.getRequestBody()).path("model").asText()));
                }
                byte[] payload = (catalog ? """
                        {"models":[{"slug":"%s","visibility":"list","display_name":"Test",
                         "supported_reasoning_levels":["xhigh"]}]}
                        """.formatted(personalCatalog ? first.model() : second.model()) : """
                        data: {"type":"response.completed","response":{"status":"completed","output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":"合成回答"}]}]}}

                        """).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            var advisor = SyntheticAdvisor.open(root, profile, server.getAddress().getPort());
            try (var s = new ResearchSession(root, profile, false, advisor)) {
                click(s, point(s, "settings"));
                click(s, point(s, "accounts"));
                click(s, point(s, "account_login_0"));
                click(s, point(s, "account_login_default"));
                List<Profile> beforeMeter;
                try {
                    await(s, () -> !s.accounts.login.active() && inspecting.getCount() == 0);
                    assertTrue(s.progress.isEmpty());
                    assertFalse(s.state().path("busy").asBoolean());
                    assertTrue(advisor.listModels().isEmpty());
                    beforeMeter = advisor.profiles();
                    assertTrue(beforeMeter.getFirst().windows().isEmpty());
                } finally {
                    respond.countDown();
                }
                awaitModel(s, personal, first.model());
                assertTrue(advisor.profiles().getFirst().usageHint().contains("80%"));
                assertTrue(StudioAccountActions.sameRows(advisor.profiles(), beforeMeter));
                click(s, point(s, "account_login_1"));
                assertTrue(s.progress.isEmpty());
                assertFalse(advisor.profiles().get(1).identity().isPresent());
                click(s, point(s, "account_login_default"));
                await(s, () -> !s.accounts.login.active() && s.progress.isEmpty());
                assertFalse(advisor.remembered(team));
                assertTrue(s.message.contains("仅本次登录") && s.message.contains("优先级"), () -> s.message);
                assertTrue(advisor.profiles().stream().allMatch(Profile::availableForNewTask));
                assertTrue(s.state().path("controls").valueStream()
                        .noneMatch(c -> c.path("id").asText().startsWith("account_select_")));
                await(s, () -> advisor.profiles().stream().allMatch(p -> p.windows().isPresent()));
                assertTrue(advisor.profiles().getFirst().usageHint().contains("80%"));
                assertTrue(advisor.profiles().getLast().usageHint().contains("25%"));
                assertEquals(personal, advisor.selectedAccount().orElseThrow());
                assertEquals("合成回答", advisor.chat("第一次", ignored -> {}));
                assertEquals(List.of(first), received);

                click(s, point(s, "account_drag_1"));
                var top = point(s, "account_drag_0");
                s.hover(top.get("x").asInt(), top.get("y").asInt());
                release(s, top);
                await(s, () -> !s.accounts.saving());
                assertEquals(team, advisor.profiles().getFirst().id());
                awaitModel(s, team, second.model());
                assertEquals(1, StudioAccounts.chatPosition(advisor.profiles()));
                assertEquals("合成回答", advisor.chat("第二次", ignored -> {}));
                assertEquals(List.of(first, second), received);

                var toggle = point(s, "account_toggle_0");
                assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", toggle));
                assertTrue(advisor.profiles().getFirst().enabled());
                click(s, toggle);
                await(s, () -> !s.accounts.saving());
                assertFalse(advisor.profiles().getFirst().enabled());
                assertTrue(advisor.profiles().getFirst().identity().isPresent());
                awaitModel(s, personal, first.model());
                assertEquals(2, StudioAccounts.chatPosition(advisor.profiles()));
                assertEquals("合成回答", advisor.chat("第三次", ignored -> {}));
                assertEquals(List.of(first, second, first), received);
            }
            var restarted = SyntheticAccounts.open(profile).profiles();
            assertEquals(List.of(team, personal), restarted.stream().map(Profile::id).toList());
            assertFalse(restarted.getFirst().enabled());
            assertTrue(restarted.getLast().enabled());
            assertEquals(0, StudioAccounts.chatPosition(restarted));
            assertTrue(restarted.stream().allMatch(row -> StudioAccounts.state(row).contains("重新登录")));
            assertTrue(restarted.stream().allMatch(row -> row.identity().isEmpty()
                    && StudioAccounts.loginNote(row, false).contains("上次验证仅供参考")));
            var restored = SyntheticAccounts.restore(profile, id -> SyntheticAccounts.Refresh.OK);
            assertEquals(personal, restored.preferredForNewTask().orElseThrow());
        } finally {
            server.stop(0);
        }
    }

    private static void awaitModel(ResearchSession s, UUID owner, String model) throws InterruptedException {
        await(s, () -> s.advisor.selectedAccount().filter(owner::equals).isPresent()
                && s.advisor.listModels().stream().anyMatch(m -> model.equals(m.slug())));
    }

    private static void await(ResearchSession s, BooleanSupplier ready) throws InterruptedException {
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            s.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < stop);
        fail("Account state did not settle. " + s.progress + " " + s.message);
    }

    @Test void visibleDragMovesOnceAndCannotBeInitiatedThroughAutomation() throws Exception {
        try (var s = open()) {
            accountsPage(s);
            var handle = point(s, "account_drag_1");
            var top = point(s, "account_drag_0");
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", handle));
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
            click(s, handle);
            s.hover(top.get("x").asInt(), top.get("y").asInt());
            release(s, top);
            release(s, handle);
            await(s, () -> !s.accounts.saving());
            assertEquals(List.of("A1", "A0", "A2", "A3", "A4"), aliases(s));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void leavingOrChangingThePageInvalidatesALateRelease() throws IOException {
        try (var s = open()) {
            accountsPage(s);
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            s.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertEquals("ROOM", s.state().get("screen").asText());
            release(s, top);
            s.execute("press", JSON.createObjectNode().put("id", "settings"));
            s.execute("press", JSON.createObjectNode().put("id", "accounts"));
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
            click(s, point(s, "account_drag_1"));
            click(s, point(s, "account_next"));
            click(s, point(s, "account_previous"));
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void losingFocusDuringAccountDragDiscardsThePendingDrop() throws IOException {
        try (var s = open()) {
            accountsPage(s);
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            s.cancelChatDrag();
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void newPointerPressOutsideControlsCancelsAnAbandonedDrag() throws IOException {
        try (var s = open()) {
            accountsPage(s);
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            // The OS may swallow the first button-up while the window is unfocused.
            click(s, JSON.createObjectNode().put("x", 1200).put("y", 650));
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void dragCannotOutliveAnInterveningTaskEvenAfterItFinishes() throws Exception {
        try (var s = open()) {
            accountsPage(s);
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            s.async("检查中", () -> () -> { });
            await(s, () -> s.progress.isEmpty());
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void nativePageChangesKeepAbsoluteDropIndicesAndPersistTheSameRegistrations() throws Exception {
        List<Profile> expected;
        try (var s = open()) {
            accountsPage(s);
            s.advisor.addAccount("A5");
            click(s, point(s, "account_down_3"));
            await(s, () -> !s.accounts.saving());
            assertEquals(1, s.accounts.page());
            click(s, point(s, "account_drag_5"));
            release(s, point(s, "account_drag_4"));
            await(s, () -> !s.accounts.saving());
            assertEquals(List.of("A0", "A1", "A2", "A4", "A5", "A3"), aliases(s));
            click(s, point(s, "account_previous"));
            click(s, point(s, "account_next"));
            var target = point(s, "account_drag_5");
            click(s, point(s, "account_drag_4"));
            release(s, target);
            await(s, () -> !s.accounts.saving());
            expected = s.advisor.profiles();
            assertEquals(List.of("A0", "A1", "A2", "A4", "A3", "A5"), aliases(s));
        }
        try (var s = open()) {
            assertEquals(expected, s.advisor.profiles());
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void aliasConfirmationCancelsAnOlderDragEvenWhenRegistrationOrderDidNotChange() throws IOException {
        try (var s = open()) {
            accountsPage(s);
            var owner = s.advisor.profiles().get(1).id();
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            s.accounts.saveAlias(s, owner, "更新后");
            release(s, top);
            assertFalse(s.accounts.saving());
            assertEquals(List.of("A0", "更新后", "A2", "A3", "A4"), aliases(s));
            assertEquals(owner, s.advisor.profiles().get(1).id());
        }
    }

    @Test void repeatedNativeEditsDuringWorkDoNotRedirectTheNextActionOrOpenAnEditor() throws Exception {
        var finish = new CountDownLatch(1);
        try (var s = open()) {
            accountsPage(s);
            var first = s.advisor.profiles();
            s.async("本机核对中", () -> {
                finish.await(15, TimeUnit.SECONDS);
                return () -> { };
            });
            for (String id : List.of("account_down_0", "account_drag_1", "account_rename_0", "account_add")) {
                var position = point(s, id);
                click(s, position);
                click(s, position);
                release(s, point(s, "account_drag_0"));
            }
            assertTrue(s.state().path("busy").asBoolean());
            assertFalse(s.accounts.saving());
            assertEquals("本机核对中", s.progress);
            assertEquals(first, s.advisor.profiles());
            assertTrue(s.advisor.selectedAccount().isEmpty());
        } finally {
            finish.countDown();
        }
    }

    private static void accountsPage(ResearchSession s) throws IOException {
        for (int i = 0; i < 5; i++) s.advisor.addAccount("A" + i);
        click(s, point(s, "settings"));
        click(s, point(s, "accounts"));
        assertEquals("ACCOUNTS", s.state().get("screen").asText());
    }

    private static ObjectNode point(ResearchSession s, String id) {
        for (var control : s.state().get("controls")) {
            if (control.get("id").asText().equals(id)) {
                return JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
            }
        }
        return fail("Missing control " + id);
    }

    private static void click(ResearchSession s, ObjectNode point) {
        assertTrue(s.input("ui_click", point).get("ok").asBoolean());
    }

    private static void release(ResearchSession s, ObjectNode point) {
        s.nativeRelease(point.get("x").asInt(), point.get("y").asInt());
    }
}
