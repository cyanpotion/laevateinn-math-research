package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two headless rooms share only the profile directory and a loopback catalog. */
class StudioToggleRestartJourneyTest {
    @ParameterizedTest @ValueSource(booleans = {false, true}) @Timeout(45)
    void disabledFirstChoiceStaysQuietUntilEnabledOrSignedInAgain(boolean signInAgain, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        try (var advisor = SyntheticAdvisor.remembered(home, profile, port)) {
            var personal = advisor.addAccount("个人");
            var team = advisor.addAccount("实验室");
            String personalRequest = "GET /v1/models Bearer synthetic-" + personal;
            String teamRequest = "GET /v1/models Bearer synthetic-" + team;
            server.createContext("/", exchange -> {
                try (exchange) {
                    String request = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                            + exchange.getRequestHeaders().getFirst("Authorization");
                    requests.add(request);
                    boolean isTeam = teamRequest.equals(request);
                    exchange.getResponseHeaders().set("x-codex-primary-used-percent", isTeam ? "75" : "10");
                    exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                    var bytes = """
                            {"models":[{"slug":"%s","display_name":"Test","visibility":"list"}]}
                            """.formatted(isTeam ? "gpt-7-astra" : "gpt-6-astra").getBytes(UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
            try (var room = new ResearchSession(home, profile, false, advisor)) {
                click(room, "settings", "accounts");
                login(room, 0);
                login(room, 1);
                assertEquals(List.of(personalRequest, teamRequest), requests);
                click(room, "account_toggle_1", "account_up_1");
                assertEquals(team, advisor.profiles().getFirst().id());
                assertFalse(advisor.profiles().getFirst().enabled());
                assertEquals(personal, advisor.selectedAccount().orElseThrow());
            }

            requests.clear();
            try (var manager = new GameManager();
                 var restored = SyntheticAdvisor.remembered(home, profile, port);
                 var room = new ResearchSession(home, profile, false, restored)) {
                room.nativeAccountInput(new GameWindow(manager));
                click(room, "settings", "accounts");
                await(room, () -> !restored.listModels().isEmpty());
                var rows = restored.profiles();
                assertEquals(List.of(team, personal), rows.stream().map(Profile::id).toList());
                assertTrue(restored.remembered(team) && restored.remembered(personal));
                assertFalse(rows.getFirst().enabled());
                assertTrue(rows.getFirst().windows().isEmpty());
                assertEquals("", room.accounts.refresh.status(team));
                assertTrue(rows.getLast().usageHint().contains("90%"));
                assertEquals(personal, restored.selectedAccount().orElseThrow());
                assertEquals("gpt-6-astra", restored.listModels().getFirst().slug());
                assertEquals(List.of(personalRequest), requests);

                if (signInAgain) {
                    click(room, "account_logout_0");
                    room.chatText("退出");
                    click(room, "account_alias_save");
                    assertTrue(restored.profiles().getFirst().identity().isEmpty());
                    login(room, 0);
                } else {
                    click(room, "account_toggle_0");
                    assertSame(rows.getFirst().identity().orElseThrow(),
                            restored.profiles().getFirst().identity().orElseThrow());
                }
                await(room, () -> restored.selectedAccount().filter(team::equals).isPresent()
                        && !restored.listModels().isEmpty());
                assertEquals("gpt-7-astra", restored.listModels().getFirst().slug());
                assertTrue(restored.profiles().getFirst().usageHint().contains("25%"));
                assertTrue(restored.profiles().getLast().usageHint().contains("90%"));
                assertEquals(List.of(personalRequest, teamRequest), requests);
            }
            assertEquals(List.of(team, personal), SyntheticAccounts.open(profile).profiles().stream()
                    .filter(Profile::enabled).map(Profile::id).toList());
        } finally {
            server.stop(0);
        }
    }

    private static void login(ResearchSession room, int row) throws InterruptedException {
        click(room, "account_login_" + row, "account_login_default");
        assertTrue(room.advisor.profiles().get(row).availableForNewTask());
        await(room, () -> room.advisor.profiles().get(row).windows().isPresent());
    }

    private static void click(ResearchSession room, String... ids) throws InterruptedException {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
            var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
            await(room, () -> room.progress.isEmpty() && !room.accounts.saving());
        }
    }

    private static void await(ResearchSession room, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (done.getAsBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail("Account state did not settle on " + room.screen + " " + room.message);
    }
}
