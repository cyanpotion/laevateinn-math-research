package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewPair;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReviewScoreContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SENTENCE = "A singleton tree has no edges.";
    private static final String ISSUE = "请在命题一前明确简单图假设，以排除自环。";

    @Test void coordinatorCanRepairRulingOrReportUnresolvedDifferencesBeforeArchiving() throws Exception {
        String previous = "auto-" + UUID.randomUUID();
        String label = "基础·成果深度";
        var pair = new ReviewPair(previous, Map.of(label, "前轮 2、本轮 2.5，须对照证明核实。"));
        var sheet = new ReviewStage.CoordinatorSheet(8, SENTENCE, null, Map.of(), old -> fail(), pair);
        assertTrue(sheet.instructions().contains("data.adjudication"));
        assertFalse(sheet.instructions().contains(previous));
        assertTrue(sheet.comparisonMaterial().contains(previous));
        var data = JSON.createObjectNode().put("clear", true).put("excerpt", SENTENCE);
        var main = new Stage.Answer(data, "coordinator", true, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.COMPLETE, List.of(), null, "a".repeat(64));
        assertTrue(assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, null))
                .getMessage().contains("adjudication"));
        sheet.checkDelivery(new Stage.Answer(data, "coordinator", true, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.INCOMPLETE, List.of(), null, "a".repeat(64)), null);
        data.put("clear", false);
        sheet.checkDelivery(main, null);
        data.put("clear", true);
        var diff = data.putObject("adjudication").put("previous", previous).putObject("differences");
        var row = diff.putObject(label).put("previous", 2).put("current", 2.5)
                .put("reason", "两轮对单点情形的贡献评价仍有差异。").put("excerpt", "Not in the draft");
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, null));
        row.put("excerpt", SENTENCE);
        sheet.checkDelivery(main, null);
        diff.set("基础·研究新颖性", row.deepCopy());
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, null));
        diff.remove(label);
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, null));
    }

    @Test void coordinatorSeesTheLiveOlderIdsWithoutEchoingAnyIssueOrReconstructingScores() {
        var sheet = new ReviewStage.CoordinatorSheet(8, SENTENCE, null, Map.of(
                "1.7", new ReviewStageArchive.Issue(3, ISSUE), "4.5", new ReviewStageArchive.Issue(5, ISSUE),
                "9.1", new ReviewStageArchive.Issue(8, ISSUE)), old -> fail());
        String header = sheet.instructions();
        assertTrue(header.contains("第 8 版须逐条核对的旧版编号为 1.7、4.5"));
        assertTrue(header.contains("同版前轮编号为 9.1"));
        assertFalse(header.contains(SENTENCE) || header.contains(ISSUE));
        assertTrue(header.contains("不要根据历史答复推算或报告相邻两轮的分差"));
        assertTrue(new ReviewStage.CoordinatorSheet(8, SENTENCE, null, Map.of(), old -> fail())
                .instructions().contains("没有可关闭的旧版编号"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void evidenceChecksUseOnlyTheFrozenFilesOrTheOriginalCoordinatorsSources(boolean proof) throws Exception {
        var sheet = new ReviewStage.CoordinatorSheet(3, SENTENCE, null, Map.of(
                "1.2", new ReviewStageArchive.Issue(1, ISSUE)), old -> fail());
        var main = JSON.createObjectNode().put("clear", false).put("excerpt", SENTENCE);
        var row = main.putArray("resolutions").addObject().put("id", "1.2").put("excerpt", SENTENCE);
        var location = JSON.createArrayNode();
        location.addObject().put("target", "Example.base").putArray("lines").add(1);
        var materials = new ReviewMaterials("v3", Map.of("claims.json", location.toString(),
                "Solution.lean", "synthetic", "execution.json", "synthetic"), "private");
        String source = "https://example.org/article";
        var entries = row.putArray(proof ? "proofTargets" : "sourceUrls");
        entries.add(proof ? "Example.base" : source);
        var answer = new Stage.Answer(main, "coordinator", true, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.COMPLETE, List.of(source));
        sheet.checkDelivery(answer, materials);
        var unsourced = new Stage.Answer(main, "unsourced", false);
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(unsourced, null));
        entries.add(proof ? "Example.missing" : "https://example.org/missing");
        var invalid = assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(answer, materials));
        assertTrue(invalid.getMessage().contains("data.resolutions 第 1 项"));
        assertFalse(invalid.getMessage().contains("missing"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameEditionRequiresEvidenceFromThisCoordinatorOrThisProof(boolean proof) throws Exception {
        String issue = proof ? "核对单点树声明是否已覆盖。" : "投稿版须移除摘要，研究稿必须保留摘要。";
        String body = "# Abstract\n" + SENTENCE;
        var sheet = new ReviewStage.CoordinatorSheet(3, body, null,
                Map.of("1.1", new ReviewStageArchive.Issue(3, issue)), old -> fail());
        var data = JSON.createObjectNode().put("clear", true).put("excerpt", SENTENCE)
                .put("impact", "核对研究稿原文，无需改文。").putNull("replacement");
        var row = data.putArray("resolutions").addObject().put("id", "1.1").put("excerpt", SENTENCE)
                .put("change", proof ? "已核对单点树无边的声明及执行记录，原句无需改文。"
                        : "已核对投稿指南，移除摘要只适用于投稿版，研究稿保留摘要，无需改文。");
        String page = "https://example.org/submission";
        var locations = JSON.createArrayNode();
        locations.addObject().put("target", "Example.singleton").putArray("lines").add(2);
        var files = new ReviewMaterials("v3", Map.of("claims.json", locations.toString(),
                "Solution.lean", "synthetic", "execution.json", "synthetic"), "private");
        var main = new Stage.Answer(data, "main", !proof, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.COMPLETE, List.of(page));
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, files));
        row.put("before", SENTENCE);
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, files));
        row.remove("before");
        var evidence = row.putArray(proof ? "proofTargets" : "sourceUrls");
        evidence.add(proof ? "Example.singleton" : page);
        ReviewSubmission.validate(data, false);
        sheet.checkDelivery(main, files);
        var missing = new Stage.Answer(data, "other", false);
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(missing, null));
        row.put("id", "4.1");
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, files));
        row.put("id", "1.1").put("excerpt", proof ? "# Abstract" : "Not in this edition.");
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, files));
        row.put("excerpt", SENTENCE);
        evidence.add(proof ? "Example.unknown" : "https://example.org/unobserved");
        assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(main, files));
    }

    @Test void equalScoresLeaveTheSubmissionNoteOpenUntilTheCoordinatorChecksTheGuideline(@TempDir Path home)
            throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 5).id();
        String body = "# Abstract\n" + SENTENCE + "\n\n# Introduction\nConsider a tree on one vertex.";
        book.saveDraft(id, "Trees", body);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 5).instruct("boundary", "核对单点情形。"));
        String issue = "投稿版须移除摘要，研究稿必须保留摘要。";
        String page = "https://example.org/submission";
        var review = AuditJourneyTest.review(book, id, 1, home, profile, SENTENCE, false);
        var channel = new ResearchPilot.Channel() {
            int round;
            int coordinations;
            @Override public boolean valid() { return true; }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                String text = send(request, message, search, independent, step);
                return new ResearchPilot.Response(text, independent ? List.of("https://example.org/trees")
                        : round == 5 ? List.of(page) : List.of());
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(5, step);
                if (independent) round++;
                else coordinations++;
                var data = independent ? review.deepCopy() : AuditJourneyTest.respond(SENTENCE, false);
                if (round == 1) {
                    if (independent) data.put("noAdvice", false).put("exhausted", false).withArray("issues").add(issue);
                    else data.put("clear", false);
                } else if (!independent && round == 5) {
                    assertEquals(Map.of("1.1", new ReviewStageArchive.Issue(1, issue)),
                            ReviewStageArchive.outstanding(book, id, profile));
                    data.withArray("resolutions").addObject().put("id", "1.1").put("excerpt", SENTENCE)
                            .put("change", "已核对投稿指南，移除摘要只适用于投稿版，研究稿保留摘要，无需改文。")
                            .putArray("sourceUrls").add(page);
                }
                var reply = JSON.createObjectNode().put("status", "COMPLETE")
                        .put("summary", "本轮审稿已完成。").put("quote", "审稿已完成");
                reply.putArray("gaps");
                reply.set("data", data);
                return reply.toString();
            }
        };
        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        var reopened = new Notebook(home, profile);
        assertEquals(stopped, reopened.run(id).orElseThrow());
        var reports = stopped.history().stream().filter(e -> e.report() != null).map(ResearchRun.Event::report).toList();
        assertEquals(5, reports.size(), stopped.gaps()::toString);
        for (var report : reports.subList(2, 4)) {
            assertEquals(List.of(StepReport.Check.REVIEW, StepReport.Check.EQUAL_REVIEWS),
                    report.receipts().stream().map(StepReport.Receipt::check).toList());
        }
        var last = reports.getLast();
        // A real disposition still cannot earn RECHECKED without a compiled article.
        assertEquals(List.of(StepReport.Check.REVIEW, StepReport.Check.EQUAL_REVIEWS, StepReport.Check.NO_IMPROVEMENTS),
                last.receipts().stream().map(StepReport.Receipt::check).toList(), stopped.gaps()::toString);
        assertEquals(5, channel.round);
        assertEquals(5, channel.coordinations);
        var resolved = last.receipts().getLast();
        var archived = JSON.readTree(reopened.store().readEvidence(id, resolved.location()).orElseThrow());
        String comments = archived.required("issues").asText();
        assertTrue(comments.contains("处理.1.1=") && comments.contains(SENTENCE) && comments.contains(page));
        assertTrue(ReviewStageArchive.outstanding(reopened, id, profile).isEmpty());
        assertEquals(revision, Stage.revisionOf(reopened, id));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unchangedExcerptCanBeRepairedWithTheOriginalSourceWithoutAnotherIndependentReview(boolean before)
            throws Exception {
        String page = "https://api.crossref.org/v1/works/10.1234/article";
        var sheet = new ReviewStage.CoordinatorSheet(8, SENTENCE, null, Map.of(
                "4.8", new ReviewStageArchive.Issue(4, ISSUE)), old -> {
            assertEquals(4, old);
            return new ReviewChanges(old, SENTENCE, 8, SENTENCE);
        });
        var main = JSON.createObjectNode().put("clear", true).put("excerpt", SENTENCE);
        var row = main.putArray("resolutions").addObject().put("id", "4.8").put("excerpt", SENTENCE)
                .put("change", "核对原文和勘误后，本处引用未受影响。");
        if (before) row.put("before", SENTENCE);
        var fixed = FormatRepair.read(new Message("复核旧意见", "本版稿件"), main.toString(), text -> {
            var answer = new Stage.Answer(JSON.readTree(text), "coordinator", true, Instant.EPOCH, Instant.EPOCH,
                    false, StepReport.Meaning.COMPLETE, List.of(page));
            sheet.checkDelivery(answer, null);
            return answer;
        }, (request, message, attempt) -> {
            assertEquals(1, attempt);
            assertTrue(message.instructions().contains("data.resolutions 第 1 项（对照第 4 版）"));
            assertTrue(message.instructions().contains(before ? "before 与 excerpt" : "excerpt 仍见于旧版"));
            assertTrue(message.instructions().contains("sourceUrls"));
            assertFalse(message.instructions().contains(SENTENCE));
            row.remove("before");
            row.putArray("sourceUrls").add(page);
            return main.toString();
        });
        assertEquals(1, fixed.corrections());
        assertEquals(page, fixed.value().data().at("/resolutions/0/sourceUrls/0").asText());
    }

    @ParameterizedTest
    @CsvSource({"未知,9.1", "同版,3.1", "旧版,1.2"})
    void onlyOlderPendingIdsAndCurrentExcerptsCanBeSubmitted(String kind, String id) throws Exception {
        var sheet = new ReviewStage.CoordinatorSheet(3, SENTENCE, null, Map.of(
                "1.2", new ReviewStageArchive.Issue(1, ISSUE), "3.1", new ReviewStageArchive.Issue(3, ISSUE)),
                old -> new ReviewChanges(old, "An earlier statement.", 3, SENTENCE));
        var main = JSON.createObjectNode().put("clear", false).put("excerpt", SENTENCE);
        var row = main.putArray("resolutions").addObject().put("id", id).put("excerpt", SENTENCE);
        var answer = new Stage.Answer(main, "coordinator", false);
        if (kind.equals("旧版")) {
            sheet.checkDelivery(answer, null);
            row.put("excerpt", "Absent quote.");
            var invalid = assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(answer, null));
            assertTrue(invalid.getMessage().contains("data.resolutions"));
            assertFalse(invalid.getMessage().contains("Absent quote."));
        } else {
            var invalid = assertThrows(StageReply.Invalid.class, () -> sheet.checkDelivery(answer, null));
            assertTrue(invalid.getMessage().contains(kind.equals("同版") ? "同版前轮意见" : "第 1 项的 id"));
            assertFalse(invalid.getMessage().contains(ISSUE));
        }
        assertFalse(sheet.toString().contains(SENTENCE));
    }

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
        assertTrue(format.contains("本稿缺陷、尚未查完的证据和可另行研究的方向"));
        String author = stage.format(c, false);
        assertTrue(format.contains("只需补查的事项列入 gaps"));
        assertTrue(format.contains("不能把抽查写成已逐项核验"));
        assertTrue(format.contains("若正文或本轮规范明确依赖这些事实，仍须查证"));
        assertTrue(author.contains("优先在原命题范围内修正"));
        assertTrue(author.contains("若原论证确有缺口则补足"));
        assertTrue(author.contains("若仍缺证据且无需改文，保留原稿"));
        assertTrue(author.contains("必要性和受影响的证明"));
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
        var rounds = new LinkedBlockingQueue<Optional<UUID>>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(task, step);
                assertTrue(independent);
                assertTrue(sent.size() < 11 * ready.limit(), "Unexpected extra review request");
                int attempt = sent.size() % 11;
                assertEquals(attempt == 0, search);
                if (attempt > 0) {
                    assertTrue(message.instructions().contains("第 " + attempt + " 次修正"));
                    assertTrue(message.instructions().contains(".score 应为 0 至 5 的半分数值"));
                    ReviewMalformedReplyTest.assertUnchangedReview(message, sent.get(sent.size() - attempt),
                            reply.toString(), "https://example.invalid/trees");
                }
                assertFalse(sent.contains(request));
                sent.add(request);
                if (attempt == 10) rounds.add(Optional.of(sent.get(sent.size() - 11)));
                return reply.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of("https://example.invalid/trees") : List.of());
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence) {
                fail("不得把失败的独立审稿或补审表记入下一轮协调请求的历史。");
            }
        };
        Stage stage = task == 5 ? new ReviewStage() : new ReferenceStage();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(task, stage), ignored -> { })) {
            var done = pilot.start(ready, 70, revision, channel).toCompletableFuture();
            done.whenComplete((run, failure) -> rounds.add(Optional.empty()));
            // Only a fresh independent search followed by all ten checked corrections renews the wait.
            var reviewers = new ArrayList<UUID>();
            while (true) {
                var next = rounds.poll(90, TimeUnit.SECONDS);
                assertNotNull(next, () -> "Review stalled after " + reviewers.size() + " correction rounds");
                if (next.isEmpty()) break;
                reviewers.add(next.get());
            }
            var stopped = done.get();
            assertFalse(Files.exists(profile.resolve("reviews")));
            assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
            assertEquals(11 * ready.limit(), sent.size());
            assertEquals(ResearchRun.Status.LIMIT, stopped.status());
            assertEquals(ready.limit(), stopped.used());
            assertEquals(task, stopped.step());
            assertEquals(ready.limit(), reviewers.size());
            assertEquals(reviewers, stopped.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY)
                    .map(e -> e.attempt().calls().independent()).toList());
            assertEquals(ResearchRun.Action.RETRY, stopped.history().getLast().action());
            assertTrue(stopped.gaps().getFirst().contains(".score 应为 0 至 5 的半分数值"));
        }
    }

    @ParameterizedTest
    @CsvSource({"5,4.5", "5,不适用", "5,错标签", "6,不适用", "5,错摘录", "6,错摘录",
            "5,错核对码", "6,错核对码", "6,错规范", "5,多余规范",
            "5,漏摘录", "6,漏摘录", "5,意见类型", "6,意见类型", "5,范围", "6,范围"})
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
        boolean scope = invalid.equals("范围");
        if (scope) review.put("review", "核对了单点树的边数。未重编 PDF，排版评估依据本版构建记录。");
        String corrected = blind.toString();
        String correctedData = review.toString();
        boolean wrongLabel = invalid.equals("错标签");
        boolean wrongExcerpt = invalid.equals("错摘录");
        boolean missingExcerpt = invalid.equals("漏摘录");
        boolean wrongIssues = invalid.equals("意见类型");
        boolean extraRules = invalid.equals("多余规范");
        if (scope) {
            ((ObjectNode) blind).putArray("gaps").add("未重编 PDF，排版评估依据本版构建记录。");
            review.put("review", "核对了单点树的边数。");
            main.putArray("gaps").add("等待系统比较两轮评分。");
            data.put("impact", "本轮单点情形已核对。");
        } else if (missingExcerpt || wrongIssues) {
            ((ObjectNode) blind).put("status", "INCOMPLETE");
            if (missingExcerpt) review.remove("excerpt");
            else review.put("issues", "[]");
            main.put("status", "INCOMPLETE");
        } else if (extraRules) {
            review.put("reviewRules", "3".repeat(64));
        } else if (wrongBasis) {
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
        boolean wrongId = invalid.equals("不适用");
        if (wrongExcerpt || wrongRules || wrongId) {
            data.put("impact", "本轮核对单点树的边数。");
            if (wrongExcerpt) data.put("excerpt", "Absent coordinator quote.");
            else if (wrongRules) data.put("reviewRules", "1".repeat(64));
            else data.withArray("resolutions").addObject().put("id", "8.4")
                        .put("change", "修订了单点树定义。").put("excerpt", SENTENCE);
        }
        String originalMain = main.toString();
        data.put("excerpt", SENTENCE);
        data.putArray("resolutions");
        if (wrongRules) data.put("reviewRules", JSON.readTree(correctedData).get("reviewRules").textValue());
        main.putArray("gaps");
        main.put("status", "COMPLETE");
        data.put("impact", "已复核单点树陈述与证明，定义排除自环。");
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                int index = sent.size();
                assertEquals(task, step);
                assertEquals(index < 2, independent);
                assertEquals(index == 0, search);
                assertFalse(sent.contains(request));
                sent.add(request);
                if (index == 0) return blind.toString();
                if (index == 1) {
                    ReviewMalformedReplyTest.assertUnchangedReview(message, sent.getFirst(),
                            blind.toString(), "https://example.invalid/trees");
                    if (scope) assertTrue(message.instructions().contains("写入 data.review"));
                    assertTrue(message.instructions().contains(scope ? "顶层 gaps 非空相矛盾" : wrongBasis ? "data.basis 与本版核对码不符"
                            : missingExcerpt ? "缺少必填字段 excerpt"
                            : wrongIssues ? "data.issues 必须是"
                            : extraRules ? "第 5 步请省略 data.reviewRules"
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
                if (scope) assertFalse(message.input().contains("独立复核尚未完成"));
                if (index == 2) return originalMain;
                assertEquals(3, index);
                assertTrue(message.input().endsWith(originalMain));
                assertTrue(message.instructions().contains(scope ? "写入 data.impact"
                        : wrongExcerpt ? "协调者的 data.excerpt 与本版不符"
                        : wrongRules ? "data.reviewRules 与本轮补审规范不符"
                        : wrongId ? "第 1 项的 id" : "缺少必填字段 impact"));
                assertFalse(message.instructions().contains("Absent coordinator quote."));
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
    @CsvSource({"6,COMPLETE,COMPLETE", "5,INCOMPLETE,COMPLETE", "5,COMPLETE,GAP",
            "6,GAP,COMPLETE", "6,COMPLETE,INCOMPLETE"})
    void reopenedReviewNeedsBothCompletedRepliesAndNoExplicitGaps(int task, String reader, String coordinator,
                                                                   @TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available(), "Rechecking a scored pair requires a compiled article");
        AuditJourneyTest.copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", "# Introduction\n" + AuditJourneyTest.FIRST + "\n\n# Boundary case\n"
                + SENTENCE + "\n\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, task == 5 ? AuditJourneyTest.afterProofSkip(id, revision, 2)
                : afterOlderReview(id));
        assertEquals(task, ready.step());
        var context = new Stage.Context(book, home, profile, ready, 1, 70, revision);
        var basis = ReviewBasis.read(context).orElseThrow().receiptId();
        var rules = RuleLoader.selected(home, profile);
        boolean complete = reader.equals("COMPLETE") && coordinator.equals("COMPLETE");
        boolean conflict = reader.equals("GAP") || coordinator.equals("GAP");
        var calls = new ArrayList<Boolean>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(task, step);
                boolean repair = message.instructions().contains("顶层 gaps 非空相矛盾");
                assertEquals(independent && !repair, search);
                if (repair) {
                    assertTrue(message.input().contains(ISSUE));
                    assertTrue(message.instructions().contains("保留缺口并改报 INCOMPLETE"));
                }
                boolean second = calls.size() >= 2;
                calls.add(independent);
                var data = independent
                        ? AuditJourneyTest.review(book, id, 1, home, profile, second ? SENTENCE : AuditJourneyTest.FIRST,
                                false).put("basis", basis)
                        : AuditJourneyTest.respond(second ? AuditJourneyTest.FIRST : SENTENCE, false);
                if (task == 6) {
                    assertTrue(message.instructions().contains("仅补审"));
                    var role = independent ? RuleLoader.Role.INDEPENDENT : RuleLoader.Role.COORDINATOR;
                    data.put("reviewRules", rules.scoringSnapshot(5, role).digest());
                }
                if (second && !independent) {
                    assertTrue(message.input().contains("\"quote\":\"审稿已完成\""));
                    if (reader.equals("INCOMPLETE")) assertTrue(message.input().contains("\"status\":\"INCOMPLETE\""));
                    if (reader.equals("GAP")) assertTrue(message.input().contains("\"gaps\":[\"" + ISSUE + "\"]"));
                    if (complete) assertTrue(message.input().contains("“仍有建设性意见”是旧稿记录，本版已解决。"));
                    assertFalse(message.input().contains("not_in_review_envelope"));
                }
                String outcome = !second ? "COMPLETE" : independent ? reader : coordinator;
                String summary = "本轮审稿已完成。";
                if (second && complete) summary += independent ? "“仍有建设性意见”是旧稿记录，本版已解决。"
                        : "上轮“尚未解决”的单点情形已逐项核实，本版已补齐。";
                var reply = JSON.createObjectNode().put("status", outcome.equals("GAP")
                        ? (repair ? "INCOMPLETE" : "COMPLETE") : outcome)
                        .put("summary", summary).put("quote", "审稿已完成");
                var gaps = reply.putArray("gaps");
                if (outcome.equals("GAP")) gaps.add(ISSUE);
                if (independent) reply.put("ignored", "not_in_review_envelope");
                reply.set("data", data);
                return reply.toString();
            }
        };
        Stage stage = task == 5 ? new ReviewStage() : new ReferenceStage();
        ResearchRun stopped;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(task, stage), ignored -> { })) {
            stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(stopped, saved);
        assertEquals(conflict ? List.of(true, false, true, reader.equals("GAP"), false)
                : List.of(true, false, true, false), calls, saved.gaps()::toString);
        assertEquals(ResearchRun.Status.LIMIT, saved.status());
        assertEquals(task, saved.step());
        var last = saved.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, last.action());
        var report = last.report();
        var replay = new Stage.Context(reopened, home, profile, saved, 1, 70, revision);
        assertEquals(complete, report.gaps(5).isEmpty(), () -> report.gaps(5).toString());
        assertEquals(complete, ReviewStage.current(replay));
        if (task == 6) assertEquals(!complete, ReferenceStage.reviewDue(replay));
        if (complete) {
            assertEquals(StepReport.Meaning.COMPLETE, report.meaning());
            assertTrue(report.reply().contains("“尚未解决”"));
            assertFalse(report.gaps(6).isEmpty(), "补审不能代替引用核验");
        }
        if (reader.equals("GAP") || coordinator.equals("GAP")) assertTrue(report.unresolved().contains(ISSUE));
        if (!reader.equals("COMPLETE")) assertTrue(report.unresolved().contains(ResearchPilot.INDEPENDENT_INCOMPLETE));
        if (coordinator.equals("INCOMPLETE")) assertEquals(StepReport.Meaning.INCOMPLETE, report.meaning());
    }

    // An older edition reached step six. Neither of its archived scores counts toward the current pair.
    private static ResearchRun afterOlderReview(String id) {
        var run = AuditJourneyTest.afterProofSkip(id, "old", 2);
        for (String source : List.of("first", "second")) {
            var sent = run.dispatch("old", "old-policy");
            var receipts = StepReport.required(5).stream()
                    .map(check -> new StepReport.Receipt(check, "old", source, source + "/" + check)).toList();
            run = sent.finish(sent.pending().id(), new StepReport("old", "审稿已完成。", StepReport.Meaning.COMPLETE,
                    "审稿已完成", List.of(), receipts));
        }
        return run;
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
