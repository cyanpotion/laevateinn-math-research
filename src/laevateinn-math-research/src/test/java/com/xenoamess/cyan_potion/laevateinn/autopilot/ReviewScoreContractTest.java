package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
    @ValueSource(ints = {5, 6})
    void unfinishedReviewWithoutScoresGetsAnotherSearchInsteadOfAFormatRepair(int task, @TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 2).id();
        book.saveDraft(id, "Trees", SENTENCE);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, task, 2).instruct("boundary", "核对单点树。"));
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(task, step);
                assertTrue(independent && search);
                assertFalse(sent.contains(request));
                assertFalse(message.input().contains("PRIVATE_PROGRESS"));
                sent.add(request);
                return """
                        {"status":"INCOMPLETE","summary":"尚需核查 PRIVATE_PROGRESS","quote":"尚需核查",
                         "gaps":["尚需核查"],"data":{}}
                        """;
            }
        };
        Stage stage = task == 5 ? new ReviewStage() : new ReferenceStage();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(task, stage), ignored -> { })) {
            var run = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(2, sent.size());
            assertEquals(task, run.step());
            assertEquals(ResearchRun.Status.LIMIT, run.status());
            assertEquals(2, run.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY).count());
            for (var event : run.history()) {
                if (event.action() != ResearchRun.Action.RETRY) continue;
                assertEquals(List.of(ResearchPilot.INDEPENDENT_INCOMPLETE), event.report().localGaps());
                assertTrue(event.report().receipts().isEmpty());
            }
            assertFalse(Files.exists(profile.resolve("reviews")));
        }
    }

    @ParameterizedTest
    @CsvSource({"5,4.75", "5,5.5", "5,'\"不适用\"'", "6,'\"不适用\"'"})
    void invalidRequiredScoreRetriesOnlyTheIndependentReview(int task, String score, @TempDir Path home) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        book.saveDraft(id, "Trees", SENTENCE);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, task, 3).instruct("boundary", "核对单点树。"));
        var reply = JSON.readTree(ReviewMalformedReplyTest.review(book, id, home, profile, true));
        if (task == 6) ((ObjectNode) reply.required("data")).put("reviewRules",
                RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.INDEPENDENT).digest());
        var row = (ObjectNode) reply.required("data").required("scores").required("基础·数学正确性");
        row.set("score", JSON.readTree(score));
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(task, step);
                assertTrue(independent);
                int attempt = sent.size() % 11;
                assertEquals(attempt == 0, search);
                if (attempt > 0) {
                    assertTrue(message.instructions().contains("第 " + attempt + " 次修正"));
                    assertTrue(message.instructions().contains(".score 应为 0 至 5 的半分数值"));
                    assertTrue(message.input().endsWith(reply.toString()));
                }
                assertFalse(sent.contains(request));
                sent.add(request);
                return reply.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.invalid/trees") : List.of());
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence) {
                assertNotEquals(6, step, "不得把失败的独立补审表记入下一轮协调请求的历史。");
            }
        };
        Stage stage = task == 5 ? new ReviewStage() : new ReferenceStage();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(task, stage), ignored -> { })) {
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertFalse(Files.exists(profile.resolve("reviews")));
            assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
            assertEquals(11 * ready.limit(), sent.size());
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            assertEquals(ready.limit(), stopped.used());
            assertEquals(task, stopped.step());
            assertEquals(ready.limit(), stopped.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY).count());
            assertEquals(ResearchRun.Action.RETRY, stopped.history().getLast().action());
            assertTrue(stopped.gaps().getFirst().contains(".score 应为 0 至 5 的半分数值"));
        }
    }

    @ParameterizedTest
    @CsvSource({"5,4.5", "5,不适用", "5,错标签", "6,不适用", "5,错摘录", "6,错摘录",
            "5,错核对码", "6,错核对码", "6,错规范"})
    void bothRolesCanRepairWithinOneRoundAndArchiveOnlyTheCorrectedSheet(int task, String invalid,
                                                                        @TempDir Path home) throws Exception {
        boolean wrongBasis = invalid.equals("错核对码");
        boolean wrongRules = invalid.equals("错规范");
        boolean article = task == 6 || wrongBasis;
        if (article) assumeTrue(TexCompiler.available(), "Edition-bound review requires a compiled article");
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 1).id();
        if (!article) book.saveDraft(id, "Trees", SENTENCE);
        else book.saveArticle(id, 0, "Trees", "# Introduction\n" + AuditJourneyTest.FIRST + "\n\n# Boundary case\n"
                + SENTENCE + "\n\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, task, 1).instruct("boundary", "核对单点树。"));
        var blind = JSON.readTree(ReviewMalformedReplyTest.review(book, id, home, profile, true));
        var review = (ObjectNode) blind.required("data");
        ((ObjectNode) review.at("/scores/基础·研究效率")).put("score", "不适用");
        var main = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", "本轮协调复核已完成。").put("quote", "协调复核已完成");
        main.putArray("gaps");
        var data = main.putObject("data").put("clear", true).put("excerpt", SENTENCE).putNull("replacement");
        data.putArray("resolutions");
        if (article) {
            var context = new Stage.Context(book, home, profile, ready, 1, 70, revision);
            review.put("basis", ReviewBasis.read(context).orElseThrow().receiptId());
        }
        if (task == 6) {
            var policy = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.INDEPENDENT).digest();
            review.put("reviewRules", policy);
            data.put("reviewRules", policy);
        }
        String corrected = blind.toString();
        String correctedData = review.toString();
        boolean wrongLabel = invalid.equals("错标签");
        boolean wrongExcerpt = invalid.equals("错摘录");
        if (wrongBasis) {
            review.put("basis", "EXT1-" + "1".repeat(64));
        } else if (wrongRules) {
            review.put("reviewRules", "2".repeat(64));
        } else if (wrongExcerpt) {
            review.put("excerpt", "PRIVATE_EXCERPT not in this version.");
        } else if (wrongLabel) {
            ((ObjectNode) blind).put("status", "INCOMPLETE");
            var scores = (ObjectNode) review.required("scores");
            scores.set("基础·旧版标签", scores.remove("基础·研究效率"));
        } else {
            ((ObjectNode) review.at("/scores/基础·数学正确性")).put("score", invalid);
        }
        String missingImpact = main.toString();
        data.put("impact", "已复核单点树陈述与证明，定义排除自环。");
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                int index = sent.size();
                assertEquals(task, step);
                assertEquals(index < 2, independent);
                assertEquals(index == 0 || task == 6 && index == 2, search);
                assertFalse(sent.contains(request));
                sent.add(request);
                if (index == 0) return blind.toString();
                if (index == 1) {
                    assertTrue(message.input().endsWith(blind.toString()));
                    assertTrue(message.instructions().contains(wrongBasis ? "data.basis 与本版核对码不符"
                            : wrongRules ? "data.reviewRules 与本轮补审规范不符"
                            : wrongExcerpt ? "data.excerpt 与本版不符"
                            : wrongLabel ? "的键与本轮量表不符" : ".score 应为"));
                    assertFalse(message.instructions().contains("PRIVATE_EXCERPT"));
                    assertFalse(message.instructions().contains("旧版标签"));
                    return corrected;
                }
                assertTrue(message.input().contains(correctedData));
                assertFalse(message.input().contains("PRIVATE_EXCERPT"));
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
        Stage stage = task == 5 ? new ReviewStage() : new ReferenceStage();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(task, stage), ignored -> { })) {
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
            assertTrue(saved.required("scores").asText().contains("基础·研究效率=不适用"));
            try (var files = Files.list(book.store().open(id).directory().resolve("research/reviews"))) {
                assertEquals(List.of(reviewer + ".json"), files.map(p -> p.getFileName().toString()).toList());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void pauseOrPolicyChangePreventsEvenTheFirstScoreCorrection(boolean pause, @TempDir Path home) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 2).id();
        book.saveDraft(id, "Trees", SENTENCE);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 2).instruct("boundary", "核对单点树。"));
        var blind = JSON.readTree(ReviewMalformedReplyTest.review(book, id, home, profile, true));
        ((ObjectNode) blind.at("/data/scores/基础·数学正确性")).put("score", "不适用");
        var sent = new ArrayList<UUID>();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            var channel = new ResearchPilot.Channel() {
                @Override public boolean valid() { return true; }

                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException {
                    sent.add(request);
                    assertTrue(search && independent);
                    if (pause) pilot.change(id, ResearchRun::pause);
                    else Files.writeString(home.resolve("math_research_public/docs/research/RESEARCH_REVIEW_V2.json"),
                            "\n", StandardOpenOption.APPEND);
                    return blind.toString();
                }
            };
            var stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(1, sent.size());
            assertEquals(pause ? ResearchRun.Status.PAUSED : ResearchRun.Status.BLOCKED, stopped.status());
            if (!pause) assertTrue(stopped.gaps().contains(ReviewStage.PREPARATION_FAILED), stopped.gaps()::toString);
            assertFalse(stopped.history().stream().anyMatch(e -> e.action() == ResearchRun.Action.RETRY));
            assertFalse(Files.exists(profile.resolve("reviews")));
            assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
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
