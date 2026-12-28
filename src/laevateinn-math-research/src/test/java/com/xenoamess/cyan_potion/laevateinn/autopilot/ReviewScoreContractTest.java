package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ReviewScoreContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SENTENCE = "A singleton tree has no edges.";
    private static final String ISSUE = "请在命题一前明确简单图假设，以排除自环。";

    @ParameterizedTest
    @ValueSource(ints = {5, 6})
    void independentPromptLabelsSurviveFencedReplyAndLocalScoring(int step, @TempDir Path profile) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable", 2).id();
        book.saveDraft(id, "Trees", "Proposition 1. " + SENTENCE);
        var rules = RuleLoader.selected(home, profile);
        var revision = Stage.revisionOf(book, id);
        var digest = rules.snapshot(step, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ResearchRun.start(id, step, 2).dispatch(revision, digest));
        var c = new Stage.Context(book, home, profile, run, 1, 70, revision);
        Stage stage = step == 5 ? new ReviewStage() : new ReferenceStage();
        String format = stage.format(c, true);
        for (String token : List.of("基础·", "已验证贡献·", "score", "at", "reason", "gap", "confidence")) {
            assertTrue(format.contains(token), token);
        }
        String prompt = rules.snapshot(step, RuleLoader.Role.INDEPENDENT).text() + "\n" + StageReply.instruction(format);
        var scores = promptScores(prompt);
        var data = JSON.createObjectNode().put("basis", "R1").put("excerpt", SENTENCE)
                .put("review", "对照文献 R1 第二节逐句核对全文，命题一在简单图下成立。")
                .put("noAdvice", false).put("exhausted", false);
        data.putArray("issues").add(ISSUE);
        data.set("scores", scores);
        var coordination = JSON.createObjectNode().put("clear", false).put("excerpt", SENTENCE)
                .put("impact", "复核命题一，简单图限制影响边数证明。").putNull("replacement");
        coordination.putArray("resolutions");
        if (step == 6) {
            var policy = rules.scoringSnapshot(5, RuleLoader.Role.INDEPENDENT).digest();
            assertTrue(format.contains("reviewRules") && format.contains(policy));
            data.put("reviewRules", policy);
            coordination.put("reviewRules", policy);
        }
        var reply = StageReply.parse("""
                ```json
                {"status":"COMPLETE","summary":"独立审阅结束，命题一需补充假设。","quote":"独立审阅结束",
                 "gaps":["命题一缺少简单图假设。"],"data":%s}
                ```
                """.formatted(data.toPrettyString()));
        var blind = new Stage.Answer(reply.data(), "reader", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                true, reply.meaning(), List.of("https://example.invalid/trees"));
        ReviewStage.checkIndependent(c, blind);
        var main = new Stage.Answer(coordination, "main", false, Instant.EPOCH.plusSeconds(2),
                Instant.EPOCH.plusSeconds(3), false, StepReport.Meaning.COMPLETE, List.of());
        var result = step == 5 ? stage.apply(c, main, blind) : ReviewStage.recheck(c, main, blind);
        assertFalse(result.requiresPlayer(), result.gaps()::toString);
        assertEquals(List.of(StepReport.Check.REVIEW), result.receipts().stream().map(StepReport.Receipt::check).toList());
        var saved = JSON.readTree(book.store().readEvidence(id, result.receipts().getFirst().location()).orElseThrow());
        assertTrue(saved.path("issues").asText().contains(ISSUE));
        var lines = saved.path("scores").asText().lines().toList();
        scores.properties().forEach(entry -> {
            var row = entry.getValue();
            assertTrue(lines.contains(entry.getKey() + "=" + row.get("score").asText()), entry.getKey());
            assertTrue(lines.contains("依据·" + entry.getKey() + "=" + row.get("at").asText()
                    + " · " + row.get("reason").asText() + " · 缺口 " + row.get("gap").asText()
                    + " · 把握度 " + row.get("confidence").asText()), entry.getKey());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.75", "5.5", "\"不适用\""})
    void invalidRequiredScoreStopsBeforeCoordinator(String score, @TempDir Path home) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        book.saveDraft(id, "Trees", SENTENCE);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 3).instruct("boundary", "核对单点树。"));
        var reply = JSON.readTree(ReviewMalformedReplyTest.review(book, id, home, profile, true));
        var row = (ObjectNode) reply.required("data").required("scores").required("基础·数学正确性");
        row.set("score", JSON.readTree(score));
        boolean numeric = row.required("score").isNumber();
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(independent);
                int attempt = sent.size() % 11;
                assertEquals(attempt == 0, search);
                if (attempt > 0) {
                    assertTrue(message.instructions().contains(".score 应为 0 至 5 的半分数值"));
                    assertTrue(message.input().endsWith(reply.toString()));
                }
                sent.add(request);
                return reply.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.invalid/trees") : List.of());
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertFalse(Files.exists(profile.resolve("reviews")));
            assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
            if (numeric) {
                assertEquals(11 * ready.limit(), sent.size());
                assertEquals(ResearchRun.Status.LIMIT, stopped.status());
                assertEquals(ResearchRun.Action.RETRY, stopped.history().getLast().action());
                assertTrue(stopped.gaps().getFirst().contains(".score 应为 0 至 5 的半分数值"));
            } else {
                // The active rubric determines which rows actually allow a non-applicable score.
                assertEquals(1, sent.size());
                assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
                assertEquals(ResearchRun.Action.INTERRUPT, stopped.history().getLast().action());
                assertEquals(List.of("本轮已受理，独立评分表或本版核对码不符，未发协调请求，未采用结果。"), stopped.gaps());
            }
        }
    }

    @Test
    void bothRolesCanRepairWithinOneRoundAndArchiveOnlyTheCorrectedSheet(@TempDir Path home) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 1).id();
        book.saveDraft(id, "Trees", SENTENCE);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 1).instruct("boundary", "核对单点树。"));
        String corrected = ReviewMalformedReplyTest.review(book, id, home, profile, true);
        var blind = JSON.readTree(corrected);
        String correctedData = blind.required("data").toString();
        ((ObjectNode) blind.required("data").required("scores").required("基础·数学正确性")).put("score", "4.5");
        var main = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", "本轮协调复核已完成。").put("quote", "协调复核已完成");
        main.putArray("gaps");
        var data = main.putObject("data").put("clear", true).put("excerpt", SENTENCE).putNull("replacement");
        data.putArray("resolutions");
        String missingImpact = main.toString();
        data.put("impact", "已复核单点树陈述与证明，定义排除自环。");
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                int index = sent.size();
                assertEquals(5, step);
                assertEquals(index < 2, independent);
                assertEquals(index == 0, search);
                assertFalse(sent.contains(request));
                sent.add(request);
                if (index == 0) return blind.toString();
                if (index == 1) {
                    assertTrue(message.input().endsWith(blind.toString()));
                    assertTrue(message.instructions().contains(".score 应为"));
                    return corrected;
                }
                assertTrue(message.input().contains(correctedData));
                assertFalse(message.input().contains(blind.required("data").toString()));
                if (index == 2) return missingImpact;
                assertEquals(3, index);
                assertTrue(message.input().endsWith(missingImpact));
                assertTrue(message.instructions().contains("缺少必填字段 impact"));
                return main.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.invalid/trees") : List.of());
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(4, sent.size());
            assertEquals(1, stopped.used());
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            var report = stopped.history().getLast().report();
            var reviews = report.receipts().stream().filter(r -> r.check() == StepReport.Check.REVIEW).toList();
            assertEquals(1, reviews.size(), stopped.gaps()::toString);
            var receipt = reviews.getFirst();
            String reviewer = "auto-" + UUID.nameUUIDFromBytes(sent.getFirst().toString().getBytes(UTF_8));
            assertEquals("research/reviews/" + reviewer + ".json", receipt.location());
            var saved = JSON.readTree(book.store().readEvidence(id, receipt.location()).orElseThrow());
            assertTrue(saved.required("scores").asText().contains("基础·数学正确性=4.5"));
            try (var files = Files.list(book.store().open(id).directory().resolve("research/reviews"))) {
                assertEquals(List.of(reviewer + ".json"), files.map(p -> p.getFileName().toString()).toList());
            }
        }
    }

    // Reconstruct the keys from the reviewer's instructions, independently of the desktop form.
    private static ObjectNode promptScores(String prompt) throws IOException {
        String header = "--- docs/research/RESEARCH_REVIEW_V2.json ---\n";
        assertTrue(prompt.contains(header));
        var rubric = JSON.readTree(prompt.substring(prompt.indexOf(header) + header.length()));
        var labels = new HashMap<String, String>();
        var scores = JSON.createObjectNode();
        for (var item : rubric.required("foundation")) {
            String label = item.required("label_zh").asText();
            labels.put(item.required("key").asText(), label);
            var row = scores.putObject("基础·" + label).put("score", 1.5).put("at", "首段命题一")
                    .put("reason", "单点边界可核实，但论证依赖隐含假设。").put("gap", "缺简单图限定").put("confidence", "高");
            if (label.equals("研究效率")) {
                row.put("score", "不适用").put("at", "匿名稿全文")
                        .put("reason", "匿名稿未附投入记录。").put("gap", "无耗时数据");
            } else if (label.equals("研究新颖性")) {
                row.put("score", 0).put("reason", "文献 R1 第二节已覆盖这一结果。").put("gap", "未见新条件");
            }
        }
        for (var item : rubric.required("composite")) {
            if (!item.path("score_source").asText().equals("verified_contribution")) continue;
            for (var weight : item.required("weights").properties()) {
                scores.putObject("已验证贡献·" + labels.get(weight.getKey())).put("score", 0).put("at", "命题一与 R1 第二节")
                        .put("reason", "R1 第二节已覆盖命题一的单点情形。").put("gap", "未识别新增结论").put("confidence", "高");
            }
        }
        assertTrue(scores.has("基础·Lean 形式化质量") && scores.has("已验证贡献·研究新颖性"));
        return scores;
    }
}
