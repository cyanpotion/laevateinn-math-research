package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(20)
class SingleDrawNoticeTest {
    private static final String ACCEPTED = """
            data: {"type":"response.created","response":{"id":"fixture"}}

            : private-heartbeat

            : private-heartbeat

            """;
    private static final String INTERRUPTED = "传输中断，本次结果未采用。";
    private static final String PARTIAL = "回复不完整，本次结果未采用。";
    private static final String FALLBACK = "请求未完成，请检查网络和方案授权后重试。";
    @TempDir Path home;
    private final List<Phase> phases = new ArrayList<>();
    private final CountDownLatch heartbeats = new CountDownLatch(2);

    @FunctionalInterface
    private interface Reply {
        String answer(Consumer<String> listener) throws IOException, InterruptedException;
    }

    private record Offline(Reply reply) implements AdvisorService {
        private static final Account LOGIN = new Account("fixture", true);
        @Override public Optional<Account> account() { return Optional.of(LOGIN); }
        @Override public void login() { }
        @Override public boolean logout() { return true; }
        @Override public void close() { }
        @Override public List<Model> models() {
            return List.of(new Model("gpt-6.3-astra", "fixture", List.of("high")));
        }
        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            assertTrue(search);
            assertEquals("high", effort);
            return reply.answer(delta);
        }
    }

    private void check(Reply reply, DrawProblem expected, String text) throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md"]}}
                """);
        Files.writeString(rules.resolve("draw.md"), "Synthetic single draw.");
        var listener = new ResponseActivity() {
            @Override public void activity(Phase phase) {
                phases.add(phase);
                if (phase == Phase.HEARTBEAT) heartbeats.countDown();
            }
            @Override public void accept(String value) { fail("Unexpected public text"); }
        };
        try (var advisor = new Advisor(home, new Offline(reply))) {
            advisor.refreshModels();
            advisor.select("gpt-6.3-astra", "high");
            var notice = assertThrows(Advisor.Notice.class, () -> advisor.draw("one card", listener));
            assertEquals(expected, notice.drawProblem(), phases::toString);
            assertEquals(text, notice.getMessage());
            assertNull(notice.getCause());
            assertEquals(0, notice.getSuppressed().length);
            assertFalse(phases.contains(Phase.COMPLETED));
        }
    }

    @Test void everyLocalProtocolIssueHasADrawCategory() {
        for (var issue : ProtocolIssue.values()) {
            if (issue == ProtocolIssue.UNKNOWN) continue;
            assertFalse(DrawProblem.valueOf(issue.name()).description().isBlank(), issue.name());
        }
    }

    private static Stream<Arguments> streams() {
        return Stream.of(
                arguments(MISSING_COMPLETION, "", INTERRUPTED, 6),
                arguments(TRUNCATED_BODY, "", INTERRUPTED, 6),
                arguments(MALFORMED_JSON, "{\"type\":\"private-malformed\"", INTERRUPTED, 1),
                arguments(CONFLICTING_RESPONSE, """
                        {"type":"response.in_progress","response_id":"private-conflict"}""", INTERRUPTED, 1),
                arguments(CONFLICTING_EVENT, """
                        {"type":"response.failed","response":{"status":"completed","error":{"code":"server_error"}}}""",
                        INTERRUPTED, 1),
                arguments(SEQUENCE_INVALID, """
                        {"type":"response.in_progress","sequence_number":-1}""", INTERRUPTED, 1),
                arguments(INVALID_DELTA, """
                        {"type":"response.output_text.delta","delta":{"private":"text"}}""", PARTIAL, 1),
                arguments(INVALID_TOOL_CALL, """
                        {"type":"response.function_call_arguments.delta","delta":"private-tool"}""", PARTIAL, 1),
                arguments(INVALID_COMPLETION, """
                        {"type":"response.completed","response":{"status":"completed"}}""", PARTIAL, 1),
                arguments(INVALID_STREAM, """
                        {"type":"response.incomplete","response":{"incomplete_details":{"reason":"invalid_delta"}}}""", PARTIAL, 1),
                arguments(INCOMPLETE, """
                        {"type":"response.incomplete","response":{"incomplete_details":{"reason":"private"}}}""", PARTIAL, 1),
                arguments(SEARCH_UNVERIFIED, """
                        {"type":"response.completed","response":{"status":"completed","output":[]}}""",
                        "未确认联网检索完成，本次结果未采用。", 1),
                arguments(NO_ANSWER, """
                        {"type":"response.completed","response":{"status":"completed","output":[{"type":"web_search_call","status":"completed"}]}}""",
                        PARTIAL, 1),
                // A statusless notification leaves the stream open. The subsequent EOF triggers recovery.
                arguments(MISSING_COMPLETION, """
                        {"type":"error","error":{"code":"server_error","message":"private"}}""",
                        INTERRUPTED, 6),
                arguments(UNKNOWN, """
                        {"type":"error","status":500,"error":{"code":"server_error","message":"private"}}""",
                        "服务暂时不可用，请稍后重试。", 1),
                arguments(UNKNOWN, """
                        {"error":{"code":"server_error","message":"private"}}""",
                        "服务暂时不可用，请稍后重试。", 1),
                arguments(UNKNOWN, """
                        {"type":"response.error","response":{"error":{"code":"server_error","message":"private"}}}""",
                        "服务暂时不可用，请稍后重试。", 1),
                arguments(UNKNOWN, """
                        {"type":"response.failed","error":{"code":"server_error","message":"private"}}""",
                        "服务暂时不可用，请稍后重试。", 1),
                arguments(UNKNOWN, """
                        {"type":"response.failed","response":{"error":{"code":"rate_limit_exceeded","message":"private"}}}""",
                        "请求过于频繁，请稍后重试。", 1),
                arguments(UNKNOWN, """
                        {"type":"response.refusal.done","refusal":"private"}""",
                        "模型拒绝了本次请求，已显示的片段未采用。", 1),
                arguments(UNKNOWN, """
                        {"type":"response.failed","response":{"error":{"code":"server_error","message":"private"}}}""",
                        "服务暂时不可用，请稍后重试。", 6),
                arguments(UNKNOWN, """
                        {"type":"response.failed","response":{"error":{"code":"missing_completion","message":"private"}}}""",
                        "本轮自动接续后服务仍返回失败。", 6));
    }

    @ParameterizedTest(name = "{index} {0} · {3} POST")
    @MethodSource("streams")
    void failuresAfterAcceptanceKeepOnlyTheCategoryAndOriginalNotice(DrawProblem expected, String tail, String text,
                                                                     int attempts) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var posts = new AtomicInteger();
        byte[] bytes = (ACCEPTED + (tail.isEmpty() ? "" : "data: " + tail + "\n\n")).getBytes(UTF_8);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.sendResponseHeaders(200, bytes.length + (expected == TRUNCATED_BODY ? 1 : 0));
                exchange.getResponseBody().write(bytes);
                if (expected == TRUNCATED_BODY) {
                    // Disconnect only after the two events reached the caller, never during the handshake.
                    exchange.getResponseBody().flush();
                    heartbeats.await(3, TimeUnit.SECONDS);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            check(delta -> client.respondWithSearch("fixture", "gpt-6.3-astra", "high", "rules", "one card",
                    delta).text(), expected, text);
            assertEquals(attempts, posts.get());
            assertEquals(attempts - 1, phases.stream().filter(phase -> phase == Phase.RETRYING).count());
            assertTrue(phases.contains(Phase.ACCEPTED));
            assertEquals(2L * attempts, phases.stream().filter(phase -> phase == Phase.HEARTBEAT).count());
        } finally {
            server.stop(0);
        }
    }

    private static Stream<Arguments> connectionFailures() {
        return Stream.of(arguments(TIMEOUT, new HttpTimeoutException("private")),
                arguments(CONNECTION, new ConnectException("private")),
                arguments(UNKNOWN, new IOException("missing_completion private")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("connectionFailures")
    void connectionProblemsUseTypesOnly(DrawProblem expected, IOException error) throws Exception {
        check(ignored -> { throw error; }, expected, FALLBACK);
    }

    @Test void unreadableTextAndUnclassifiedNoticesKeepTheirOriginalMessages() throws Exception {
        check(ignored -> "\u200b", NO_ANSWER, "未取得可读的回复，本轮结果未采用。");
        assertEquals(UNKNOWN, new Advisor.Notice("原提示").drawProblem());
    }
}
