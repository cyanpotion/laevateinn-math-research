package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Only the transport is scripted. The pilot must produce the builds, receipts and local Git history. */
@Timeout(180)
final class ManuscriptJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path HOME = Path.of(".");
    static final String QUESTION = "What is the sum of degrees on a finite path?";
    static final String TITLE = "Degree Sums on Finite Paths";
    static final String CLAIM = "The sum of degrees on a path with $n$ vertices is $2(n-1)$.";
    private static final String BEFORE = "Each edge contributes two incidences.";
    private static final String AFTER = AuditJourneyTest.SECOND + " When the path has a single vertex, both counts vanish."
            + " Otherwise each consecutive pair contributes one incidence at each endpoint.";
    private static final String BODY = """
            # Abstract
            We count incidences on finite nonempty paths.

            # Introduction
            A path joins consecutive vertices in a list of distinct vertices.
            Every nonempty finite path is a tree.
            %s

            # Counting incidences
            Theorem 1. %s

            Proof. A path with $n$ vertices has $n-1$ edges. %s
            Summing the incidence counts over all edges gives the asserted identity.
            """.formatted(AuditJourneyTest.FIRST, CLAIM, BEFORE).strip();
    private static final String CITATION = AuditJourneyTest.CITATION;
    private static final String URL = AuditJourneyTest.ORIGIN;
    static String withReference(String body) {
        return body + "\n\n# References\n[1] " + CITATION + " " + URL;
    }

    private static final String FIRST = withReference(BODY);
    static final String REVISED = FIRST.replace(BEFORE, AFTER);

    @TempDir Path profile;

    static ObjectNode opening() {
        var data = JSON.createObjectNode().put("title", TITLE).put("body", BODY)
                .put("channels", "合成资料目录").put("terms", "paths, degrees").put("limits", "仅限合成样例");
        data.putArray("prior").addObject().put("reference", CITATION).put("url", URL)
                .put("locator", "Definition, p. 1").put("assumptions", "有限非空树")
                .put("result", "树按定义是连通的").put("comparison", "本稿针对路径，由边数推导度数之和")
                .put("relation", "partial");
        return data;
    }

    static ObjectNode optimization() {
        var data = JSON.createObjectNode().put("journal", "Example 1")
                .put("route", "regular").put("targetPercent", 35)
                .put("title", TITLE).put("body", REVISED)
                .put("question", "有限路径的度数之和是多少").put("claim", CLAIM)
                .put("support", "Otherwise each consecutive pair contributes one incidence at each endpoint.")
                .put("deferred", "暂缓对任意图的推广").put("weakness", "原文未显式处理单顶点情形")
                .put("before", BEFORE).put("after", AFTER).put("impact", "补明边界条件并说明端点计数方法")
                .put("assessment", "单点与多点路径的论证均已列出").put("stop", "target").putNull("closure");
        data.putObject("estimate").put("low", 35).put("high", 45)
                .put("basis", "同刊同类短文同样说明了退化情形").put("uncertainty", "样本有限且新颖性判断有差异");
        return data;
    }

    record Article(String question, ObjectNode opening, ObjectNode optimization) {
        String title() { return opening.get("title").textValue(); }
        String first() { return title() + "\n" + withReference(opening.get("body").textValue()); }
        String revised() { return optimization.get("body").textValue(); }
    }

    static Article paths() { return new Article(QUESTION, opening(), optimization()); }

    static final class Script implements ResearchPilot.Channel {
        private final Article article;
        private final Notebook book;
        private final String id;
        private final Path home;
        final List<Integer> steps = new ArrayList<>();
        private final HashSet<UUID> requests = new HashSet<>();
        private boolean closed;

        Script(Notebook book, String id, Path home) {
            this(book, id, home, paths());
        }

        Script(Notebook book, String id, Path home, Article article) {
            this.article = article;
            this.book = book;
            this.id = id;
            this.home = home;
        }

        @Override public boolean valid() { return !closed; }
        @Override public void close() { closed = true; }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int scheduledStep) throws IOException {
            var run = book.run(id).orElseThrow();
            assertEquals(Status.PENDING, run.status());
            assertEquals(run.step(), scheduledStep);
            assertTrue(requests.add(request));
            assertFalse(independent);
            // The scripted transport accepts only manuscript work. No proof job may be executed.
            if (run.step() == 4) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            assertTrue(search);
            assertEquals(List.of(1, 2, 3, 3).get(steps.size()), run.step(), run.gaps()::toString);
            steps.add(run.step());
            var rules = new RuleLoader(home.resolve("math_research_public"))
                    .snapshot(run.step(), RuleLoader.Role.COORDINATOR);
            assertEquals(rules.digest(), run.pending().rulesVersion());
            assertTrue(message.instructions().contains(rules.text()));
            var input = JSON.readTree(message.input());
            assertEquals(article.question(), input.path("研究目标").asText());
            assertEquals(Stage.revisionOf(book, id), input.path("本轮获准版本").asText());
            String context = input.path("本篇获准资料").asText();
            ObjectNode data;
            if (run.step() == 1) {
                assertTrue(book.draft(id).isEmpty());
                data = article.opening().deepCopy();
                data.putObject("selfCheck").put("novelty", true).put("argument", true).put("citations", true);
            } else {
                assertEquals(1, book.store().open(id).versions().size());
                assertTrue(context.contains(article.first()));
                if (run.step() == 2) {
                    data = JournalStageTest.sample();
                    data.putObject("selfCheck").put("policy", true).put("cost", true).put("fit", true);
                } else {
                    assertEquals(35, input.path("目标录用概率百分比").asInt());
                    assertTrue(context.contains("Example 1"));
                    var binding = Pattern.compile("本轮绑定码 ([0-9a-f]{64})").matcher(context);
                    assertTrue(binding.find());
                    data = article.optimization().deepCopy().put("binding", binding.group(1));
                    data.putObject("selfCheck").put("argument", true).put("impact", true).put("stopping", true);
                    // A positive reply with a quote absent from the draft cannot create an edition.
                    if (run.used() == 0) data.put("before", "This text never appeared in the paper.");
                    else assertTrue(message.input().contains("验收未通过"));
                }
            }
            var envelope = JSON.createObjectNode().put("status", "COMPLETE")
                    .put("summary", "本轮核对完成。").put("quote", "核对完成。");
            envelope.putArray("gaps");
            envelope.set("data", data);
            return envelope.toString();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnapprovedRevisionCannotReplaceTheArticleButAnAcceptedIntermediateVersionCan(
            boolean contradictoryCompletion) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a local MiKTeX or TeX Live installation");
        var collection = profile.resolve("researches");
        var book = new Notebook(HOME, profile, collection);
        String id = book.start(book.topics().add(TITLE, QUESTION).id(), "stable", 2).id();
        var script = new Script(book, id, HOME);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertTrue(message.instructions().contains("selfCheck"));
                var reply = (ObjectNode) JSON.readTree(script.send(request, message, search, independent, step));
                var data = (ObjectNode) reply.get("data");
                if (step == 1) {
                    reply.put("summary", "本轮核对完成。如果路径只有一个点，则没有边。前作未覆盖本题。");
                } else if (step == 3) {
                    data.put("before", BEFORE);
                    var checks = (ObjectNode) data.get("selfCheck");
                    if (script.steps.size() == 3) {
                        if (contradictoryCompletion) {
                            data.put("stop", "continue");
                            checks.put("stopping", false);
                            reply.putArray("gaps").add("本轮报告与修订状态冲突。");
                        } else {
                            checks.put("argument", false);
                        }
                    } else {
                        assertEquals(1, book.store().open(id).versions().size());
                        var last = book.run(id).orElseThrow().history().reversed().stream()
                                .filter(e -> e.step() == 3 && e.report() != null).findFirst().orElseThrow();
                        assertEquals(Action.RETRY, last.action());
                        String reason = contradictoryCompletion ? "修订状态冲突" : "论证";
                        assertTrue(last.gaps().stream().anyMatch(g -> g.contains(reason)), last.gaps()::toString);
                        assertTrue(last.report().receipts().isEmpty());
                        data.put("stop", "continue");
                        checks.put("stopping", false);
                        reply.put("status", "INCOMPLETE").putArray("gaps").add("还可精简推导。");
                    }
                }
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(
                1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage()), ignored -> {})) {
            var result = pilot.start(book.run(id).orElseThrow(), 35, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
            assertEquals(List.of(1, 2, 3, 3), script.steps, result.gaps()::toString);
            assertEquals(Status.LIMIT, result.status());
            assertEquals(3, result.step());
            var last = result.history().getLast();
            assertEquals(Action.RETRY, last.action());
            assertTrue(last.gaps().contains("还可精简推导。"));
            assertEquals(StepReport.required(3), last.report().receipts().stream()
                    .map(StepReport.Receipt::check).collect(Collectors.toSet()));
            var reopened = new Notebook(HOME, profile, collection);
            assertEquals(result, reopened.run(id).orElseThrow());
            assertEquals(2, reopened.store().open(id).versions().size());
            assertEquals(REVISED, reopened.draft(id).orElseThrow().body());
        }
    }

    @Test void buildsTwoEditionsAndReopensTheJournalAndRevisionReceiptsFromGit() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a local MiKTeX or TeX Live installation");
        var collection = profile.resolve("researches");
        var book = new Notebook(HOME, profile, collection);
        String id = book.start(book.topics().add(TITLE, QUESTION).id(), "stable").id();
        var script = new Script(book, id, HOME);
        ResearchRun state;
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(
                1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(), 4, new ProofStage()), p -> { })) {
            state = pilot.start(book.run(id).orElseThrow(), 35, Stage.revisionOf(book, id), script)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
            assertFalse(pilot.active(id));
            assertTrue(script.closed);
        }
        assertEquals(List.of(1, 2, 3, 3), script.steps, state.gaps()::toString);
        assertEquals(4, state.step());
        assertEquals(Status.BLOCKED, state.status());
        assertEquals(0, state.used());
        assertEquals(4, state.total());
        assertEquals(1, state.history().stream().filter(e -> e.action() == Action.RETRY).count());
        var reopened = new Notebook(HOME, profile, collection);
        assertEquals(state, reopened.run(id).orElseThrow());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        var paper = reopened.store().open(id);
        assertEquals(2, paper.versions().size());
        assertEquals(FIRST, reopened.draft(id, 1).orElseThrow().body());
        assertEquals(REVISED, reopened.draft(id, 2).orElseThrow().body());
        assertEquals(reopened.draft(id, 2), reopened.draft(id));
        var passes = state.history().stream().filter(e -> e.action() == Action.PASS).toList();
        assertEquals(List.of(1, 2, 3), passes.stream().map(ResearchRun.Event::step).toList());
        Path root = paper.directory();
        assertTrue(Files.isDirectory(root.resolve(".git")));
        assertEquals("", git(root, "remote"));
        assertEquals("", git(root, "status", "--porcelain"));
        var tracked = git(root, "ls-tree", "-r", "--name-only", "HEAD").lines().collect(Collectors.toSet());
        for (var pass : passes) {
            int edition = pass.step() == 3 ? 2 : 1;
            String revision = LessonBook.archivedRevision(reopened.store(), id, edition);
            assertEquals(revision, pass.report().revision());
            var checks = new HashSet<>(StepReport.required(pass.step()));
            if (pass.step() == 3) checks.add(Check.TARGET);
            assertEquals(checks, pass.report().receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
            for (var receipt : pass.report().receipts()) {
                assertEquals(revision, receipt.revision());
                assertTrue(tracked.contains(receipt.location().split("#")[0]), receipt::location);
            }
        }
        for (int edition : List.of(1, 2)) {
            assertTrue(reopened.articleBuildVerified(id, edition));
            String log = JSON.readTree(reopened.store().readBuildRecord(id, edition, 65536).orElseThrow()).path("log").asText();
            String engine = java.io.File.separatorChar == '\\' ? "MiKTeX-pdflatex" : "TeX-Live-pdflatex";
            assertTrue(log.contains("engine=" + engine));
            assertTrue(log.contains("shellEscape=disabled"));
        }
        var comparison = passes.getLast().report().receipts().stream().filter(r -> r.check() == Check.REVISIONS)
                .findFirst().orElseThrow();
        var report = JSON.readTree(reopened.store().readEvidence(id, comparison.location()).orElseThrow());
        assertEquals(passes.getFirst().report().revision(), report.path("fromRevision").asText());
        assertEquals(BEFORE, report.at("/comparison/before").asText());
        assertEquals(AFTER, report.at("/comparison/after").asText());
        assertEquals(21, report.at("/priorEstimate/low").asInt());
        assertEquals(35, report.at("/comparison/estimate/low").asInt());
        var context = new Stage.Context(reopened, HOME, profile, state, 2, 35, Stage.revisionOf(reopened, id));
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
    }

    static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.strip();
    }
}
