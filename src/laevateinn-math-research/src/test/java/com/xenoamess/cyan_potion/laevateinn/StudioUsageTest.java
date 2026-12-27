package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.http.HttpHeaders;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** A desktop click may inspect a passive sample. Neither navigation nor automation may request one. */
class StudioUsageTest {
    @Test void planAndPassiveReadingsFitOnePageEvenWithBothWindowsAndAPause() throws Exception {
        var now = Instant.now();
        var headers = HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of("0"),
                "x-codex-primary-window-minutes", List.of("9999999"),
                "x-codex-primary-reset-at", List.of(Long.toString(now.plusSeconds(3600).getEpochSecond())),
                "x-codex-secondary-used-percent", List.of("88"),
                "x-codex-secondary-window-minutes", List.of("10080")), (name, value) -> true);
        var selected = StudioAccountsTest.metered(now, true);
        var profile = new Profile(selected.id(), "密码＝示例", selected.identity(), selected.lastVerifiedAt(),
                true, true, selected.usageStoppedAt(), UsageWindows.fromHeaders(headers, now));
        String report = StudioAccounts.usageReport(profile, now);
        assertTrue(report.contains("别名已隐藏"));
        assertFalse(report.contains("示例"));
        assertTrue(report.contains("已暂停") && report.contains("「管理用量」"));
        assertTrue(report.contains("主窗口") && report.contains("副窗口") && report.contains("参考"));
        assertTrue(report.lines().count() <= 16);
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            for (String line : report.lines().toList()) {
                // StudioCanvas.reply reserves six pixels when wrapping a 752-pixel report.
                assertTrue(canvas.width(line, 19) <= 746, line);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    @Test @Timeout(30)
    void nativeReportSeparatesAllLoginsBeforeSelectionAndReturnsToEitherOrigin(@TempDir Path home) throws Exception {
        var requests = new AtomicInteger();
        var reset = Instant.now().plusSeconds(3600);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                var headers = exchange.getResponseHeaders();
                headers.set("x-ratelimit-remaining-requests", "0");
                if (requests.incrementAndGet() == 1) {
                    headers.set("x-codex-primary-used-percent", "37.25");
                    headers.set("x-codex-primary-window-minutes", "300");
                    headers.set("x-codex-primary-reset-at", Long.toString(reset.getEpochSecond()));
                }
                var body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var profile = home.resolve("player");
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            press(room, "settings", "accounts");
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(c -> c.path("id").asText().equals("account_limits")));
            var localReset = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(reset);
            for (int i = 1; i <= 2; i++) {
                var owner = advisor.addAccount("实验室" + i);
                advisor.login(owner);
                advisor.inspectModels(advisor.profiles().getLast());
                assertTrue(advisor.selectedAccount().isEmpty());
                assertEquals(i, requests.get());
                for (var origin : List.of(Screen.ACCOUNTS, Screen.RESOURCES)) {
                    press(room, "more", origin == Screen.ACCOUNTS ? "accounts" : "resources");
                    if (origin == Screen.RESOURCES) {
                        press(room, "resource_refresh");
                        assertTrue(room.message.contains("本机"));
                        assertEquals(i, requests.get());
                    }
                    openLocally(room, origin);
                    String[] entries = room.report.split("实验室2", 2);
                    assertEquals(i, entries.length);
                    assertTrue(entries[0].contains("Codex") && entries[0].contains("5小时余约63%"));
                    assertTrue(entries[0].contains(localReset + " 重置"));
                    if (i == 2) {
                        assertTrue(entries[0].contains("实验室1"));
                        assertTrue(entries[1].contains("暂无 Codex 窗口读数"));
                        assertFalse(entries[1].contains("%"));
                        assertFalse(entries[1].contains(localReset + " 重置"));
                    }
                    var state = room.state().toString();
                    assertFalse(state.contains("63%") || state.contains(localReset) || state.contains("实验室"));
                    for (String raw : List.of("x-codex-", "37.25", Long.toString(reset.getEpochSecond()),
                            owner.toString(), "same@example.test", "synthetic-")) {
                        assertFalse(room.report.contains(raw) || state.contains(raw));
                    }
                    press(room, "report_close");
                    assertEquals(origin, room.screen);
                    assertEquals(i, requests.get());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void openLocally(ResearchSession room, Screen origin) {
        assertEquals(origin, room.screen);
        var control = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("account_limits")).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", control.get("x").intValue()).put("y", control.get("y").intValue());
        assertThrows(IllegalArgumentException.class, () -> press(room, "account_limits"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertEquals(origin, room.screen);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> room.message);
        assertEquals(Screen.REPORT, room.screen);
        assertEquals("用量详情", room.reportTitle);
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }
}
