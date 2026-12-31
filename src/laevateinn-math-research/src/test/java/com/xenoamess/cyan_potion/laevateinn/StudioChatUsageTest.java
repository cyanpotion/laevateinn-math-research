package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class StudioChatUsageTest {
    private static Profile login(UUID id) {
        return new Profile(id, "实验室", Optional.of(new Account("private@example.test", true)),
                Optional.empty(), false, false);
    }

    @Test void partialCountsFollowLoginIdentityAndLateRepliesCannotReplaceANewerLogin() {
        var chat = new StudioChatUsage();
        var first = login(UUID.randomUUID());
        var second = login(UUID.randomUUID());
        var profiles = List.of(first, second);
        chat.completed(first, profiles, 0, -1);
        chat.completed(second, profiles.reversed(), -1, -1);
        assertTrue(chat.detail(first).contains("输入 token  0  ·  输出 token  1 轮未知"));
        assertEquals("未知", chat.card(second));
        chat.completed(first, profiles, -1, 9);
        assertEquals("已报 9", chat.card(first));
        var report = StudioAccounts.usageReport(profiles.reversed(), Instant.now(), ignored -> "",
                ignored -> "研究记录", chat);
        assertTrue(report.contains("本次运行 · 当前登录已完成聊天 2 轮"));
        assertTrue(report.contains("输入 token  已报 0，1 轮未知  ·  输出 token  已报 9，1 轮未知"));
        assertEquals(2, report.lines().filter("研究记录"::equals).count());
        assertFalse(report.contains("private@example") || report.contains(first.id().toString()));

        var next = login(first.id());
        assertEquals(first, next);
        assertNotSame(first.identity().orElseThrow(), next.identity().orElseThrow());
        assertEquals("", chat.detail(next));
        var changed = List.of(second, next);
        chat.completed(next, changed, Long.MAX_VALUE, 1);
        chat.completed(first, changed, 100, 200);
        assertEquals("9223372036854775808", chat.card(next));
        assertEquals("", chat.card(first));
        assertEquals("", new StudioChatUsage().detail(next));
    }

    @Test void theCardCombinesDrawAndChatOnceAndTheDetailKeepsTheirCountsSeparate() {
        var usage = new StudioChatUsage();
        var first = login(UUID.randomUUID());
        var second = login(UUID.randomUUID());
        var current = List.of(first, second);
        usage.completed(first, current, 3, 4);
        usage.drawCompleted(first, current::reversed, 11, 2);
        usage.drawCompleted(second, () -> current, -1, -1);
        assertEquals("20", usage.card(first));
        assertEquals("未知", usage.card(second));
        assertTrue(usage.detail(first).contains("已完成聊天 1 轮\n输入 token  3  ·  输出 token  4"));
        assertTrue(usage.detail(first).contains("已收到抽卡回复 1 次\n输入 token  11  ·  输出 token  2"));
        usage.drawCompleted(first, () -> current, -1, 6);
        assertEquals("已报 26", usage.card(first));
        assertTrue(usage.detail(first).contains("输入 token  已报 11，1 次未知  ·  输出 token  8"));

        var next = login(first.id());
        var replaced = List.of(next, second);
        assertEquals("", usage.card(next));
        usage.completed(next, replaced, 13, 0);
        usage.drawCompleted(first, () -> replaced, 300, 200);
        assertEquals("13", usage.card(next));
        assertFalse(usage.detail(next).contains("抽卡"));
        assertEquals("", usage.card(first));
    }

    @Test void cardsShowChatCountsWithOrWithoutAWindowAndLeaveControlsAndReadingsUntouched() throws Exception {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            for (var profile : List.of(login(UUID.randomUUID()), StudioAccountsTest.metered(Instant.now(), false))) {
                var usage = new StudioChatUsage();
                var profiles = List.of(profile);
                StudioAccounts.paint(canvas, profiles, 0, ignored -> false, ignored -> "等待刷新", false, usage);
                var controls = List.copyOf(canvas.controls);
                var before = card(canvas);
                canvas.controls.clear();
                usage.completed(profile, profiles, 20004, 81);
                StudioAccounts.paint(canvas, profiles, 0, ignored -> false, ignored -> "等待刷新", false, usage);
                var after = card(canvas);
                assertEquals(controls, canvas.controls);
                assertFalse(Arrays.equals(before, after));
                var toggle = canvas.find("account_toggle_0");
                for (int i = 0; i < before.length; i++) {
                    if (before[i] == after[i]) continue;
                    int x = StudioAccounts.LEFT + i % (StudioAccounts.RIGHT - StudioAccounts.LEFT);
                    int y = i / (StudioAccounts.RIGHT - StudioAccounts.LEFT);
                    if (profile.windows().isEmpty()) assertTrue(y < 34 && x > 600);
                    else assertTrue(x >= 384 && x < toggle.x() && y >= 34);
                }
                canvas.controls.clear();
            }
        } finally {
            canvas.g.dispose();
        }
    }

    private static int[] card(StudioCanvas canvas) {
        int width = StudioAccounts.RIGHT - StudioAccounts.LEFT;
        return canvas.frame.getRGB(StudioAccounts.LEFT, StudioAccounts.TOP, width, StudioAccounts.HEIGHT,
                null, 0, width);
    }

    @Test void acceptedDesktopChatWithoutWindowHeadersDoesNotSpendTheResearchBudget(@TempDir Path home)
            throws Exception {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                boolean catalog = exchange.getRequestURI().getPath().endsWith("/models");
                String body;
                if (catalog) {
                    body = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
                            """;
                } else {
                    exchange.getRequestBody().readAllBytes();
                    String counts = calls.incrementAndGet() == 1
                            ? "\"usage\":{\"input_tokens\":112358,\"output_tokens\":31,\"total_tokens\":112389}," : "";
                    body = """
                            data: {"type":"response.completed","response":{"status":"completed",%s"output":[
                            data: {"type":"message","role":"assistant","status":"completed","content":[
                            data: {"type":"output_text","text":"合成回答"}]}]}}

                            """.formatted(counts);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                }
                byte[] bytes = body.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var profile = home.resolve("player");
        try (var room = new ResearchSession(home, profile, true,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            room.advisor.login();
            var owner = room.advisor.profiles().getFirst();
            room.chat.open(room);
            while (room.advisor.listModels().isEmpty()) {
                room.tick();
                Thread.sleep(10);
            }
            boolean first = true;
            for (var question : List.of("请解释一个例子。", "请再举一个例子。")) {
                room.chatText(question);
                room.chat.press(room, "chat_send");
                if (first) {
                    assertFalse(room.chat.busy());
                    assertEquals(0, calls.get());
                    click(room, "approval_confirm");
                    first = false;
                }
                assertTrue(room.chat.busy(), room.chat.hint);
                while (room.chat.busy()) {
                    room.tick();
                    Thread.sleep(10);
                }
            }
            var usage = room.accounts.chatUsage;
            assertEquals(2, calls.get());
            assertEquals("已报 112389", usage.card(owner));
            assertTrue(usage.detail(owner).contains("输入 token  已报 112358，1 轮未知"));
            assertTrue(room.advisor.profiles().getFirst().windows().isEmpty());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            click(room, "chat_login");
            click(room, "account_limits");
            assertEquals("用量详情", room.reportTitle);
            assertTrue(room.report.contains(usage.detail(owner)));
            assertTrue(room.report.contains("模型已更新 · 无窗口读数"), room.report);
            assertFalse(room.state().toString().contains("112358"));
            room.advisor.logout(owner.id());
            room.advisor.login(owner.id());
            var renewed = room.advisor.profiles().getFirst();
            assertEquals(owner.id(), renewed.id());
            assertEquals("", usage.detail(renewed));
            while (room.report.contains("112358")) {
                room.tick();
                Thread.sleep(10);
            }
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", button.get("x").intValue())
                .put("y", button.get("y").intValue())).path("ok").asBoolean(), id);
    }
}
