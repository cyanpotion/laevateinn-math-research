package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class StudioDrawPreparationTest {
    @TempDir Path home;
    private HttpServer catalog;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    private ResearchSession open(Path profile) throws IOException {
        catalog = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        catalog.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().getPath());
                byte[] response = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                          "supported_reasoning_levels":["xhigh"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        catalog.start();
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        return new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, catalog.getAddress().getPort()));
    }

    @AfterEach void stop() {
        if (catalog != null) catalog.stop(0);
    }

    @Test void registrationAloneCannotOpenAPreview() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var before = room.notebook.topics().inventory();
            room.advisor.addAccount("合成注册");
            var denied = assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "概率论", 1));
            assertTrue(denied.getMessage().contains("授权"));
            assertEquals(before, room.notebook.topics().inventory());
            assertTrue(requests.isEmpty());
        }
    }

    @Test void aPauseInAnotherWindowBlocksANewPreview() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            SyntheticAccounts.open(profile).markUsageLimited(owner);
            assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "图论", 1));
            assertTrue(room.advisor.usageLimited());
            assertEquals(List.of("/v1/models"), requests);
        }
    }

    @Test void aRunningPaperKeepsItsLoginButCannotLendItToANewDraw() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            var owner = room.advisor.addAccount("原账号");
            var other = room.advisor.addAccount("新首选");
            room.advisor.login(owner);
            room.advisor.login(other);
            room.advisor.selectAccount(owner);
            try (var paper = new StudioChannel(room, "trees", profile, 70, 1)) {
                room.advisor.moveAccount(other, 0);
                assertTrue(paper.valid());
                var blocked = assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "图论", 1));
                assertTrue(blocked.getMessage().contains("首选"), blocked::getMessage);
                assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
                assertTrue(paper.valid());
            }
            room.advisor.enableAccount(other, false);
            assertTrue(StudioDraw.prepare(room, profile, 10, "图论", 1).preview().contains("图论"));
            assertEquals(List.of("/v1/models"), requests);
        }
    }

    @Test void previewPinsWeightsForOneSearchAndAPauseStillStopsTheDraw() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var weights = new TopicPreferences(profile);
            weights.save("选用==主方案\n方案==主方案\n图论=3\n概率论=2\n方案==备用\n代数");
            var before = room.notebook.topics().inventory();
            var draw = StudioDraw.prepare(room, profile, 10, "随机树", 2);
            assertTrue(draw.description().startsWith("仅发起 1 轮检索，不自动补抽"));
            String preview = draw.preview();
            assertTrue(preview.contains("目标 10 张，仅发起 1 次检索"));
            assertTrue(preview.contains("可能多于或少于目标"));
            assertFalse(preview.contains("最多再检索"));
            assertTrue(preview.contains("随机树"));
            assertTrue(preview.contains("\"targets\":{\"图论\":6,\"概率论\":4}"));
            assertTrue(preview.contains("\"weights\":{\"图论\":3,\"概率论\":2}"));
            for (String local : List.of("主方案", "备用", "代数", "合成注册", owner.toString(), "same@example.test")) {
                assertFalse(preview.contains(local), local);
            }
            weights.save("数论");
            assertEquals(preview, draw.preview());
            var changed = StudioDraw.prepare(room, profile, 10, "随机树", 1);
            assertTrue(changed.preview().contains("\"targets\":{\"数论\":10}"));
            assertNotEquals(preview.lines().findFirst(), changed.preview().lines().findFirst());
            assertThrows(IOException.class, () -> changed.run(preview, ignored -> fail()));

            SyntheticAccounts.open(profile).markUsageLimited(owner);
            var progress = new ArrayList<String>();
            var stopped = draw.run(preview, progress::add);
            assertTrue(progress.isEmpty(), progress.toString());
            assertTrue(stopped.message().startsWith("本次没有完整审核记录。"));
            assertTrue(stopped.message().contains("授权"));
            assertTrue(room.advisor.usageLimited());
            room.advisor.resumeAfterUsageCheck(owner);
            assertFalse(room.advisor.usageLimited());
            assertThrows(IOException.class, () -> draw.run(preview, ignored -> fail()));
            assertEquals(before, room.notebook.topics().inventory());
            assertEquals(List.of("/v1/models", "/v1/models"), requests);
        }
    }
}
