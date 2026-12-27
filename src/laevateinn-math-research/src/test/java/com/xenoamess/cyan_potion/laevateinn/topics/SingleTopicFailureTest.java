package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SingleTopicFailureTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final String TOOL = "analysis/review_topics.py";
    private static final String PRIVATE = "PRIVATE-SYNTHETIC";
    private static final String RAW_EVENT = "RAW-EVENT-SYNTHETIC";
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();
    private final AtomicBoolean denyNextCheck = new AtomicBoolean();
    private final AtomicInteger sent = new AtomicInteger();

    private TopicDraw plan(Path rules, TopicDraw.Search search) throws IOException {
        return new TopicDraw(new TopicPool(profile, rules), owner, profile.resolve("shelf"), 1, PRIVATE,
                Map.of(), List::of, () -> !denyNextCheck.getAndSet(false), request -> {
                    sent.incrementAndGet();
                    return search.draw(request);
                }, 2);
    }

    private TopicDraw.Result assertStopped(Path rules, TopicDraw.Search search, String diagnostic) throws IOException {
        var draw = plan(rules, search);
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(draw.requestId().toString(), result.batch().id());
        assertEquals(1, result.batch().deficit());
        assertEquals(1, sent.get(), result::message);
        assertTrue(result.message().startsWith("本次没有完整审核记录。"), result::message);
        assertTrue(result.message().contains(diagnostic), result::message);
        assertTrue(result.message().contains("已停止"));
        assertFalse(result.message().contains(PRIVATE));
        assertFalse(result.message().contains(profile.toString()));
        assertFalse(result.message().contains(owner.toString()));
        assertUnconfirmed(rules, draw);
        return result;
    }

    private void assertUnconfirmed(Path rules, TopicDraw draw) throws IOException {
        var file = profile.resolve("topics/pool.json");
        byte[] before = Files.readAllBytes(file);
        var draws = new JsonMapper().readTree(before).path("draws");
        assertEquals(1, draws.size());
        var stored = draws.elements().next();
        assertEquals(draw.requestId().toString(), stored.path("id").textValue());
        assertEquals(1, stored.path("turns").size());
        assertEquals("", stored.path("turns").get(0).path("batch").textValue());
        assertThrows(IOException.class, () -> draw.run(draw.preview(), ignored -> {}));

        var reopened = new TopicPool(profile, rules);
        assertTrue(reopened.batches().isEmpty());
        assertTrue(reopened.cards().isEmpty());
        var next = plan(rules, request -> fail("Only a fresh confirmation may send"));
        assertEquals(draw.requestId(), next.unfinishedRequest().orElseThrow());
        assertNotEquals(draw.requestId(), next.requestId());
        assertFalse(next.preview().contains(draw.requestId().toString()));
        assertFalse(next.preview().contains(RAW_EVENT));
        assertFalse(next.preview().contains(owner.toString()));
        assertFalse(next.preview().contains(profile.toString()));
        assertTrue(next.preview().startsWith("请求编号 " + next.requestId() + "\n"));
        assertTrue(next.preview().contains("\"requestId\":\"" + next.requestId() + "\""));
        assertTrue(next.preview().contains("上次请求可能已送达，未取得完整审核记录"));
        assertTrue(next.preview().contains("目标 1 张，仅发起 1 次检索"));
        assertThrows(IOException.class, () -> next.run(draw.preview(), ignored -> {}));
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(1, sent.get());
    }

    @ParameterizedTest
    @CsvSource({
            "MISSING_COMPLETION, 未收到完成信号",
            "MALFORMED_JSON, 事件数据不是有效的 JSON",
            "CONFLICTING_RESPONSE, 响应编号无效或前后不一致",
            "SEQUENCE_GAP, 事件序号不连续",
            "INVALID_TOOL_CALL, 工具调用记录异常"
    })
    void typedErrorsShowTheSafeReasonAndNeverTheExceptionText(TopicDraw.DrawProblem problem, String diagnostic)
            throws IOException {
        class ProtocolFailure extends IOException implements TopicDraw.SearchNotice {
            ProtocolFailure() { super(TopicDraw.DrawProblem.TIMEOUT.description() + RAW_EVENT + PRIVATE + owner + profile); }
            @Override public TopicDraw.DrawProblem drawProblem() { return problem; }
        }
        var result = assertStopped(RULES, request -> { throw new ProtocolFailure(); }, diagnostic + "。本轮未确认");
        assertEquals(new TopicDraw.Stop(TopicDraw.Stage.SEARCH, problem), result.stop());
        assertFalse(result.message().contains(TopicDraw.DrawProblem.TIMEOUT.description()));
        assertFalse(result.message().contains(RAW_EVENT));
    }

    @Test void searchErrorsCannotInjectUntrustedReasonsOrExposeRequestDetails() throws IOException {
        assertStopped(RULES, request -> {
            throw new IOException("返回格式未通过 " + owner + " " + profile + " " + request);
        }, "检索连接失败");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "PRIVATE-SYNTHETIC {",
            "{\"cutoff\":\"2025-02-30\",\"candidates\":[]}",
            "{\"cutoff\":\"2025-01-01\",\"candidates\":\"PRIVATE-SYNTHETIC\"}",
            "{\"cutoff\":\"2025-01-01\",\"candidates\":[]}\n{}"
    })
    void malformedOrInvalidReturnedDataIsNotAConnectionFailure(String reply) throws IOException {
        assertStopped(RULES, request -> reply, "返回格式未通过。本轮未确认");
    }

    @Test void changedAuthorizationTakesPrecedenceOverSearchErrors() throws IOException {
        assertStopped(RULES, request -> {
            denyNextCheck.set(true);
            throw new IOException(PRIVATE);
        }, "账号或授权已变化");
    }

    @Test void aFailedGrantCheckRemainsTheReasonEvenIfTheLoginImmediatelyRecovers() throws IOException {
        assertStopped(RULES, request -> {
            denyNextCheck.set(true);
            return PRIVATE;
        }, "账号或授权已变化");
    }

    @Test void interruptingTheSearchKeepsTheReservationWithoutReportingAConnectionFailure() throws IOException {
        var draw = plan(RULES, request -> { throw new InterruptedException(PRIVATE); });
        try {
            var result = draw.run(draw.preview(), ignored -> {});
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(draw.requestId().toString(), result.batch().id());
            assertEquals("本次没有完整审核记录。已取消。", result.message());
            assertFalse(result.message().contains(PRIVATE));
        } finally {
            Thread.interrupted();
        }
        assertUnconfirmed(RULES, draw);
    }

    @Test void unreadableLocalProgressStopsBeforeSearchAndKeepsTheOriginalRecord() throws IOException {
        var draw = plan(RULES, request -> fail("The reservation was not saved"));
        var file = profile.resolve("topics/pool.json");
        var result = draw.run(draw.preview(), ignored -> assertDoesNotThrow(() -> Files.writeString(file, PRIVATE)));
        assertTrue(result.message().contains("本机进度"), result::message);
        assertTrue(result.message().contains("未发起检索"));
        assertFalse(result.message().contains(PRIVATE));
        assertEquals(0, sent.get());
        assertEquals(PRIVATE, Files.readString(file));
    }

    private Path copyRules() throws IOException {
        var root = Files.createDirectory(profile.resolve(PRIVATE));
        Files.createDirectory(root.resolve("analysis"));
        Files.copy(RULES.resolve(TOOL), root.resolve(TOOL));
        Files.writeString(root.resolve("step.md"), "Synthetic topic selection");
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["step.md","analysis/review_topics.py"]}}
                """);
        return root;
    }

    @Test void unavailableLocalToolStopsBeforeReservingTheFirstSearch() throws IOException {
        var rules = copyRules();
        var draw = plan(rules, request -> fail("An unavailable reviewer must block the search"));
        Files.writeString(rules.resolve(TOOL), "# " + PRIVATE);
        var result = draw.run(draw.preview(), ignored -> {});
        assertTrue(result.message().contains("内置评分器"), result::message);
        assertTrue(result.message().contains("未发起检索"));
        assertTrue(result.message().contains("重新预览"));
        assertFalse(result.message().contains(PRIVATE));
        assertEquals(0, sent.get());
        assertFalse(Files.exists(profile.resolve("topics/pool.json")));
    }

    @Test void toolBecomingUnavailableAfterTheSearchKeepsTheUnconfirmedReservation() throws IOException {
        var rules = copyRules();
        assertStopped(rules, request -> {
            Files.writeString(rules.resolve(TOOL), "# " + PRIVATE);
            return """
                    {"cutoff":"2025-01-01","candidates":[{
                      "title":"Paths","question":"How long is this path?","field":"图论",
                      "source":"https://example.org/paths","evidence":"第 2 节","overlap":"clear",
                      "points":[4,4,4,4,4,4,4,4],"confidence":"中","decision":"未入选",
                      "reason":"需复核","condition":"核对推广"
                    }]}
                    """;
        }, "本机审核未完成");
    }
}
