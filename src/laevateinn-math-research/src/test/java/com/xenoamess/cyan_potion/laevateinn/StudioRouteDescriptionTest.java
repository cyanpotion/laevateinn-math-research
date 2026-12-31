package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioRouteDescriptionTest {
    private ResearchSession room;
    private Path profile;
    private CodexResearchProvider codex;
    private ResponsesResearchProvider responses;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var owner = advisor.addAccount("离线预览");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Fixture", List.of("high"))));
        advisor.select("fixture", "high");
        codex = new CodexResearchProvider(request -> fail("预览不应启动 Codex"), room.network);
        responses = new ResponsesResearchProvider(advisor, owner);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private String preview(int step, ResearchRoutes routes) throws IOException {
        try (var channel = new StudioChannel(room, "trees", profile, 70, step, routes)) {
            String text = channel.description();
            assertTrue(text.contains("即使未启用 web_search，脚本仍可访问公开网络"), text);
            assertTrue(text.contains("当前用户权限") && text.contains("读写工作目录外的文件"), text);
            assertTrue(text.contains("向外站发送资料") && text.contains("代理或目标网站不一定可达"), text);
            assertTrue(text.contains("本篇论文目录的 private/workspace"), text);
            assertFalse(text.contains("research-workspaces"), text);
            assertTrue(text.contains("跨轮和重启后保留") && text.contains("新账号的主笔可查看已有工作文件"), text);
            assertTrue(text.contains("请勿在材料和工作目录中放入令牌、密钥或私人资料"), text);
            assertFalse(text.contains("临时副本") || text.contains("隔离 Shell") || text.contains("AppContainer"), text);
            assertTrue(text.contains("独立审稿和复核无 Shell") && text.contains("本机正式验收离线进行"), text);
            assertEquals(step <= 6, text.contains("独立复核会收到实验命令、指定脚本、输出和退出码"), text);
            assertEquals(step <= 6, text.contains("这些材料也会保存在本篇研究记录中"), text);
            return text;
        }
    }

    @Test void searchAndCoordinationUseDifferentProvidersWithinStepFive() throws IOException {
        var routes = new ResearchRoutes(List.of(codex, responses));
        String text = preview(2, routes);
        assertTrue(text.startsWith(routes.description()), text);
        assertTrue(text.contains("Shell 命令") && text.contains("结果会发回模型"), text);
        assertTrue(text.contains("本机暂存 Lean 源码") && text.contains("独立复核无本机工具"), text);
        assertTrue(text.contains("公开检索　Responses　第 2 至 3 步、第 5 步独立审稿、第 6 步引用核验及独立补审"), text);
        assertFalse(text.contains("按需检索"), text);
        assertTrue(text.contains("不启用 web_search　" + codex.label() + "　第 4 步形式化、第 5 步协调修稿、第 6 步补审主笔、第 7 步整理经验"), text);
        assertTrue(text.contains("第 2 至 7 步　fixture · high"), text);
        assertFalse(text.contains("第 1"), text);
    }

    @Test void responsesAloneCoversBothKindsOfRequestsWithoutCodex() throws IOException {
        String text = preview(5, null);
        assertFalse(text.contains("Codex"), text);
        assertTrue(text.contains("公开检索　Responses　第 5 步独立审稿、第 6 步引用核验及独立补审"), text);
        assertTrue(text.contains("按需检索　Responses　第 5 步协调修稿、第 6 步补审主笔。可不检索"), text);
        assertTrue(text.contains("不启用 web_search　Responses　修稿后按需回到第 4 步形式化、第 7 步整理经验"), text);
        assertTrue(preview(6, null).contains("按需检索　Responses　第 6 步补审主笔。可不检索"));
        assertTrue(text.contains("第 4 至 7 步　fixture · high"), text);
        assertTrue(preview(7, null).startsWith("Responses 直连　第 7 步整理经验，不启用 web_search"));
    }

    @Test void openingSearchRangeShrinksToTheRemainingSteps() throws IOException {
        assertTrue(preview(1, null).contains("公开检索　Responses　第 1 至 3 步、第 5 步独立审稿"));
        assertTrue(preview(3, null).contains("公开检索　Responses　第 3 步、第 5 步独立审稿"));
        assertTrue(preview(4, null).contains("公开检索　Responses　第 5 步独立审稿"));
    }

    @Test void finalStepOnlyShowsTheRemainingProviderEvenWhenSearchIsUnavailable() throws IOException {
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.CODEX);
        for (var routes : List.of(new ResearchRoutes(List.of(codex)), new ResearchRoutes(List.of(codex, responses)))) {
            String text = preview(7, routes);
            assertTrue(text.startsWith(codex.label() + "　第 7 步整理经验，不启用 web_search"), text);
            assertFalse(text.contains("Responses") || text.contains("无可用通道") || text.contains("第 6") || text.contains("第 4"), text);
        }
    }

    @Test void unavailableSearchIsReportedOnlyForUnfinishedSearchSteps() throws IOException {
        String text = preview(6, new ResearchRoutes(List.of(codex)));
        assertTrue(text.contains("公开检索　无可用通道　第 6 步引用核验及独立补审"), text);
        assertTrue(text.contains("不启用 web_search　" + codex.label() + "　修稿后按需回到第 4 步形式化、第 6 步补审主笔、第 7 步整理经验"), text);
        assertTrue(text.contains("第 4 步　fixture · high"), text);
        assertTrue(text.contains("第 6 至 7 步　fixture · high"), text);
        assertFalse(text.contains("第 5"), text);
    }
}
