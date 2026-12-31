package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class OpeningStageTest {
    private static final String QUESTION = "How many edges does a path have?";
    private static final String BODY = """
            # Abstract
            We count the total degrees of a path in two ways.

            # Introduction
            A finite path is a sequence of distinct vertices joined consecutively.
            The edge count in [1] motivates a related incidence count.

            # Counting incidences
            Theorem 1. The sum of degrees on a path with $n$ vertices is $2(n-1)$.

            Proof. Each of the $n-1$ consecutive pairs contributes one incidence at each endpoint.
            Every incidence arises from one such pair. Adding these contributions gives $2(n-1)$.
            """.strip();
    private final OpeningStage stage = new OpeningStage();
    @TempDir Path home;

    private Stage.Context pending(boolean manuscript) throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Paths", QUESTION).id(), "stable").id();
        if (manuscript) book.saveDraft(id, 0, "Paths", "Earlier discussion.");
        return reserve(book, book.run(id).orElseThrow());
    }

    private Stage.Context reserve(Notebook book, ResearchRun run) throws IOException {
        String revision = Stage.revisionOf(book, run.id());
        var request = run.dispatch(revision, "synthetic-rules");
        book.saveRun(run.id(), request);
        return new Stage.Context(book, home, home.resolve("profile"), request,
                book.store().open(run.id()).versions().size(), 70, revision);
    }

    private static ObjectNode proposal() {
        var data = new ObjectMapper().createObjectNode()
                .put("channels", "合成资料目录").put("terms", "paths, incidence count")
                .put("limits", "仅为本机合成检索样例").put("title", "Incidences on Paths").put("body", BODY);
        data.putArray("prior").addObject().put("reference", "A. Example, Counting edges on paths (2024).")
                .put("url", "https://example.org/paths").put("locator", "p. 2, Theorem 1")
                .put("assumptions", "有限无向路径").put("result", "边数等于顶点数减一")
                .put("comparison", "本稿进一步计算度数之和").put("relation", "partial");
        return data;
    }

    private static Stage.Answer answer(ObjectNode data, Meaning meaning) {
        return answer(data, meaning, List.of());
    }

    private static Stage.Answer answer(ObjectNode data, Meaning meaning, List<String> pages) {
        var now = Instant.now();
        return new Stage.Answer(data, "request", true, now, now, false, meaning, pages, null, null,
                meaning == Meaning.COMPLETE);
    }

    private static ResearchRun settled(Stage.Context context, Stage.Evidence result, Meaning meaning) throws IOException {
        String quote = meaning == Meaning.COLLISION ? "前作定理一覆盖原问题。" : "初稿已写完。";
        var report = new StepReport(result.revision(), quote, meaning, quote, result.gaps(), result.receipts());
        return context.run().finish(context.run().pending().id(), context.currentRevision(), report);
    }

    private static String boundComparison(Stage.Context context, Stage.Evidence evidence, Check check) throws Exception {
        var receipt = evidence.receipts().stream().filter(r -> r.check() == check).findFirst().orElseThrow();
        String path = "research/opening/attempt-" + context.run().history().size() + "-prior.txt";
        byte[] saved = context.notebook().store().readCommittedEvidence(context.id(), path, 4 << 20).orElseThrow();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(saved));
        assertEquals(path + "#" + digest, receipt.location());
        assertEquals(evidence.revision(), receipt.revision());
        return new String(saved, UTF_8);
    }

    private ResearchRun collide(Stage.Context context) throws Exception {
        var data = proposal();
        ((ObjectNode) data.at("/prior/0")).put("relation", "covered").put("comparison", "与原目标完全相同");
        var result = stage.apply(context, answer(data, Meaning.COLLISION), null);
        assertEquals(context.revision(), result.revision());
        assertEquals(1, result.receipts().size(), result.gaps().toString());
        var receipt = result.receipts().getFirst();
        assertEquals(Check.OVERLAP, receipt.check());
        var store = context.notebook().store();
        String record = boundComparison(context, result, Check.OVERLAP);
        assertTrue(record.contains("p. 2, Theorem 1") && record.contains("完全相同"));
        assertTrue(record.contains("检索页对照 无可用回传"));
        assertTrue(record.contains("未匹配编号 [1]"));
        assertEquals(context.edition(), store.open(context.id()).versions().size());
        var waiting = settled(context, result, Meaning.COLLISION);
        assertEquals(ResearchRun.Status.COLLISION, waiting.status());
        context.notebook().saveRun(context.id(), waiting);
        return waiting;
    }

    @Test void theArchivedComparisonUsesOnlyCurrentTransportPagesAndDoesNotDecideCoverage() throws Exception {
        var c = pending(false);
        var data = proposal();
        var extra = ((ObjectNode) data.at("/prior/0")).deepCopy().put("url", "https://example.org/Paths");
        extra.put("reference", "B. Example, Other paths (2025).").put("relation", "covered");
        extra.putArray("sources").add("https://example.org/Paths");
        data.withArray("prior").add(extra);
        data.putArray("searchSources").add("https://example.org/Paths").add("https://spoof.org/fake");
        var sources = List.of("https://EXAMPLE.org:443/paths?ref=redacted#p2",
                "https://example.org/paths#duplicate", "https://example.org/extra",
                "https://localhost/redacted", "https://127.0.0.1/redacted",
                "https://user:redacted@example.org/Paths", "https://example.org/Paths?sig=redacted",
                "https://example.org/session/redacted", "https://example.org/" + "x".repeat(5000));
        var mismatch = stage.apply(c, answer(proposal(), Meaning.COLLISION, sources), null);
        assertTrue(mismatch.receipts().isEmpty());
        var evidence = stage.apply(c, answer(data, Meaning.COLLISION, sources), null);
        assertEquals(1, evidence.receipts().size());
        var receipt = evidence.receipts().getFirst();
        assertEquals(Check.OVERLAP, receipt.check());
        var report = boundComparison(c, evidence, Check.OVERLAP);
        assertTrue(report.contains("检索页 1  https://example.org/paths#p2\n检索页 2  https://example.org/paths\n"));
        assertTrue(report.contains("检索页 3  https://example.org/extra\n"));
        assertTrue(report.contains("检索页 4  https://example.org/" + "x".repeat(5000) + "\n"));
        assertFalse(report.contains("检索页 5"));
        assertTrue(report.contains("检索页对照 匹配（检索页 2）"));
        assertTrue(report.contains("检索页对照 无匹配"));
        assertTrue(report.contains("未匹配编号 [2]"));
        assertTrue(report.contains("不等于已核实全文"));
        assertTrue(report.contains("不能据此判断是否撞题"));
        for (String hidden : List.of("redacted", "duplicate", "spoof.org")) {
            assertFalse(report.contains(hidden));
        }
        assertEquals(ResearchRun.Status.COLLISION, settled(c, evidence, Meaning.COLLISION).status());
    }

    @Test void sourceMetadataBeyondTheOldCutoffCanMatchWithoutChangingTheBibliography() throws Exception {
        var data = proposal();
        data.putArray("searchSources").add("https://example.org/paths");
        var date = LocalDate.of(2026, 1, 1);
        var none = OpeningStageSearch.parse(data, date, List.of("https://example.local/paths", "file:///private"));
        assertTrue(none.report().contains("检索页对照 无可用回传"));
        assertFalse(none.report().contains("private"));
        var many = IntStream.rangeClosed(1, 129).mapToObj(i -> i == 129
                ? "https://example.org/paths" : "https://example.org/other-" + i).toList();
        var all = OpeningStageSearch.parse(data, date, many);
        assertFalse(all.report().contains("仅核对前"));
        assertTrue(all.report().contains("检索页对照 匹配（检索页 129）"));
        assertTrue(all.report().contains("未匹配编号 无"));
        var match = OpeningStageSearch.parse(data, date, List.of("https://example.org/paths?ref=sample#page-1"));
        assertTrue(match.report().contains("检索页 1  https://example.org/paths#page-1\n"));
        assertTrue(match.report().contains("未匹配编号 [1]"));
        assertEquals(none.references(), all.references());
        assertEquals(none.references(), match.references());
        assertEquals("# References\n[1] A. Example, Counting edges on paths (2024). https://example.org/paths",
                match.references());
        assertFalse(match.covered());
    }

    private static ObjectNode noMatches() {
        var data = proposal();
        data.remove(List.of("channels", "terms", "limits"));
        data.putArray("prior");
        return data.put("body", BODY.replace("The edge count in [1] motivates a related incidence count.",
                "We count the incidences of all edges with their endpoints."));
    }

    @Test void anEmptyComparisonNeedsARealSearchAndCannotJustifyCoverageOrMissingCitations() throws Exception {
        var data = noMatches();
        data.putArray("searchSources").add("https://spoof.invalid/paths");
        var pages = List.of("https://example.org/index");
        var context = pending(false);
        var missing = stage.apply(context, answer(data, Meaning.COMPLETE,
                List.of("https://localhost/index", "https://example.org/private?token=hidden")), null);
        assertTrue(missing.receipts().isEmpty());
        assertEquals(OpeningStageSearch.NO_PAGES, OpeningStage.failureAdvice(missing.gaps().getFirst()));
        assertTrue(stage.apply(context, answer(data, Meaning.COLLISION, pages), null).receipts().isEmpty());
        assertThrows(IOException.class, () -> ManuscriptSubmission.validate(1, data.deepCopy().put("body", BODY)));
        assertThrows(IOException.class, () -> ManuscriptSubmission.validate(1,
                data.deepCopy().put("body", data.path("body").textValue() + " [citation needed]")));
        assertTrue(context.notebook().store().open(context.id()).versions().isEmpty());
        assertTrue(context.notebook().store().readEvidence(context.id(), OpeningStage.priorPath(1)).isEmpty());
    }

    @Test void noMatchesPreserveOnlyTheDatedTransportScopeAndLeaveTheFinalAuditOpen() throws Exception {
        var data = noMatches();
        data.putArray("searchSources").add("https://spoof.invalid/paths");
        data.put("date", "1999-01-01");
        var date = LocalDate.of(2026, 12, 29);
        var pages = List.of("https://INDEX.example.org/paths?tracking=hidden", "https://index.example.org/paths#p2",
                "https://index.example.org/paths2", "https://journal.example.org/search", "https://localhost/hidden");
        var search = OpeningStageSearch.parse(data, date, pages);
        assertEquals(0, search.count());
        assertFalse(search.covered());
        assertEquals("# References", search.references());
        assertTrue(search.report().contains("检索日期 2026-12-29\n检索范围（客户端回传） index.example.org、journal.example.org\n"));
        assertTrue(search.report().contains("检索页 2  https://index.example.org/paths#p2\n"));
        assertTrue(search.report().contains("检索页 4  https://journal.example.org/search\n"));
        assertTrue(search.report().contains("未发现匹配前作"));
        for (String hidden : List.of("1999", "spoof", "hidden", "检索页 5", "检索词与别名", "## [")) {
            assertFalse(search.report().contains(hidden), hidden);
        }
        ManuscriptSubmission.validate(1, data);
        var draft = OpeningStage.manuscript(data, search.references());
        assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(draft.body()));
        var proposal = proposal();
        proposal.remove(List.of("channels", "terms", "limits"));
        ManuscriptSubmission.validate(1, proposal);
        assertEquals(1, OpeningStageSearch.parse(proposal, date, pages).count());
    }

    @Test void automaticOpeningReachesTheJournalWithNoMatchingWorkAndNoRepairRequest() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var root = Path.of(".");
        var book = new Notebook(root, home, home.resolve("collection"));
        var id = book.start(book.topics().add("Paths", "What is the degree sum of a finite path?").id(), "stable").id();
        var data = noMatches();
        data.putObject("selfCheck").put("novelty", true).put("argument", true).put("citations", true);
        var reply = """
                {"status":"COMPLETE","summary":"检索范围内未发现匹配前作，初稿已写完。","quote":"初稿已写完。","gaps":[],"data":%s}
                """.formatted(data);
        var channel = new ResearchPilot.Channel() {
            int openings;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Missing transport evidence");
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean blind, int step) throws IOException {
                if (step == 2) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertEquals(1, step);
                assertEquals(1, ++openings);
                assertTrue(search);
                assertFalse(blind);
                assertTrue(message.instructions().contains("prior=[]"));
                return new ResearchPilot.Response(reply, List.of("https://example.org/index"));
            }
        };
        try (var pilot = new ResearchPilot(book, root, home, 1,
                Map.of(1, stage, 2, new JournalStage()), ignored -> {})) {
            var run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
            assertEquals(2, run.step());
            assertEquals(1, channel.openings);
            assertTrue(book.articleBuildVerified(id, 1));
            var record = book.store().readCommittedEvidence(id, OpeningStage.priorPath(1), 65536).orElseThrow();
            assertTrue(new String(record, UTF_8).contains("检索页 1  https://example.org/index"));
        }
    }

    @Test void derivativeComparisonPreservesMathematicalConditionsAndIgnoresCosmeticChanges() {
        String original = OpeningStage.targetKey("Count paths for n < 2.");
        assertEquals(original, OpeningStage.targetKey("COUNT paths for ｎ＜２？"));
        for (String other : List.of("n>2", "n≤2", "n≥2", "n=2", "n≠2", "n<-2", "n2")) {
            assertNotEquals(original, OpeningStage.targetKey("Count paths for " + other), other);
        }
        assertEquals(OpeningStage.targetKey("n<=2"), OpeningStage.targetKey("n ≤ 2"));
        assertEquals(OpeningStage.targetKey("n>=2"), OpeningStage.targetKey("n ≥ 2"));
        assertEquals(OpeningStage.targetKey("n!=2"), OpeningStage.targetKey("n ≠ 2"));
        assertNotEquals(OpeningStage.targetKey("n!=2"), OpeningStage.targetKey("n=2"));
    }

    @Test void derivativeComparisonKeepsMathematicalPunctuationAndScripts() {
        for (var pair : List.of(List.of("x in [0,1]", "x in (0,1)"), List.of("n=1/2", "n=12"),
                List.of("n=1.2", "n=12"), List.of("x-y", "xy"), List.of("x²", "x₂"), List.of("n!", "n"))) {
            assertNotEquals(OpeningStage.targetKey(pair.getFirst()), OpeningStage.targetKey(pair.getLast()),
                    pair.toString());
        }
        assertEquals(OpeningStage.targetKey("x-y"), OpeningStage.targetKey("ｘ − ｙ？"));
        assertEquals(OpeningStage.targetKey("n=1/2"), OpeningStage.targetKey("ｎ ＝ １／２。"));
    }

    @Test void noExtraAssumptionsSurviveManuscriptValidationAndSourceComparison() throws Exception {
        var data = proposal();
        var work = (ObjectNode) data.at("/prior/0");
        var date = LocalDate.now();
        var pages = List.of(work.get("url").textValue());
        var baseline = OpeningStageSearch.parse(data, date, pages);
        for (String answer : List.of("无", "无需附加条件")) {
            work.put("assumptions", answer);
            ManuscriptSubmission.validate(1, data);
            var search = OpeningStageSearch.parse(data, date, pages);
            assertEquals(baseline.references(), search.references());
            assertEquals(baseline.report().replace("假设 有限无向路径\n", "假设 " + answer + "\n"), search.report());
            assertFalse(search.covered());
        }
    }

    @Test void correctingAnExceptionInTheWitnessDoesNotSettleMinimality() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var topic = book.topics().add("六色分离的最小阶数", "最小阶数是 10、12 还是 14？");
        String id = book.start(topic.id(), "stable").id();
        var context = reserve(book, book.run(id).orElseThrow());
        var data = new ObjectMapper().createObjectNode().put("channels", "合成资料目录")
                .put("terms", "list strong chromatic index").put("limits", "尚未查清 10、12 阶情形");
        String comparison = "P1 同对内不冲突，跨对冲突。更正后 14 阶见证成立，最小性仍待核。";
        data.putArray("prior").addObject().put("reference", "Knor and Škrekovski, Regular graphs (2026)")
                .put("url", "https://example.org/cubic").put("locator", "pp. 12–13, P1, Theorem 13")
                .put("assumptions", "有限连通简单三正则图").put("result", "最小阶数介于 10 与 14 之间")
                .put("comparison", comparison).put("relation", "partial");
        var pages = List.of("https://example.org/cubic");
        var search = OpeningStageSearch.parse(data, LocalDate.now(), pages);
        assertFalse(search.covered());
        assertTrue(search.report().contains(comparison));
        for (var meaning : List.of(Meaning.INCOMPLETE, Meaning.COLLISION)) {
            var result = stage.apply(context, answer(data, meaning, pages), null);
            assertFalse(result.gaps().isEmpty());
            assertTrue(result.receipts().isEmpty());
        }
        assertTrue(book.store().open(id).versions().isEmpty());
    }

    @Test void onlyConfirmedOverlapCanStopForAOrCAndNoManuscriptIsWritten() throws Exception {
        var context = pending(false);
        var absent = stage.apply(context, answer(proposal(), Meaning.COLLISION), null);
        assertTrue(absent.receipts().isEmpty());
        var unlocated = proposal();
        ((ObjectNode) unlocated.at("/prior/0")).put("locator", "?").put("relation", "covered");
        assertTrue(stage.apply(context, answer(unlocated, Meaning.COLLISION), null).receipts().isEmpty());
        var waiting = collide(context);
        var reopened = new Notebook(home, home.resolve("profile"));
        assertEquals(waiting, reopened.run(context.id()).orElseThrow());
        assertEquals(ResearchRun.Status.FAILED, waiting.abandon().status());
        var derivative = reserve(reopened, waiting.derive());
        assertTrue(stage.context(derivative).contains("derivative"));
        for (var data : List.of(proposal(), proposal().put("derivative", QUESTION))) {
            var rejected = stage.apply(derivative, answer(data, Meaning.COMPLETE), null);
            assertTrue(rejected.receipts().isEmpty());
        }
        var blocked = stage.apply(derivative, answer(proposal(), Meaning.BLOCKED), null);
        assertEquals(Check.PRIOR_WORK, blocked.receipts().getFirst().check());
        assertTrue(boundComparison(derivative, blocked, Check.PRIOR_WORK).contains("部分重合"));
        assertEquals(ResearchRun.Status.COLLISION, settled(derivative, blocked, Meaning.BLOCKED).status());
        assertTrue(reopened.store().open(context.id()).versions().isEmpty());
    }

    @Test void noSearchStaleApprovalAndIncompleteArticlesCannotProduceReceipts() throws Exception {
        var context = pending(false);
        var absent = stage.apply(context, new Stage.Answer(proposal(), "request", false), null);
        assertTrue(absent.receipts().isEmpty());
        assertFalse(stage.needsIndependent(context));
        assertTrue(stage.apply(context, answer(proposal(), Meaning.INCOMPLETE), null).receipts().isEmpty());
        var incomplete = proposal();
        ((ObjectNode) incomplete.at("/prior/0")).remove("locator");
        var covered = proposal();
        ((ObjectNode) covered.at("/prior/0")).put("relation", "covered");
        var credential = proposal();
        ((ObjectNode) credential.at("/prior/0")).put("url", "https://example.org/a?token=private");
        var signed = proposal();
        ((ObjectNode) signed.at("/prior/0")).put("url", "https://example.org/a#signature=private");
        for (var data : List.of(incomplete, covered, credential, signed, proposal().put("derivative", "Other question"),
                proposal().put("body", BODY.replace("[1]", "[2]")), proposal().put("body", BODY.replace("[1]", "")),
                proposal().put("body", BODY.replace("[1]", "$a[1]$")),
                proposal().put("body", BODY.replace("[1]", "[1]-[1]")),
                proposal().put("body", BODY.replace("[1]", "[1] and [1,2]")),
                proposal().put("title", "只有中文"), proposal().put("body", BODY + "\n~~~"),
                proposal().put("body", BODY + "\n\\input{not-allowed}"), proposal().put("body", "# Abstract\nTBD"))) {
            var result = stage.apply(context, answer(data, Meaning.COMPLETE), null);
            assertTrue(result.receipts().isEmpty());
            assertFalse(result.gaps().isEmpty());
            assertFalse(result.gaps().toString().contains("private"));
        }
        assertTrue(context.notebook().store().open(context.id()).versions().isEmpty());
        var changed = context.run().instruct("late", "请先调整目标。");
        context.notebook().saveRun(context.id(), changed);
        assertThrows(IOException.class, () -> stage.apply(context, answer(proposal(), Meaning.COMPLETE), null));
        assertEquals(changed, context.notebook().run(context.id()).orElseThrow());
    }

    @Test void theoremAndProofHeadingsCannotSubstituteForTheCoordinatorDecision() throws Exception {
        var context = pending(false);
        var book = context.notebook();
        var result = stage.apply(context, new Stage.Answer(proposal(), "unconfirmed", true), null);
        assertTrue(result.receipts().isEmpty());
        assertTrue(OpeningStage.failureAdvice(result.gaps().getFirst()).contains("selfCheck"));
        assertTrue(book.store().open(context.id()).versions().isEmpty());
        assertTrue(book.store().readEvidence(context.id(), OpeningStage.priorPath(context.run().history().size())).isEmpty());
        var run = context.run();
        var report = new StepReport(context.revision(), "初稿已写好", Meaning.COMPLETE, "初稿已写好",
                result.gaps(), result.receipts(), 1);
        var retry = book.saveRun(run.id(), run.finish(run.pending().id(), report));
        assertEquals(ResearchRun.Action.RETRY, retry.history().getLast().action());
        assertEquals(BODY, OpeningDraft.read(book, retry, OpeningDraft.latestIndex(retry)).orElseThrow().body());
    }

    @Test void automaticOpeningUsesTheModelsDecisionOnAnAnalogyAndTheCurrentArgument() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var root = Path.of(".");
        var collection = home.resolve("collection");
        var book = new Notebook(root, home, collection);
        var id = book.start(book.topics().add("Paths", "What is the degree sum of a finite path?").id(), "stable").id();
        var envelope = new ObjectMapper().createObjectNode().put("status", "COMPLETE")
                .put("summary", "前作未覆盖本题核心。「已覆盖」是对另一个计数问题的判断。")
                .put("quote", "前作未覆盖本题核心。");
        envelope.putArray("gaps");
        var data = proposal();
        ((ObjectNode) data.at("/prior/0")).put("comparison", "边数计算可供类比，前作未覆盖本题核心。");
        var checks = data.putObject("selfCheck").put("novelty", true).put("argument", false).put("citations", true);
        envelope.set("data", data);
        var channel = new ResearchPilot.Channel() {
            int count;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step)
                    throws IOException {
                if (step == 2) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertEquals(1, step);
                assertTrue(search);
                assertFalse(blind);
                assertTrue(book.store().open(id).versions().isEmpty());
                if (++count == 2) {
                    checks.put("argument", true);
                    data.put("body", BODY.replace("Theorem 1. ", "").replace("Proof. ", ""));
                }
                assertTrue(count <= 2);
                return envelope.toString();
            }
        };
        try (var pilot = new ResearchPilot(book, root, home, 1,
                Map.of(1, stage, 2, new JournalStage()), ignored -> {})) {
            var run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
            var outcomes = run.history().stream().filter(e -> e.step() == 1 && e.report() != null).toList();
            assertEquals(List.of(ResearchRun.Action.RETRY, ResearchRun.Action.PASS),
                    outcomes.stream().map(ResearchRun.Event::action).toList());
            var rejected = outcomes.getFirst().report();
            assertTrue(rejected.receipts().isEmpty());
            assertTrue(rejected.unresolved().stream().anyMatch(gap -> gap.contains("论证")));
            var passed = outcomes.getLast().report();
            assertEquals(rejected.reply(), passed.reply());
            assertTrue(passed.positiveConclusion(1));
            assertEquals(2, run.step());
            var reopened = new Notebook(root, home, collection);
            assertEquals(run, reopened.run(id).orElseThrow());
            assertEquals(BODY, OpeningDraft.read(reopened, run, OpeningDraft.latestIndex(run)).orElseThrow().body());
            assertEquals(1, reopened.store().open(id).versions().size());
            assertTrue(reopened.articleBuildVerified(id, 1));
            assertTrue(reopened.draft(id).orElseThrow().body().startsWith(data.path("body").textValue()));
        }
    }

    @Test void rejectedCompleteProposalsKeepTheirOriginalGapsAndOnlyTheirEnglishText() throws Exception {
        var context = pending(false);
        var book = context.notebook();
        var unlocated = proposal();
        ((ObjectNode) unlocated.at("/prior/0")).remove("locator");
        var badStructure = proposal().put("body", BODY.replace("# Introduction", "# Background"));
        for (var data : List.of(unlocated, badStructure)) {
            var result = stage.apply(context, answer(data, Meaning.COMPLETE), null);
            String reason = data == unlocated ? "请核对开题资料的 locator 栏，须用一行实质内容填写。"
                    : "请提供英文题名与完整英文正文，先写 # Abstract 和 # Introduction 两节。";
            assertEquals(1, result.gaps().size());
            assertEquals(reason, result.gaps().getFirst().lines().findFirst().orElseThrow());
            String advice = OpeningStage.failureAdvice(result.gaps().getFirst());
            assertTrue(advice.contains(data == unlocated ? "原文页码或定理编号" : "# Introduction"));
            assertFalse(advice.contains("记录摘要") || advice.contains(data.path("title").textValue()));
            assertTrue(result.receipts().isEmpty());
            assertFalse(result.requiresPlayer());
            var report = new StepReport(context.revision(), "初稿已完成。", Meaning.COMPLETE, "初稿已完成。",
                    result.gaps(), result.receipts(), 1);
            var run = context.run();
            var next = book.saveRun(run.id(), run.finish(run.pending().id(), report));
            assertEquals(1, next.step());
            assertEquals(ResearchRun.Action.RETRY, next.history().getLast().action());
            assertEquals(Meaning.COMPLETE, next.history().getLast().report().meaning());
            assertEquals(1 + StepReport.required(1).size(), next.gaps().size());
            int index = OpeningDraft.latestIndex(next);
            assertEquals(run.history().size(), index);
            var reopened = new Notebook(home, home.resolve("profile"));
            var saved = OpeningDraft.read(reopened, reopened.run(run.id()).orElseThrow(), index).orElseThrow();
            assertEquals(data.path("body").textValue(), saved.body());
            assertEquals(data.path("title").textValue(), saved.title());
            assertTrue(book.store().open(run.id()).versions().isEmpty());
            assertTrue(book.draft(run.id()).isEmpty());
            assertTrue(book.store().readEvidence(run.id(), "research/opening/attempt-" + index + "-prior.txt").isEmpty());
            if (data == unlocated) context = reserve(book, next);
        }
    }

    @Test void declinedDraftsExplainOnlyLocallyRecognizedIssuesWithoutSavingOrApprovingAnything() throws Exception {
        var context = pending(false);
        for (var sample : List.of(
                List.of("Only a title", "", "英文正文"),
                List.of("Paths", "只有中文正文", "英文正文"),
                List.of("Title\nPrivate line", BODY, "单行英文"),
                List.of("Paths", "Contact hidden@synthetic.invalid.", "隐私检查"),
                List.of("Paths", "A private command \\input{hidden}", "公式起止符"),
                List.of("Paths", "The last formula $x is unfinished.", "公式起止符"))) {
            var data = proposal().put("title", sample.get(0)).put("body", sample.get(1));
            var result = stage.apply(context, answer(data, Meaning.INCOMPLETE), null);
            assertTrue(result.receipts().isEmpty());
            assertEquals(1, result.gaps().size());
            String advice = OpeningStage.failureAdvice(result.gaps().getFirst());
            assertTrue(advice.contains(sample.get(2)), advice);
            assertFalse(advice.contains("hidden") || advice.contains("Private"));
        }
        var missing = proposal();
        missing.remove("body");
        for (var meaning : List.of(Meaning.INCOMPLETE, Meaning.COMPLETE)) {
            var result = stage.apply(context, answer(missing, meaning), null);
            assertEquals("本轮缺少可用的英文正文。请让莱雯婷在正文栏写出英文段落。",
                    OpeningStage.failureAdvice(result.gaps().getFirst()));
        }
        assertTrue(context.notebook().store().open(context.id()).versions().isEmpty());
        assertTrue(context.notebook().store().readEvidence(context.id(), "research/opening/attempt-1-partial.txt").isEmpty());
    }

    @Test void failedOpeningPreflightKeepsTheComparisonWithoutApprovingOrSavingTheDraft() throws Exception {
        var c = pending(false);
        var data = proposal().put("body", BODY + "\nWe use the interval $\\left(0)$.");
        var result = stage.apply(c, answer(data, Meaning.COMPLETE), null);
        assertEquals(List.of("开题稿未通过本机排版预检，请核对公式定界符、命令和外部路径。"), result.gaps());
        assertOpeningCorrection(c, result);
        assertTrue(c.notebook().draft(c.id()).isEmpty());
    }

    @Test void aCompilerErrorPreservesTheOpeningEditorLineAndTheEarlierEdition() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var c = pending(true);
        // The title is editor line one. A blank line separates the final sentence from the proof.
        var data = proposal().put("body", BODY + "\n\nA hidden example is $x^2^3$.");
        var result = stage.apply(c, answer(data, Meaning.COMPLETE), null);
        assertEquals(List.of("开题稿第 " + (BODY.lines().count() + 3)
                + " 行排版未通过，请核对该行的文字、公式定界符和命令后重新交稿。"), result.gaps());
        assertOpeningCorrection(c, result);
        assertEquals("Earlier discussion.", c.notebook().draft(c.id()).orElseThrow().body());
    }

    private static void assertOpeningCorrection(Stage.Context c, Stage.Evidence result) throws IOException {
        assertTrue(result.receipts().isEmpty());
        assertFalse(result.requiresPlayer());
        assertEquals(c.revision(), result.revision());
        assertEquals(c.revision(), c.currentRevision());
        String gap = result.gaps().getFirst();
        assertEquals(gap, OpeningStage.failureAdvice(gap));
        assertEquals("", OpeningStage.failureAdvice(gap + " untrusted"));
        var store = c.notebook().store();
        int dispatch = c.run().history().size();
        assertTrue(store.readCommittedEvidence(c.id(), OpeningStage.priorPath(dispatch), 4 << 20).isPresent());
        assertTrue(store.readEvidence(c.id(), "research/opening/attempt-" + dispatch + "-partial.txt").isEmpty());
        assertEquals(ResearchRun.Action.RETRY, settled(c, result, Meaning.COMPLETE).history().getLast().action());
    }

    @Test void onlyIdentifiedManuscriptErrorsCanBecomeOpeningCorrections() throws Exception {
        var c = pending(false);
        var title = assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write("Hidden $x", BODY));
        String notice = OpeningStage.compilationFailure(c, title).gaps().getFirst();
        assertTrue(notice.startsWith("开题稿第 1 行排版未通过"));
        assertEquals(notice, OpeningStage.failureAdvice(notice));
        for (var failure : List.of(new AccessDeniedException("private-file"),
                new AccessDeniedException("仅可编译本程序生成且通过预检的独立英文稿，请移除外部路径和自定义命令。"),
                new InterruptedIOException("cancelled"), new IOException("author@example.invalid"),
                new IOException("本机排版未通过，请检查公式、宏包、字体及临时目录权限。"), new IOException(notice))) {
            assertSame(failure, assertThrows(IOException.class, () -> OpeningStage.compilationFailure(c, failure)));
        }
        for (String untrusted : List.of(notice.replace(" 1 ", " 0 "), notice.replace(" 1 ", " 12345678 "),
                notice.replace("开题稿", "修订稿"), notice + "\nauthor@example.invalid", notice + " private-file",
                "开题稿未通过本机排版预检，请核对公式定界符、命令和外部路径。private-file")) {
            assertEquals("", OpeningStage.failureAdvice(untrusted));
        }
    }

    @Test void openingAdviceNeverEchoesUnknownFieldsMessagesOrAlteredDigestMarkers() {
        String reason = "请核对开题资料的 locator 栏，须用一行实质内容填写。";
        String marked = reason + "\n本机已留存未核验的开题阶段稿，仍需完成初稿。记录摘要 " + "a".repeat(64);
        assertEquals("前作定位不完整。请补上原文页码或定理编号，再核对适用条件。", OpeningStage.failureAdvice(marked));
        assertTrue(OpeningStage.failureAdvice(reason.replace("locator", "channels")).contains("检索词"));
        assertTrue(OpeningStage.failureAdvice(reason.replace("locator", "reference")).contains("书目"));
        assertTrue(OpeningStage.failureAdvice("C1 缺少对应书目。").contains("句末标点"));
        for (String untrusted : List.of("Private service reply", reason + "\nSecret", reason.replace("locator", "secret"),
                marked + "a", marked + "\nPrivate line", marked.substring(0, marked.length() - 1),
                "C1 缺少对应书目。外部内容", "本轮未确认完整初稿，保留原稿待继续。")) {
            assertEquals("", OpeningStage.failureAdvice(untrusted));
        }
    }

    @Test void rejectedCompleteCannotKeepCoveredRetargetedPrivateOrUnauthorisedText() throws Exception {
        var context = pending(false);
        var book = context.notebook();
        var invalid = proposal();
        invalid.putObject("channels"); // A malformed optional field still fails before examining the list.
        var covered = invalid.deepCopy();
        covered.withArray("prior").addObject().put("relation", "covered");
        for (var data : List.of(covered, invalid.deepCopy().put("derivative", "An alternate topic."),
                invalid.deepCopy().put("body", "Contact private@synthetic.invalid."))) {
            assertTrue(stage.apply(context, answer(data, Meaning.COMPLETE), null).receipts().isEmpty());
        }
        var reply = answer(invalid, Meaning.COMPLETE);
        assertTrue(stage.apply(context, new Stage.Answer(invalid, "denied", false), null).receipts().isEmpty());
        assertTrue(stage.apply(context, reply, reply).receipts().isEmpty());
        var run = context.run();
        // An interrupted formal save may have committed its comparison but no edition yet.
        String prior = "research/opening/attempt-1-prior.txt";
        byte[] comparison = "Existing comparison".getBytes(UTF_8);
        book.store().saveEvidence(run.id(), prior, comparison);
        assertEquals(List.of("请核对开题资料的 channels 栏，须用一行实质内容填写。"), stage.apply(context, reply, null).gaps());
        assertArrayEquals(comparison, book.store().readCommittedEvidence(run.id(), prior, 4096).orElseThrow());
        var resumed = book.saveRun(run.id(), run.pause().resume());
        assertThrows(IOException.class, () -> stage.apply(context, reply, null));
        var held = new Stage.Context(book, home, context.profile(), resumed, 0, 70, context.revision());
        assertTrue(stage.apply(held, reply, null).receipts().isEmpty());
        book.saveRun(run.id(), resumed.instruct("changed", "请重新核对。"));
        assertThrows(IOException.class, () -> stage.apply(held, reply, null));
        assertTrue(book.store().readEvidence(run.id(), "research/opening/attempt-1-partial.txt").isEmpty());
        assertTrue(book.store().readEvidence(run.id(), "research/opening/attempt-3-partial.txt").isEmpty());
    }

    @Test void aRejectedCompleteProposalNeverUsesTheFallbackAfterAnEdition() throws Exception {
        var context = pending(true);
        var data = proposal();
        data.putObject("channels");
        var result = stage.apply(context, answer(data, Meaning.COMPLETE), null);
        assertEquals(List.of("请核对开题资料的 channels 栏，须用一行实质内容填写。"), result.gaps());
        var book = context.notebook();
        assertEquals("Earlier discussion.", book.draft(context.id()).orElseThrow().body());
        assertTrue(book.store().readEvidence(context.id(), "research/opening/attempt-1-partial.txt").isEmpty());
    }

    @Test void aRejectedCompleteProposalCannotLeaveADraftOfAnUnverifiedDerivative() throws Exception {
        var context = pending(false);
        var book = context.notebook();
        var next = reserve(book, collide(context).derive());
        var candidate = proposal().put("derivative", "Compare degree sums instead.");
        candidate.putObject("channels");
        var result = stage.apply(next, answer(candidate, Meaning.COMPLETE), null);
        assertEquals(List.of("请核对开题资料的 channels 栏，须用一行实质内容填写。"), result.gaps());
        assertTrue(book.store().readEvidence(context.id(),
                "research/opening/attempt-" + next.run().history().size() + "-partial.txt").isEmpty());
    }

    @Test void aDerivedTargetRequiresFreshSearchAndAnActualBuildBeforeTheJournalStep() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var before = pending(true);
        var waiting = collide(before);
        var book = before.notebook();
        var context = reserve(book, waiting.derive());
        String target = "Calculate the degree sum instead of the edge count.";
        var candidate = proposal().put("derivative", target);
        var evidence = stage.apply(context, answer(candidate, Meaning.COMPLETE), null);
        assertEquals(List.of(), evidence.gaps());
        assertTrue(boundComparison(context, evidence, Check.PRIOR_WORK).contains("度数之和"));
        assertNotEquals(before.revision(), evidence.revision());
        var ready = settled(context, evidence, Meaning.COMPLETE);
        assertEquals(2, ready.step());
        var goal = evidence.receipts().stream().filter(receipt -> receipt.check() == Check.DERIVATIVE)
                .findFirst().orElseThrow();
        assertTrue(new String(book.store().readEvidence(context.id(), goal.location()).orElseThrow(), UTF_8)
                .contains(target));
        assertEquals("Earlier discussion.", book.draft(context.id(), 1).orElseThrow().body());
        String text = book.draft(context.id(), 2).orElseThrow().body();
        assertTrue(text.startsWith(BODY + "\n\n# References\n[1] A. Example"));
        assertTrue(text.endsWith("https://example.org/paths"));
        assertTrue(book.articleBuildVerified(context.id(), 2));
        assertEquals(context.run(), book.run(context.id()).orElseThrow());
        assertThrows(IOException.class, () -> stage.apply(context, answer(candidate, Meaning.COMPLETE), null));
        assertEquals(2, book.store().open(context.id()).versions().size());
        book.saveRun(context.id(), ready);
        var reopened = new Notebook(home, home.resolve("profile"));
        var later = new Stage.Context(reopened, home, context.profile(), reopened.run(context.id()).orElseThrow(),
                2, 70, evidence.revision());
        assertEquals(target, stage.question(later, QUESTION));
        var shelf = reopened.topicShelf();
        assertEquals(List.of("Paths"), shelf.titles());
        assertTrue(shelf.localExclusions().contains(target));
        assertTrue(shelf.localExclusions().contains("Incidences on Paths"));
        var byQuestion = reopened.topics().add("New words", target);
        var byTitle = reopened.topics().add("Incidences on Paths", "A different question.");
        assertThrows(IOException.class, () -> reopened.start(byQuestion.id(), "stable"));
        assertThrows(IOException.class, () -> reopened.start(byTitle.id(), "stable"));
        assertEquals(1, reopened.store().list().size());
        reopened.store().saveEvidence(later.id(), goal.location(), "Edited target".getBytes(UTF_8));
        assertThrows(IOException.class, () -> stage.question(later, QUESTION));
        assertFalse(shelf.localExclusions().contains(target));
        assertFalse(shelf.localExclusions().contains("Edited target"));
    }

    @Test void openingAndAuditAgreeOnPrintedIndicesIntervalsAndUnprintedRootDegrees() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var context = pending(false);
        String math = "We use $a[2]$, the interval $[0,1]$ and the root $\\sqrt[3]{8}$. ";
        var data = proposal().put("body", BODY.replace("The edge count", math + "The edge count"));
        var evidence = stage.apply(context, answer(data, Meaning.COMPLETE), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(2, settled(context, evidence, Meaning.COMPLETE).step());
        var index = ReferenceStageInventory.read(context.notebook(), context.id(), 1, evidence.revision());
        assertEquals(1, index.works().size());
        assertEquals(1, index.uses().size());
        assertEquals(1, index.uses().getFirst().number());
        assertEquals(1, index.sites().get("C1").page());
    }

    @Test void firstEditionBuildsFromAParsedAnswerAndKeepsAllNumberedReferences() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var context = pending(false);
        assertEquals(QUESTION, stage.question(context, QUESTION));
        var data = proposal().put("body", BODY.replace("[1]", "[1][2]"));
        data.withArray("prior").addObject().put("reference", "B. Example, Vertex degrees (2025).")
                .put("url", "https://example.org/degrees").put("locator", "p. 8, Definition 4")
                .put("assumptions", "简单图").put("result", "定义顶点的度数")
                .put("comparison", "提供定义，未处理路径的度数之和").put("relation", "different");
        var envelope = new ObjectMapper().createObjectNode()
                .put("status", "COMPLETE").put("summary", "英文初稿已写好。").put("quote", "初稿已写好");
        envelope.putArray("gaps");
        envelope.set("data", data);
        var reply = StageReply.parse(envelope.toString());
        var evidence = stage.apply(context, answer((ObjectNode) reply.data(), reply.meaning()), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertTrue(boundComparison(context, evidence, Check.PRIOR_WORK).contains("Vertex degrees"));
        assertEquals(StepReport.required(1), evidence.receipts().stream()
                .map(StepReport.Receipt::check).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, settled(context, evidence, reply.meaning()).step());
        var book = new Notebook(home, home.resolve("profile"));
        assertEquals("Incidences on Paths", book.draft(context.id(), 1).orElseThrow().title());
        assertTrue(book.draft(context.id(), 1).orElseThrow().body().contains("\n[2] B. Example"));
        assertTrue(book.articleBuildVerified(context.id(), 1));
        assertEquals(evidence.revision(), Stage.revisionOf(book, context.id()));
    }
}
