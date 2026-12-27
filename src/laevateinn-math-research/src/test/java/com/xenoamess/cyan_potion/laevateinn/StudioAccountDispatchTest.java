package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Account changes must respect a background delegation even if the foreground worker is idle. */
class StudioAccountDispatchTest {
    private record Prompt(String text, Consumer<String> submit) {}

    @Test @Timeout(60)
    void onlyReorderingIsAllowedUntilTheOriginalUsageStopSettles(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the synthetic question.");
        var calls = new CopyOnWriteArrayList<String>();
        var finish = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            calls.add(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                if (!finish.await(25, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            reply(exchange, """
                    data: {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}

                    """);
        });
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            var owner = advisor.addAccount("原账号");
            var other = advisor.addAccount("新账号");
            advisor.login(owner);
            advisor.login(other);
            advisor.selectAccount(owner);
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            press(room, "settings", "accounts");
            click(room, "account_logout_0");
            var oldLogout = forms.remove();
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "How many edges?"));
            press(room, "queue_open", "queue_add_all");
            click(room, "queue_start");
            var preview = forms.remove();
            preview.submit.accept(preview.text);
            press(room, "settings", "accounts");
            assertTrue(room.queue.active() && room.progress.isEmpty());
            oldLogout.submit.accept("退出");
            assertTrue(room.message.contains("暂停递补"), () -> room.message);
            click(room, "account_down_0");
            assertEquals(other, advisor.profiles().getFirst().id());
            click(room, "account_select_0");
            assertTrue(room.message.contains("暂停递补") && room.progress.isEmpty());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());

            await(room, () -> !calls.isEmpty());
            assertFalse(room.queue.active());
            assertTrue(room.researchInProgress() && room.progress.isEmpty());
            click(room, "account_logout_1");
            assertTrue(forms.isEmpty());
            click(room, "account_select_0");
            assertTrue(room.message.contains("暂停自动研究") && room.progress.isEmpty());
            finish.countDown();
            await(room, () -> !room.researchInProgress());
            assertTrue(advisor.usageLimited());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("手动选用第 1 位"));
            click(room, "account_select_0");
            await(room, () -> room.progress.isEmpty());
            assertEquals(other, advisor.selectedAccount().orElseThrow());
            assertFalse(advisor.usageLimited());
            assertTrue(advisor.profiles().getLast().usageLimited());
            assertEquals(List.of("Bearer synthetic-" + owner), calls);
        } finally {
            finish.countDown();
            server.stop(0);
        }
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(row -> id.equals(row.path("id").textValue())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> room.message);
    }

    private static void await(ResearchSession room, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        fail("Room did not settle.");
    }

    private static void reply(HttpExchange exchange, String text) throws IOException {
        try (exchange) {
            byte[] bytes = text.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
