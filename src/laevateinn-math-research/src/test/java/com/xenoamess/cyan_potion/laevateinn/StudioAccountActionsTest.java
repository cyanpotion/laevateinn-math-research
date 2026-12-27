package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioAccountActionsTest {
    @TempDir Path root;
    private final StudioAccountActions actions = new StudioAccountActions();

    private ResearchSession open() throws IOException {
        return new ResearchSession(root, root.resolve("profile"), false);
    }

    private static List<String> aliases(ResearchSession s) {
        return s.advisor.profiles().stream().map(Profile::alias).toList();
    }

    @Test void localAliasOnlyChangesTheChosenRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 1; i <= 5; i++) actions.saveAlias(s, null, "研究组 " + i);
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

    @Test void movingAcrossPagesPreservesTheRegistrationAndOrderOnDisk() throws IOException {
        try (var s = open()) {
            for (int i = 0; i < 6; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_down_3");
            assertEquals(1, actions.page());
            assertEquals("A3", aliases(s).get(4));
            actions.press(s, "account_up_4");
            assertEquals(0, actions.page());
            assertEquals("A3", aliases(s).get(3));
            actions.press(s, "account_next");
            actions.press(s, "account_next");
            assertEquals(1, actions.page());
            assertThrows(IllegalArgumentException.class, () -> actions.press(s, "account_down_0"));
            actions.press(s, "account_drag_5");
            actions.release(s, 160, 250);
            actions.release(s, 160, 330);
            actions.press(s, "account_previous");
            assertEquals(0, actions.page());
        }
        try (var s = open()) {
            assertEquals(List.of("A0", "A1", "A2", "A3", "A5", "A4"), aliases(s));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void staleDragOrDropOutsideTheListNeverMovesAnotherRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 0; i < 5; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_drag_1");
            actions.release(s, 160, 307);
            actions.press(s, "account_drag_1");
            actions.cancelDrag();
            actions.release(s, 160, 250);
            actions.press(s, "account_drag_1");
            actions.press(s, "account_next");
            actions.release(s, 160, 250);
            assertEquals(List.of("A0", "A1", "A2", "A3", "A4"), aliases(s));
            actions.press(s, "account_previous");
            actions.press(s, "account_drag_1");
            s.advisor.moveAccount(s.advisor.profiles().get(2).id(), 0);
            actions.release(s, 160, 250);
            assertEquals(List.of("A2", "A0", "A1", "A3", "A4"), aliases(s));
        }
    }

    @Test void busyRequestPreventsAccountActivationAndInvalidatesPendingDrag() throws Exception {
        var finish = new CountDownLatch(1);
        try (var s = open()) {
            s.advisor.addAccount("one");
            s.advisor.addAccount("two");
            actions.press(s, "account_drag_1");
            s.async("测试处理中", () -> {
                finish.await(10, TimeUnit.SECONDS);
                return () -> { };
            });
            actions.release(s, 160, 250);
            actions.press(s, "account_select_1");
            actions.press(s, "account_down_0");
            actions.saveAlias(s, null, "three");
            assertEquals("测试处理中", s.progress);
            assertTrue(s.advisor.selectedAccount().isEmpty());
            assertEquals(List.of("one", "two"), aliases(s));
        } finally {
            finish.countDown();
        }
    }

    @Test void unsignedProfilesCannotBeActivatedOrResumed() throws IOException {
        try (var s = open()) {
            s.advisor.addAccount("one");
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_select_0"));
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_resume_0"));
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_logout_0"));
            assertTrue(s.advisor.selectedAccount().isEmpty());
            assertTrue(s.progress.isEmpty());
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
            assertEquals(List.of("changed", "two"), aliases(s));
            assertTrue(s.message.contains("未更改"));
        }
    }

    @Test @Timeout(30)
    void reorderedAccountsKeepTheChatOwnerUntilExplicitSelection() throws Exception {
        var received = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                boolean catalog = exchange.getRequestURI().getPath().equals("/v1/models");
                if (!catalog) received.add(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] payload = (catalog ? """
                        {"models":[{"slug":"gpt-6-astra","visibility":"list","display_name":"Test",
                         "supported_reasoning_levels":["xhigh"]}]}
                        """ : """
                        data: {"type":"response.completed","response":{"status":"completed","output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":"合成回答"}]}]}}

                        """).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        var profile = root.resolve("profile");
        try {
            var advisor = SyntheticAdvisor.open(root, profile, server.getAddress().getPort());
            try (var s = new ResearchSession(root, profile, false, advisor)) {
                var personal = advisor.addAccount("个人");
                var team = advisor.addAccount("实验室");
                advisor.login(personal);
                advisor.selectAccount(personal);
                click(s, point(s, "more"));
                click(s, point(s, "accounts"));
                click(s, point(s, "account_login_1"));
                assertTrue(s.progress.isEmpty());
                assertFalse(advisor.profiles().get(1).identity().isPresent());
                click(s, point(s, "account_login_default"));
                waitForAccount(s);
                assertFalse(advisor.remembered(team));
                assertTrue(s.message.contains("仅本次登录") && s.message.contains("选用账号"));
                click(s, point(s, "account_drag_1"));
                release(s, point(s, "account_drag_0"));
                assertEquals(team, advisor.profiles().getFirst().id());
                assertEquals(personal, advisor.selectedAccount().orElseThrow());
                assertTrue(s.message.contains("新对话仍用第 2 位"));
                assertEquals("合成回答", advisor.chat("第一次", ignored -> {}));
                assertEquals(List.of("Bearer synthetic-" + personal), received);

                click(s, point(s, "account_select_0"));
                waitForAccount(s);
                assertEquals(team, advisor.selectedAccount().orElseThrow());
                assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("第 1 位已选中"));
                assertEquals("合成回答", advisor.chat("第二次", ignored -> {}));
                assertEquals(List.of("Bearer synthetic-" + personal, "Bearer synthetic-" + team), received);
            }
            var restarted = SyntheticAccounts.open(profile).profiles();
            assertEquals("实验室", restarted.getFirst().alias());
            assertEquals(0, StudioAccounts.chatPosition(restarted));
            assertTrue(restarted.stream().allMatch(row -> StudioAccounts.state(row).contains("重新登录")));
            assertTrue(restarted.stream().allMatch(row -> StudioAccounts.loginNote(row, false).contains("当前未登录")));
        } finally {
            server.stop(0);
        }
    }

    private static void waitForAccount(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty()) {
            Thread.sleep(10);
            s.tick();
        }
    }

    @Test void visibleDragMovesOnceAndCannotBeInitiatedThroughAutomation() throws IOException {
        try (var s = open()) {
            accountsPage(s);
            var handle = point(s, "account_drag_1");
            var top = point(s, "account_drag_0");
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", handle));
            release(s, top);
            assertEquals("A0", aliases(s).getFirst());
            click(s, handle);
            s.hover(top.get("x").asInt(), top.get("y").asInt());
            release(s, top);
            release(s, handle);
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
            s.execute("press", JSON.createObjectNode().put("id", "more"));
            s.execute("press", JSON.createObjectNode().put("id", "accounts"));
            release(s, top);
            assertEquals("A0", aliases(s).getFirst());
            click(s, point(s, "account_drag_1"));
            click(s, point(s, "account_next"));
            click(s, point(s, "account_previous"));
            release(s, top);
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
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void dragCannotOutliveAnInterveningTaskEvenAfterItFinishes() throws Exception {
        try (var s = open()) {
            accountsPage(s);
            var top = point(s, "account_drag_0");
            click(s, point(s, "account_drag_1"));
            s.async("检查中", () -> () -> { });
            long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!s.progress.isEmpty() && System.nanoTime() < stop) {
                Thread.sleep(5);
                s.tick();
            }
            assertTrue(s.progress.isEmpty());
            release(s, top);
            assertEquals("A0", aliases(s).getFirst());
        }
    }

    @Test void nativePageChangesKeepAbsoluteDropIndicesAndPersistTheSameRegistrations() throws IOException {
        List<Profile> expected;
        try (var s = open()) {
            accountsPage(s);
            s.advisor.addAccount("A5");
            click(s, point(s, "account_down_3"));
            assertEquals(1, s.accounts.page());
            click(s, point(s, "account_drag_5"));
            release(s, point(s, "account_drag_4"));
            assertEquals(List.of("A0", "A1", "A2", "A4", "A5", "A3"), aliases(s));
            click(s, point(s, "account_previous"));
            click(s, point(s, "account_next"));
            var target = point(s, "account_drag_5");
            click(s, point(s, "account_drag_4"));
            release(s, target);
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
            assertEquals("本机核对中", s.progress);
            assertEquals(first, s.advisor.profiles());
            assertTrue(s.advisor.selectedAccount().isEmpty());
        } finally {
            finish.countDown();
        }
    }

    private static void accountsPage(ResearchSession s) throws IOException {
        for (int i = 0; i < 5; i++) s.advisor.addAccount("A" + i);
        click(s, point(s, "more"));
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
