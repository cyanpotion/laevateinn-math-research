package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class CodexServiceActivityTest {
    @TempDir Path home;
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"answer"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String ROUTE = """
            {"method":"model/rerouted","params":{"threadId":"T","turnId":"A","fromModel":"gpt-6.3-astra","toModel":"gpt-5.4","reason":"highRiskCyberActivity"}}
            """;
    private static final String GATEWAY = """
            {"method":"account/gatewayOAuth/changed","params":{"loginId":"private","providerId":"private","status":"started","authUrl":"https://private.invalid","error":"private"}}
            """;
    private static final String METER = """
            {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","spendControlReached":true,"rateLimitReachedType":"workspace_member_credits_depleted"}}}
            """;
    private final List<String> events = new ArrayList<>();
    private final List<String> text = new ArrayList<>();
    private final ResponseActivity observer = new ResponseActivity() {
        @Override public void activity(Phase phase) { }
        @Override public void accept(String value) { text.add(value); }
        @Override public void chatActivity(String action, String detail) {
            assertEquals("Codex", action);
            events.add(detail);
        }
    };

    private CodexAppServer.Completion collect(String frames) throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            pipe.send(frames);
            return server.awaitCompletion(Duration.ofSeconds(5), observer);
        }
    }

    @Test void modelChangesAndRecoveryArePublicOnlyForThisTurn() throws Exception {
        var result = collect(ROUTE.replace("\"T\"", "\"other\"") + ROUTE.replace("\"A\"", "\"old\"") + ROUTE
                + ROUTE.replace("gpt-5.4", "gpt-private").replace("highRiskCyberActivity", "private")
                + """
                {"method":"model/verification","params":{"threadId":"T","turnId":"A","verifications":["trustedAccessForCyber","private"]}}
                {"method":"model/safetyBuffering/updated","params":{"threadId":"T","turnId":"A","showBufferingUi":true,"reasons":["private"],"useCases":["private"]}}
                {"method":"model/safetyBuffering/updated","params":{"threadId":"T","turnId":"A","showBufferingUi":"true"}}
                {"method":"model/safetyBuffering/updated","params":{"threadId":"T","turnId":"A","showBufferingUi":false}}
                {"method":"modelProvider/authRecoveryStarted","params":{"threadId":"T","turnId":"A","provider":"private","message":"Bearer private"}}
                {"method":"modelProvider/authRecoveryCompleted","params":{"threadId":"T","turnId":"A","provider":"private","message":"private"}}
                {"method":"thread/sample/textDelta","params":{"requestId":2,"delta":"private"}}
                """ + FINAL);
        assertEquals("answer", result.text());
        assertEquals(List.of("answer"), text);
        assertEquals(List.of("安全检查已将本轮转到其他模型 · gpt-6.3-astra → gpt-5.4", "服务已改用其他模型",
                "服务提示需进行网络安全访问验证", "服务正在缓冲回复以完成安全检查", "服务已结束安全缓冲",
                "模型服务正在恢复授权", "模型服务已结束授权恢复流程"), events);
        assertEquals(-1, result.inputTokens());
        assertTrue(result.searchSources().isEmpty());
    }

    @Test void sampleFragmentsAndLoginDetailsNeverEnterTheEventQueue() throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe)) {
            pipe.send("""
                    {"method":"thread/sample/textDelta","params":{"requestId":"a","delta":"private"}}
                    """ + GATEWAY);
            var frame = rpc.event(TimeUnit.SECONDS.toNanos(2));
            assertEquals("account/gatewayOAuth/changed", frame.body().path("method").textValue());
            assertFalse(frame.body().toString().contains("private"));
        }
    }

    @Test void accountChangesDoNotAuthorizeAnotherMeterOrAbortSubscriptionWork() throws Exception {
        var result = collect(GATEWAY + GATEWAY.replace("started", "failed") + GATEWAY.replace("started", "notReady")
                + """
                {"method":"account/updated","params":{"authMode":"chatgpt","reason":"workspaceRoutingReady"}}
                """ + METER + """
                {"method":"account/updated","params":{"authMode":null,"planType":null}}
                {"method":"account/updated","params":{"authMode":"chatgptAuthTokens","planType":"private"}}
                {"method":"account/login/completed","params":{"success":true,"loginId":"private"}}
                {"method":"account/login/completed","params":{"success":false,"error":"private"}}
                {"method":"account/login/completed","params":{"threadId":"other","success":true}}
                """ + GATEWAY.replace("started", "succeeded") + METER + FINAL);
        assertTrue(result.successful());
        assertEquals(List.of("网关已开始授权，游戏不会打开登录链接", "网关授权未成功", "网关授权尚未就绪",
                "原生工作区路由已就绪", "服务提示已触发消费控制", "工作区成员的点数已用尽",
                "原生账号已退出，游戏授权保持不变", "原生账号状态已变化，游戏授权保持不变", "原生登录已完成，游戏账号保持不变",
                "原生登录未成功，请核对账号", "网关授权已完成"), events);
    }

    @Test void aMeterObserverSeesOnlyTheAuthorizedWindows() throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            var seen = new ArrayList<String>();
            server.observeRateLimits(params -> seen.add(params.toString()));
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            String meter = """
                    {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","limitName":"private",\
                    "primary":{"usedPercent":12,"windowDurationMins":300,"extra":"private"},"credits":{"balance":"private"}}}}
                    """;
            pipe.send(meter + meter.replace("codex", "other") + """
                    {"method":"account/login/completed","params":{"success":true,"loginId":"private"}}
                    """ + meter + FINAL);
            assertTrue(server.awaitCompletion(Duration.ofSeconds(5), observer).successful());
            assertEquals(1, seen.size());
            assertTrue(seen.getFirst().contains("usedPercent"));
            assertFalse(seen.getFirst().contains("private"));
        }
    }

    @Test void anIsolatedPlanProviderNeverHandsOutCredentialsOrInventsProof() throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            pipe.send("""
                    {"id":7,"method":"account/chatgptAuthTokens/refresh","params":{"previousAccountId":"private","reason":"unauthorized"}}
                    {"id":"7","method":"attestation/generate","params":{}}
                    {"id":{"token":"private"},"method":"attestation/generate","params":{}}
                    """ + FINAL);
            assertTrue(server.awaitCompletion(Duration.ofSeconds(5), observer).successful());
            var refresh = pipe.sent(2);
            var proof = pipe.sent(3);
            assertEquals(7, refresh.path("id").intValue());
            assertEquals("7", proof.path("id").textValue());
            assertEquals("External credential refresh unavailable for this connection", refresh.at("/error/message").textValue());
            assertEquals("Client attestation unavailable", proof.at("/error/message").textValue());
            assertTrue(pipe.sent(4).path("id").isNull());
            for (var frame : List.of(refresh, proof, pipe.sent(4))) {
                assertTrue(frame.has("error"));
                assertFalse(frame.has("result"));
                assertFalse(frame.toString().contains("private"));
            }
            assertTrue(events.contains("本环境无法提供客户端证明，部分服务可能受限"));
            assertTrue(events.contains("本连接不托管外部令牌，请在游戏中核对账号"));
        }
    }

    @Test void theLastRequestAndWindowAreNotTheRunningBill() throws Exception {
        String counts = """
                {"inputTokens":13,"outputTokens":5,"cachedInputTokens":2,"cacheWriteInputTokens":1,"reasoningOutputTokens":2,"totalTokens":18}""";
        String report = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"last":%s,"total":%s,"modelContextWindow":272000}}}
                """.formatted(counts, counts);
        var result = collect(report.replace("\"T\"", "\"other\"") + report + report + FINAL);
        assertEquals(List.of("最近一次请求用量 / 模型上下文窗口 · 18 / 272000"), events);
        assertEquals(13, result.inputTokens());
        assertEquals(5, result.outputTokens());
        events.clear();
        assertEquals(-1, collect(report.replace("272000", "-1") + FINAL).inputTokens());
        assertTrue(events.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"sessionBudgetExceeded,SESSION_BUDGET,会话", "usageLimitExceeded,USAGE_LIMIT,用量",
            "apiKeySpendLimitExceeded,API_KEY_SPEND_LIMIT,密钥", "projectSpendLimitExceeded,PROJECT_SPEND_LIMIT,项目",
            "organizationSpendLimitExceeded,ORGANIZATION_SPEND_LIMIT,组织", "gatewaySpendLimitExceeded,GATEWAY_SPEND_LIMIT,网关",
            "rateLimitExceeded,RATE_LIMIT,频繁", "modelNotFound,MODEL,模型", "unauthorized,AUTHORIZATION,授权"})
    void structuredLimitsExplainFailureWithoutAcceptingWork(String error, FailureKind kind, String label) throws Exception {
        checkFailure("\"" + error + "\"", kind, label);
    }

    @ParameterizedTest
    @CsvSource({"103,FAILED,临时状态", "204,FAILED,成功状态", "302,FAILED,重定向", "401,AUTHORIZATION,授权",
            "403,RESTRICTED,权限", "422,FAILED,拒绝", "429,RATE_LIMIT,频繁", "503,TEMPORARY,暂时不可用"})
    void httpErrorsDisplayOnlyTheStatusAndItsCategory(int status, FailureKind kind, String label) throws Exception {
        checkFailure("{\"responseStreamConnectionFailed\":{\"httpStatusCode\":" + status + "}}", kind, label);
        assertTrue(events.getFirst().endsWith("HTTP " + status));
    }

    private void checkFailure(String info, FailureKind kind, String label) throws Exception {
        var result = collect("""
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],"error":{"message":"private","codexErrorInfo":%s}}}}
                """.formatted(info));
        assertEquals(kind, result.failureKind());
        assertTrue(text.isEmpty());
        assertFalse(result.acceptedBeforeFailure());
        assertEquals(1, events.size());
        assertTrue(events.getFirst().contains(label));
        assertFalse(events.getFirst().contains("private"));
    }
}
