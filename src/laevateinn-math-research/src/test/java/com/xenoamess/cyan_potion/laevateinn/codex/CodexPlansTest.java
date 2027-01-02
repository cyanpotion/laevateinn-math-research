package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

final class CodexPlansTest {
    private static final String STEPS = """
            {"method":"turn/plan/updated","params":{"threadId":"T","turnId":"A","explanation":"Proof","plan":[{"step":"Read","status":"completed"},{"step":"Check","status":"inProgress"},{"step":"Write","status":"pending"}]}}
            """;
    private static final String ITEM = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"plan","id":"p","text":"Revised plan"}}}
            """;
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":"final_answer","text":"done"}}}
            """;
    private static final String DONE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String SNAPSHOT = DONE.replace("[]", """
            [{"type":"plan","id":"p","text":"Revised plan"},{"type":"enteredReviewMode","id":"i","review":"private"},{"type":"exitedReviewMode","id":"o","review":"private"}]""");
    private static final String RETRY = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true,"error":{"message":"private"}}}
            """;
    @TempDir Path home;
    private final List<CodexQuestions.Card> inbox = new ArrayList<>();
    private final List<String> activity = new ArrayList<>(), answer = new ArrayList<>();
    private final ResponseActivity display = new ResponseActivity() {
        @Override public void activity(Phase phase) {}
        @Override public void accept(String value) { answer.add(value); }
        @Override public void chatActivity(String key, String detail) { activity.add(key + "/" + detail); }
    };

    private CodexAppServer.Completion chat(String frames) throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.questions(inbox::add, CodexQuestions.Send::run);
            server.startChatThread("chosen", "Chat.", 0, 0);
            assertTrue(pipe.sent(0).at("/params/config/tools.update_plan.enabled").asBoolean());
            assertEquals("never", pipe.sent(0).at("/params/approvalPolicy").asText());
            server.startTurn("Question", "high");
            pipe.send(frames);
            var result = server.awaitCompletion(Duration.ofSeconds(5), display);
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            return result;
        }
    }

    @Test void previewIsSupersededAndOnlyOneLocalCardSurvivesTheSnapshot() throws Exception {
        var result = chat(STEPS + STEPS + """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"plan","id":"p","text":""}}}
                {"method":"item/plan/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"First"}}
                {"method":"item/plan/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":" draft\\nBear"}}
                {"method":"item/plan/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"er private\\nunfinished"}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"enteredReviewMode","id":"i","review":"private"}}}
                """ + ITEM + ITEM + FINAL + SNAPSHOT);
        assertEquals("done", result.text());
        assertEquals(List.of("done"), answer);
        assertEquals(List.of("Codex/计划进度 · 1/3\nProof\n[x] Read\n[>] Check\n[ ] Write", "Codex/正在拟订计划",
                "Codex/计划草稿 · First draft", "Codex/进入审阅", "Codex/拟议计划 · Revised plan", "Codex/退出审阅"), activity);
        assertEquals(1, inbox.size());
        var plan = inbox.getFirst();
        assertTrue(plan.plan());
        assertFalse(plan.async() || plan.blocking());
        assertTrue(plan.questions().isEmpty());
        assertEquals("Revised plan", plan.notice());
        assertFalse(plan.toString().contains("Revised"));
        assertFalse(plan.submit(List.of()));
        assertFalse(plan.submit(List.of("accept")));
        assertThrows(IllegalStateException.class, () -> plan.followUp(List.of("accept")));
    }

    @Test void planOnlyIsNeverAnAnswerAndProgressAloneIsNotAnApproval() throws Exception {
        assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, chat(SNAPSHOT).failureKind());
        assertTrue(answer.isEmpty());
        assertEquals(1, inbox.size());
        inbox.clear();
        assertTrue(chat(STEPS + STEPS.replace("inProgress", "completed").replace("pending", "completed")
                + FINAL + DONE).successful());
        assertTrue(inbox.isEmpty());
        assertTrue(chat(STEPS + FINAL + DONE).successful());
        assertEquals("Proof\n[x] Read\n[>] Check\n[ ] Write", inbox.getFirst().notice());
    }

    @Test void ignoreOldScopesIncompleteTurnsAndPrivatePlans() throws Exception {
        for (String events : List.of(STEPS.replace("\"T\"", "\"wrong\"") + ITEM.replace("\"A\"", "\"wrong\"")
                        + FINAL + DONE,
                ITEM + RETRY + FINAL + SNAPSHOT,
                ITEM + FINAL + SNAPSHOT.replace("Revised plan", "Changed"),
                ITEM + FINAL + SNAPSHOT.replace("\"text\"", "\"moderation\":{\"moderated\":true},\"text\""),
                STEPS.replace("Proof", "Bearer private") + FINAL + DONE,
                ITEM + DONE.replace("completed\",\"items", "failed\",\"items"),
                ITEM + DONE.replace("completed\",\"items", "interrupted\",\"items"),
                STEPS + ITEM.replace("Revised plan", "Bearer private") + FINAL + DONE,
                STEPS + ITEM.replace("\"text\"", "\"moderation\":{\"moderated\":true},\"text\"") + FINAL + DONE,
                STEPS + ITEM.replace("Revised plan", "C:/private/doc") + FINAL + DONE,
                STEPS + ITEM.replace("Revised plan", "<<<DRAFT>>>private") + FINAL + DONE,
                STEPS + STEPS.replace("inProgress", "private") + FINAL + DONE,
                """
                {"method":"item/plan/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"unfinished"}}
                """ + FINAL + DONE)) {
            chat(events);
            assertTrue(inbox.isEmpty());
            assertFalse(activity.toString().contains("private"));
        }
    }

    @Test void warningsAndDiffContainOnlyPublicLocationsAndCounts() throws Exception {
        String patch = """
                {"method":"turn/diff/updated","params":{"threadId":"T","turnId":"A","diff":"diff --git a/private b/private\\n--- a/private\\n+++ b/private\\n@@ -3 +4,2 @@ private\\n-private\\n+private\\n+private\\n"}}
                """;
        assertTrue(chat(patch + patch + """
                {"method":"turn/diff/updated","params":{"threadId":"T","turnId":"A","diff":""}}
                {"method":"configWarning","params":{"summary":"private","details":"private","path":"C:/private","range":{"start":{"line":22,"column":9}}}}
                {"method":"deprecationNotice","params":{"summary":"Full-history hydration is deprecated for paginated threads","details":"private"}}
                {"method":"warning","params":{"threadId":"wrong","message":"private"}}
                {"method":"warning","params":{"threadId":"T","message":"private"}}
                {"method":"warning","params":{"threadId":null,"message":"private"}}
                {"method":"turn/moderationMetadata","params":{"threadId":"T","turnId":"A","metadata":{"private":"private"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","content":["private"]}}}
                {"method":"item/reasoning/textDelta","params":{"threadId":"T","turnId":"A","itemId":"r","delta":"private","summaryIndex":0}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","delta":"Public.","summaryIndex":0}}
                {"method":"item/reasoning/summaryPartAdded","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":1}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","content":["private"],"summary":["Public.","{\\\"diagnostics\\\":\\\"private\\\"}","\\\\author{private}"]}}}
                """ + FINAL + DONE).successful());
        assertEquals(List.of("Codex/本轮文件变更 · #1  +2  −1\n#1  L3 → L4", "Codex/本轮无差异",
                "Codex/配置警告 · L22 C9", "Codex/完整历史读取方式已弃用", "Codex/当前会话有警告",
                "Codex/本地服务有警告", "Codex/本轮审核信息已更新", "公开摘要/Public."), activity);
        assertTrue(inbox.isEmpty());
        assertEquals(List.of("done"), answer);
    }

    @Test void startupWarningsRemainVisibleAndPlansRespectSteersAndRevocation() throws Exception {
        try (var pipe = new SyntheticCodexPipe()) {
            pipe.send("""
                    {"method":"configWarning","params":{"summary":"Invalid configuration; using defaults.","path":"private"}}
                    """ + ITEM);
            try (var server = pipe.open(home, "")) {
                server.questions(inbox::add, CodexQuestions.Send::run);
                server.startChatThread("chosen", "Chat.", 0, 0);
                server.startTurn("Question", "high");
                pipe.send(STEPS + """
                        {"id":3,"result":{"turnId":"A"}}
                        """ + FINAL + SNAPSHOT);
                server.steer("New direction");
                assertTrue(server.awaitCompletion(Duration.ofSeconds(5), display).successful());
                assertTrue(inbox.isEmpty());
                assertTrue(activity.contains("Codex/配置无效，已改用默认值"));
            }
        }
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.questions(inbox::add, send -> { throw new IOException(); });
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            pipe.send(ITEM + FINAL + DONE);
            assertTrue(server.awaitCompletion(Duration.ofSeconds(5), display).successful());
            assertTrue(inbox.isEmpty());
        }
    }

    @Test void independentReviewHasNoProposalOrInteractiveConfiguration() throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.enableResearchTools(ResearchTools.reviewEvidence(Map.of("article.txt", "anonymous"), () -> true));
            server.questions(inbox::add, CodexQuestions.Send::run);
            server.startRoundThread("chosen", "Review.");
            assertFalse(pipe.sent(0).at("/params/config/tools.update_plan.enabled").asBoolean());
            server.startTurn("Review.", "high");
            pipe.send(STEPS + ITEM + FINAL + SNAPSHOT);
            assertTrue(server.awaitCompletion(Duration.ofSeconds(5), display).successful());
            assertTrue(inbox.isEmpty());
            assertTrue(activity.isEmpty());
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void bundledCliPublishesAnUpdatePlanWithoutAnApprovalRpc() throws Exception {
        var requests = new ConcurrentLinkedQueue<String>();
        var json = new ObjectMapper();
        CodexRoundProbeTest.runLocal(home, exchange -> {
            try (exchange) {
                requests.add(json.readTree(exchange.getRequestBody()).toString());
                int count = requests.size();
                var item = json.createObjectNode();
                if (count == 1) {
                    item.put("type", "function_call").put("call_id", "plan-call").put("name", "update_plan")
                            .put("arguments", "{\"plan\":[{\"step\":\"Verify calculation\",\"status\":\"in_progress\"}]}");
                } else {
                    item.put("type", "message").put("id", "done").put("role", "assistant").put("phase", "final_answer");
                    item.putArray("content").addObject().put("type", "output_text").put("text", "done");
                }
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                        data: {"type":"response.output_item.done","output_index":0,"item":%s}

                        data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                        """.formatted(count, item, count));
            }
        }, server -> {
            server.questions(inbox::add, CodexQuestions.Send::run);
            server.startChatThread("gpt-5.4", "Local progress test.", 0, 0);
            server.startTurn("Plan.", "high");
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(15), display).text());
        });
        assertEquals(2, requests.size());
        assertTrue(requests.remove().contains("update_plan"));
        assertEquals(1, inbox.size());
        assertEquals("[>] Verify calculation", inbox.getFirst().notice());
        assertTrue(activity.stream().anyMatch(value -> value.contains("0/1\n[>] Verify calculation")));
    }
}
