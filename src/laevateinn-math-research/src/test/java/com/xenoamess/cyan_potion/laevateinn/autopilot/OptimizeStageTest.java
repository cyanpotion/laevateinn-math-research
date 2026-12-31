package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OptimizeStageTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path HOME = Path.of(".");
    private static final String TITLE = "Paths in finite trees";
    private static final String CLAIM = "Each pair of vertices is joined by a unique simple path.";
    private static final String BEFORE = "Two distinct paths would form a cycle.";
    private static final String AFTER = "Follow the paths from their first divergence to the next shared vertex."
            + " These internally disjoint segments form a cycle, contradicting acyclicity.";
    private static final String BODY = "# Abstract\n" + CLAIM + "\n\n# Introduction\n"
            + "We study finite trees as in [1].\n\nTheorem. " + CLAIM + "\n\n# Proof\n"
            + "Connectivity gives existence. " + BEFORE + "\n\n# References\n[1] Synthetic example, Trees (2020).";
    private static final String LINKED = BODY + " https://example.org/trees";
    private static final JournalStage.FirstChoice CHOICE = new JournalStage.FirstChoice(
            "Example 1", "regular", "三区", 21, 39, "合成依据", "样本稀少", "synthetic");
    private final OptimizeStage stage = new OptimizeStage();
    @TempDir Path profile;

    private static ObjectNode sample(String binding) {
        var node = JSON.createObjectNode().put("binding", binding)
                .put("journal", CHOICE.journal()).put("route", CHOICE.route()).put("targetPercent", 35)
                .put("title", TITLE).put("body", BODY.replace(BEFORE, AFTER))
                .put("question", "树的两点间简单路径是否唯一").put("claim", CLAIM)
                .put("support", "These internally disjoint segments form a cycle, contradicting acyclicity.")
                .put("deferred", "暂缓无限图上的路径问题").put("weakness", "两条路径可能有共有部分")
                .put("before", BEFORE).put("after", AFTER).put("impact", "截取首段分歧后的无交路径以保证成环")
                .put("assessment", "补足两条路径重合时的缺口后，正确性风险有所降低")
                .put("stop", "target").putNull("closure");
        node.putObject("estimate").put("low", 35).put("high", 44)
                .put("basis", "同刊有限树短证明也要求对路径重叠情形作出解释").put("uncertainty", "样本较少且新意仍受编辑判断影响");
        return node;
    }

    private static ObjectNode exhausted(ObjectNode node) {
        node.put("stop", "exhausted");
        node.putObject("closure").put("correctness", "首次分歧涵盖共享路径情形")
                .put("originality", "与既有结论的条件已逐一比较")
                .put("reproducibility", "截取的两段路径可逐点核验").put("fit", "该刊短文篇幅已核对")
                .put("reason", "继续扩展只会引入无限图的另一问题").put("risks", "编辑可能认为贡献过窄")
                .put("targetUnmet", true).put("noActionableChange", true);
        return node;
    }

    private static OptimizeStageProposal read(ObjectNode node) throws IOException {
        var parsed = OptimizeStageProposal.read(node, "bound", CHOICE, 35);
        parsed.verifyChange(new Notebook.Draft(TITLE, BODY), null);
        return parsed;
    }

    @Test void optimizationUsesTheLocalFormulaSyntaxAndAnExecutableQuoteExample() throws IOException {
        String prompt = StageReply.instruction(stage.format(false));
        String syntax = ArticleSource.formulaSyntax();
        assertTrue(prompt.contains(syntax));
        assertEquals(prompt.indexOf(syntax), prompt.lastIndexOf(syntax));
        String example = prompt.lines().filter(line -> line.startsWith("{\"after\":")).findFirst().orElseThrow();
        var reply = StageReply.parse("""
                {"status":"INCOMPLETE","summary":"仍需论证。","quote":"仍需论证。","gaps":["证明"],"data":%s}
                """.formatted(example));
        String after = reply.data().path("after").textValue();
        assertEquals("Assign weight $\\frac{1}{n}$ to each vertex.", after);
        var data = sample("bound").put("after", after).put("body", LINKED.replace(BEFORE, after + " " + AFTER));
        var proposal = OptimizeStageProposal.read(data, "bound", CHOICE, 35);
        proposal.verifyChange(new Notebook.Draft(TITLE, LINKED), null);
        var draft = proposal.draft();
        String source = ArticleSource.write(draft.title(), draft.body());
        assertTrue(TexPreflight.inspect(source).issues().isEmpty());
        assertEquals(draft, ArticleSource.read(source).orElseThrow());
    }

    @Test void distinguishRealProofGapsFromLocalChecksAndAnUnquantifiableTarget() {
        var prompt = StageReply.instruction(stage.format(false));
        for (String key : List.of("selfCheck", "argument", "impact", "stopping")) assertTrue(prompt.contains(key));
        assertFalse(prompt.contains("至少 8 个字符") || prompt.contains("至少 4 个有效字符"));
        assertTrue(prompt.contains("未解决的证明漏洞、影响结论的来源疑点、仍可执行的实质改进都必须列入 gaps"));
        assertTrue(prompt.contains("不把这些后续操作列为本轮缺口"));
        assertTrue(prompt.contains("数量本身不列为缺口"));
        assertTrue(prompt.contains("只有 target 或 exhausted 有充分证据且本步确无缺口"));
        assertTrue(prompt.contains("无可靠估计本身不阻止主线收束"));
        assertTrue(prompt.contains("未改稿且 previous 为 null 时，before 和 after 逐字摘录同一段现有论证"));
        assertTrue(prompt.contains("以上两种复核若查明原估计已失去依据，可将 estimate 撤回为 null"));

        var summary = "主线已讲透，录用估计未知，目标未达标。";
        var receipts = List.of(Check.REVISIONS, Check.BUILD, Check.EXHAUSTED).stream()
                .map(check -> new StepReport.Receipt(check, "v3", "same-report", "archived")).toList();
        var verified = new StepReport("v3", summary, StepReport.Meaning.COMPLETE, summary, List.of(), receipts);
        assertTrue(verified.gaps(3).isEmpty());
        assertFalse(new StepReport("v3", summary, StepReport.Meaning.COMPLETE, summary,
                List.of("缺少奇数双步情形"), receipts).gaps(3).isEmpty());
        assertFalse(new StepReport("v3", summary, StepReport.Meaning.COMPLETE, summary,
                List.of(), receipts.subList(0, 2)).gaps(3).isEmpty());
    }

    @Test void verifiesAnActualEditAndTheWholeIntervalAgainstThePlayersGoal() throws IOException {
        var data = sample("bound");
        assertEquals(Check.TARGET, read(data).ending(35));
        ((ObjectNode) data.get("estimate")).put("low", 34);
        assertNull(read(data).ending(35));
        assertNull(read(data.putNull("estimate")).ending(35));
        for (var invalid : List.of(sample("stale"), sample("bound").put("targetPercent", 70),
                sample("bound").put("journal", "Other"), sample("bound").put("route", "paid"),
                sample("bound").put("before", "A made-up quote."), sample("bound").put("support", "Another false quote."),
                sample("bound").put("after", CLAIM), sample("bound").put("support", CLAIM))) {
            assertThrows(IllegalArgumentException.class, () -> read(invalid));
        }
        var malformed = sample("bound");
        var estimate = (ObjectNode) malformed.get("estimate");
        estimate.put("high", 33);
        assertThrows(IllegalArgumentException.class, () -> read(malformed));
        estimate.put("high", "40");
        assertThrows(IllegalArgumentException.class, () -> read(malformed));
        estimate.put("high", 40).put("basis", "https://sample.invalid/article");
        assertThrows(IllegalArgumentException.class, () -> read(malformed));
        assertThrows(IOException.class, () -> read(sample("bound").put("impact", "私人记录 /home/player/draft")));
    }

    @Test void boundaryGoalsArePercentagesAndNeverBypassTheEvidence() throws IOException {
        for (int goal : List.of(0, 100)) {
            var data = sample("bound").put("targetPercent", goal);
            ((ObjectNode) data.path("estimate")).put("low", goal).put("high", goal);
            assertEquals(Check.TARGET, OptimizeStageProposal.read(data, "bound", CHOICE, goal).ending(goal));
            assertNull(OptimizeStageProposal.read(data.put("stop", "continue"), "bound", CHOICE, goal).ending(goal));
            assertNull(OptimizeStageProposal.read(data.put("stop", "target").putNull("estimate"),
                    "bound", CHOICE, goal).ending(goal));
        }
        for (int goal : List.of(-1, 101)) {
            var data = sample("bound").put("targetPercent", goal);
            assertThrows(IllegalArgumentException.class, () -> OptimizeStageProposal.read(data, "bound", CHOICE, goal));
        }
    }

    @Test void unknownCanCloseOnlyWithSubstantiatedMainlineReviewAndExplicitUnmetTarget() throws IOException {
        var data = exhausted(sample("bound"));
        assertThrows(IllegalArgumentException.class, () -> read(data));
        assertEquals(Check.EXHAUSTED, read(data.putNull("estimate")).ending(35));
        var closure = (ObjectNode) data.get("closure");
        closure.put("targetUnmet", false);
        assertThrows(IllegalArgumentException.class, () -> read(data));
        closure.put("targetUnmet", true).put("noActionableChange", "true");
        assertThrows(IllegalArgumentException.class, () -> read(data));
        closure.put("noActionableChange", false);
        assertThrows(IllegalArgumentException.class, () -> read(data));
        closure.put("noActionableChange", true).remove("risks");
        assertThrows(IllegalArgumentException.class, () -> read(data));
        var unknown = new JournalStage.FirstChoice("Example 1", "regular", "三区", -1, -1,
                "查无可比资料", "无法估计", "synthetic");
        assertThrows(IllegalArgumentException.class, () -> OptimizeStageProposal.read(sample("bound"), "bound", unknown, 35));
    }

    @ParameterizedTest
    @ValueSource(strings = {"impact", "assessment"})
    void factualChecksDoNotInferACurrentGapFromAnEarlierConcern(String field) throws IOException {
        var data = sample("bound").put(field, "“本版主证明仍需补充共享边的情形”是旧审稿意见，已逐点解决。");
        ((ObjectNode) data.get("estimate")).put("basis", "未将总体录用率换算成本稿概率。依据同刊树论短文对共享边的处理要求。");
        assertEquals(Check.TARGET, read(data).ending(35));
        var closure = exhausted(data.putNull("estimate"));
        ((ObjectNode) closure.get("closure")).put("reason", "评审曾写“仍需补充边界情形的证明”。修订后已复查所有情形。");
        assertEquals(Check.EXHAUSTED, read(closure).ending(35));
    }

    @Test void withdrawingAnUnsupportedRangeOnReplayAllowsOnlyMainlineClosure() throws IOException {
        var old = read(sample("bound").put("stop", "continue"));
        var noEstimate = sample("bound").putNull("estimate").put("assessment", "本稿无法估计，原样本不适用于本刊");
        var retry = read(noEstimate);
        assertThrows(IllegalArgumentException.class, () -> retry.verifyChange(new Notebook.Draft(TITLE, BODY), old.comparison()));
        var closure = read(exhausted(noEstimate));
        closure.verifyChange(new Notebook.Draft(TITLE, BODY), old.comparison());
        assertEquals(Check.EXHAUSTED, closure.ending(35));
        assertEquals(35, old.comparison().estimate().low());
    }

    private static OptimizeStageProposal proposal(ObjectNode data) throws IOException {
        return OptimizeStageProposal.read(data, "bound", CHOICE, 35);
    }

    @Test void approvedArgumentAndImpactUseTheActualExcerptsWithoutKeywordVetoes() throws IOException {
        var data = sample("bound").put("body", LINKED.replace(BEFORE, AFTER).replace("# Proof", "# Argument"))
                .put("deferred", "无").put("before", "cycle").put("support", "acyclicity")
                .put("assessment", "旧调查中本稿无法可靠估计。本轮已核对同刊同类短文，下界达到目标。")
                .put("impact", "评语中的“仍需补充共享情形”已由首次分歧和重合点之间的论证解决。");
        ((ObjectNode) data.get("estimate")).put("basis", "全刊录用率未知，本稿依据同刊已发表的树论短文作比较。");
        var original = new Notebook.Draft(TITLE, LINKED);
        var proposal = proposal(data);
        proposal.verifyChange(original, null);
        assertEquals(Check.TARGET, proposal.ending(35));
        assertThrows(IllegalArgumentException.class, () -> proposal(data.deepCopy().put("claim", "Absent excerpt")));
        var fromReferences = data.deepCopy().put("body", data.path("body").textValue().replace("# References", "# references"))
                .put("support", "Synthetic example");
        assertThrows(IllegalArgumentException.class, () -> proposal(fromReferences));
        assertThrows(IllegalArgumentException.class, () -> proposal(data.deepCopy().put("support", CLAIM)));
        assertThrows(IllegalArgumentException.class, () -> proposal(data.deepCopy().put("before", "Absent excerpt"))
                .verifyChange(original, null));
        assertThrows(IllegalArgumentException.class, () -> proposal(data.deepCopy().put("after", CLAIM))
                .verifyChange(original, null));
        assertThrows(IOException.class, () -> proposal(data.deepCopy().put("impact", "私人记录 /home/player/draft")));
    }

    @Test void aDecimalPointCanChangeTheClaimButSpacesAloneCannot() throws IOException {
        var original = new Notebook.Draft(TITLE, LINKED.replace(BEFORE, "The bound is 15."));
        var proposal = sample("bound").put("before", "The bound is 15.").put("support", "Connectivity gives existence.");
        for (String after : List.of("The bound is 1.5.", "The bound is  15.")) {
            var edit = proposal(proposal.put("after", after).put("body", LINKED.replace(BEFORE, after)));
            if (after.contains("1.5")) edit.verifyChange(original, null);
            else assertThrows(IllegalArgumentException.class, () -> edit.verifyChange(original, null));
        }
    }

    @Test void approvedEstimatesStillRequireTheBoundJournalSourceAndAnOrderedInterval() throws IOException {
        var data = sample("bound");
        for (var invalid : List.of(data.deepCopy().put("journal", "Other"), data.deepCopy().put("route", "open"),
                data.deepCopy().put("binding", "foreign"), data.deepCopy().put("targetPercent", 34))) {
            assertThrows(IllegalArgumentException.class, () -> proposal(invalid));
        }
        var unknown = JournalStage.FirstChoice.unverified(CHOICE.journal(), CHOICE.route(), CHOICE.division(), "synthetic");
        assertThrows(IllegalArgumentException.class, () -> OptimizeStageProposal.read(data, "bound", unknown, 35));
        var estimate = (ObjectNode) data.get("estimate");
        var original = proposal(data);
        estimate.put("low", 36);
        assertThrows(IllegalArgumentException.class, () -> proposal(data)
                .verifyChange(new Notebook.Draft(TITLE, BODY), original.comparison()));
        estimate.put("low", 34);
        assertNull(proposal(data).ending(35));
        estimate.put("low", 45);
        assertThrows(IllegalArgumentException.class, () -> proposal(data));
        estimate.put("low", 35).put("basis", "https://example.org/trees");
        assertThrows(IllegalArgumentException.class, () -> proposal(data));
        estimate.put("basis", "同刊树论短文").put("uncertainty", "同刊树论短文");
        assertThrows(IllegalArgumentException.class, () -> proposal(data));
    }

    @Test void approvedSameEditionReviewNeedsCompleteClosureAndCannotRaiseItsEstimate() throws IOException {
        var data = exhausted(sample("bound").putNull("estimate")).put("before", AFTER)
                .put("body", LINKED.replace(BEFORE, AFTER)).put("weakness", "曾经认为仍需修改证明，复查后排除。")
                .put("impact", "无需改稿");
        var closure = (ObjectNode) data.get("closure");
        closure.put("risks", "后续投稿格式仍需修改，主线已无实质问题。");
        var review = proposal(data);
        review.verifyReview(null, 35);
        assertEquals(Check.EXHAUSTED, review.ending(35));
        closure.put("noActionableChange", false);
        assertThrows(IllegalArgumentException.class, () -> proposal(data));
        closure.put("noActionableChange", true).remove("fit");
        assertThrows(IllegalArgumentException.class, () -> proposal(data));
        var claimed = proposal(sample("bound").put("before", AFTER).put("body", LINKED.replace(BEFORE, AFTER)));
        var baseline = new OptimizeStageProposal.Estimate(CHOICE.low(), CHOICE.high(), CHOICE.basis(), CHOICE.uncertainty());
        review.verifyReview(baseline, 35);
        var unsupported = sample("bound").put("before", AFTER).put("body", LINKED.replace(BEFORE, AFTER))
                .putNull("estimate");
        assertThrows(IllegalArgumentException.class, () -> proposal(unsupported).verifyReview(baseline, 35));
        assertThrows(IllegalArgumentException.class, () -> claimed.verifyReview(baseline, 35));
        assertThrows(IllegalArgumentException.class, () -> claimed.verifyReview(null, 35));
    }

    private Stage.Context start() throws IOException, InterruptedException {
        return start(JournalStageTest.sample());
    }

    private Stage.Context start(ObjectNode selection) throws IOException, InterruptedException {
        return start(selection, BODY, false);
    }

    private Stage.Context start(ObjectNode selection, String body, boolean compiled) throws IOException, InterruptedException {
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add(TITLE, "Is a path unique?").id(), "stable").id();
        if (compiled) book.saveArticle(id, 0, TITLE, body);
        else book.saveDraft(id, TITLE, body);
        String revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow().dispatch(revision, "opening");
        var opening = StepReport.required(1).stream().map(c -> new StepReport.Receipt(c, revision, "fixture", "opening")).toList();
        var rules = new RuleLoader(HOME.resolve("math_research_public"));
        run = run.finish(run.pending().id(), new StepReport(revision, "初稿完成", StepReport.Meaning.COMPLETE,
                        "初稿完成", List.of(), opening))
                .dispatch(revision, rules.snapshot(2, RuleLoader.Role.COORDINATOR).digest());
        book.saveRun(id, run);
        var survey = new Stage.Context(book, HOME, profile, run, 1, 35, revision);
        var evidence = new JournalStage().apply(survey, new Stage.Answer(selection, "survey", true), null);
        var ready = finish(survey, evidence);
        assertEquals(3, ready.step());
        book.saveRun(id, ready);
        var prompt = stage.context(new Stage.Context(book, HOME, profile, ready, 1, 35, revision));
        assertTrue(prompt.contains("Example 1"));
        assertFalse(prompt.contains(profile.toString()));
        var pending = ready.dispatch(revision, rules.snapshot(3, RuleLoader.Role.COORDINATOR).digest());
        book.saveRun(id, pending);
        var context = new Stage.Context(book, HOME, profile, pending, 1, 35, revision);
        assertEquals(prompt, stage.context(context));
        return context;
    }

    private static ResearchRun finish(Stage.Context context, Stage.Evidence evidence) {
        return finish(context, evidence, "本轮完成");
    }

    private static ResearchRun finish(Stage.Context context, Stage.Evidence evidence, String summary) {
        return context.run().finish(context.run().pending().id(), evidence.revision(),
                new StepReport(evidence.revision(), summary, StepReport.Meaning.COMPLETE,
                        summary, evidence.gaps(), evidence.receipts()));
    }

    private ObjectNode bound(Stage.Context context) throws IOException {
        var match = Pattern.compile("本轮绑定码 ([0-9a-f]{64})").matcher(stage.context(context));
        assertTrue(match.find());
        return sample(match.group(1));
    }

    private Stage.Evidence apply(Stage.Context context, ObjectNode data) throws Exception {
        var meaning = "continue".equals(data.path("stop").textValue())
                ? StepReport.Meaning.INCOMPLETE : StepReport.Meaning.COMPLETE;
        var now = Instant.now();
        return stage.apply(context, new Stage.Answer(data, UUID.randomUUID().toString(), true, now, now, false,
                meaning, List.of(), null, null, true), null);
    }

    @Test void onlyAnExplicitlyAcceptedCaseEstimateCanPromoteTheRevision() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start(JournalStageTest.sample(), LINKED, false);
        var book = context.notebook();
        String id = context.id();
        var ready = book.saveRun(id, context.run().finish(context.run().pending().id(),
                StepReport.unverified(context.revision(), "请复核本稿估计。")));
        String basis = "未将总体录用率换算成本稿概率。同刊相似短文要求先处理路径重合的情形。";
        var channel = new ResearchPilot.Channel() {
            int round;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 4) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                assertTrue(search);
                assertFalse(independent);
                assertEquals(3, step);
                assertEquals(context.revision(), Stage.revisionOf(book, id));
                assertEquals(1, book.store().open(id).versions().size());
                var binding = Pattern.compile("本轮绑定码 ([0-9a-f]{64})").matcher(message.input());
                assertTrue(binding.find());
                var data = sample(binding.group(1)).put("body", LINKED.replace(BEFORE, AFTER));
                ((ObjectNode) data.get("estimate")).put("basis", basis);
                var checks = data.putObject("selfCheck").put("argument", true).put("impact", true).put("stopping", true);
                var reply = JSON.createObjectNode().put("status", "COMPLETE")
                        .put("summary", "已复核本稿。总体录用率未知。").put("quote", "已复核本稿。");
                var gaps = reply.putArray("gaps");
                switch (++round) {
                    case 1 -> checks.put("impact", false);
                    case 2 -> {
                        data.put("stop", "continue");
                        checks.put("stopping", false);
                        gaps.add("修订是否可以采用尚未确认。");
                    }
                    case 3 -> ((ObjectNode) data.get("estimate")).put("low", 34);
                    case 4 -> { }
                    default -> fail("Unexpected optimization attempt");
                }
                reply.set("data", data);
                return reply.toString();
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(3, stage, 4, new ProofStage()), ignored -> {})) {
            result = pilot.start(ready, 35, context.revision(), channel).toCompletableFuture().get();
        }
        assertEquals(4, channel.round, result.gaps()::toString);
        var rounds = result.history().stream().skip(ready.history().size())
                .filter(e -> e.step() == 3 && e.report() != null).toList();
        assertEquals(4, rounds.size());
        for (var event : rounds.subList(0, 3)) {
            assertEquals(ResearchRun.Action.RETRY, event.action());
            assertTrue(event.report().receipts().isEmpty());
            assertEquals(context.revision(), event.report().revision());
        }
        assertTrue(rounds.get(1).gaps().contains("修订是否可以采用尚未确认。"));
        var passed = rounds.getLast();
        assertEquals(ResearchRun.Action.PASS, passed.action());
        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        assertEquals(result, reopened.run(id).orElseThrow());
        assertEquals(2, reopened.store().open(id).versions().size());
        assertEquals(LINKED.replace(BEFORE, AFTER), reopened.draft(id).orElseThrow().body());
        assertTrue(OptimizeStage.searchReport(reopened, id, passed).orElseThrow().contains(basis));
    }

    @Test void coordinatorApprovalFollowsTheCurrentAnswerAndBindsTheCommittedRevision() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start(JournalStageTest.sample(), LINKED, false);
        var data = bound(context).put("body", LINKED.replace(BEFORE, AFTER).replace("# Proof", "# Argument"))
                .put("deferred", "无").put("impact", "原意见“仍需补充共享情形”已由本版证明解决。");
        var book = context.notebook();
        assertTrue(stage.apply(context, new Stage.Answer(data, "legacy", true), null).receipts().isEmpty());
        assertEquals(1, book.store().open(context.id()).versions().size());
        var now = Instant.now();
        var request = UUID.randomUUID();
        var answer = new Stage.Answer(data, request.toString(), true, now, now, false, StepReport.Meaning.COMPLETE,
                List.of("https://example.org/trees"), null, null, true);
        var verified = stage.apply(context, answer, null);
        assertEquals(List.of(Check.REVISIONS, Check.BUILD, Check.TARGET),
                verified.receipts().stream().map(StepReport.Receipt::check).toList(), verified.gaps().toString());
        var receipt = verified.receipts().getFirst();
        byte[] bytes = book.store().readCommittedEvidence(context.id(), receipt.location()).orElseThrow();
        assertEquals("optimization-" + sha(bytes), receipt.source());
        var report = JSON.readTree(bytes);
        assertEquals(context.revision(), report.path("fromRevision").textValue());
        assertEquals(verified.revision(), report.path("revision").textValue());
        assertEquals(context.run().pending().id(), report.path("attempt").textValue());
        assertEquals(data.get("estimate"), report.at("/comparison/estimate"));
        assertEquals(data.get("impact"), report.at("/comparison/impact"));
        var sealed = new StepReport(verified.revision(), "本轮达标。旧稿仍需补充的情形已解决。",
                StepReport.Meaning.COMPLETE, "本轮达标。", verified.gaps(), verified.receipts())
                .withCoordinatorDecision(3, request, sha(JSON.writeValueAsBytes(data)));
        assertEquals(receipt, sealed.receipts().getFirst());
        var saved = book.saveRun(context.id(), context.run().finish(context.run().pending().id(), verified.revision(), sealed));
        assertEquals(4, saved.step());
        assertTrue(OptimizeStage.searchReport(book, context.id(), saved.history().getLast()).isPresent());
    }

    private ObjectNode review(Stage.Context context) throws IOException {
        var data = bound(context).put("body", LINKED.replace(BEFORE, AFTER)).put("before", AFTER)
                .put("impact", "原论证已经覆盖共享路径的情况").put("assessment", "核对同刊短文后维持本稿估计");
        var choice = JournalStage.firstChoice(context);
        if (choice.low() < 0) {
            exhausted(data.putNull("estimate")).put("assessment", "同刊短文不足以可靠估计本稿的录用概率");
            ((ObjectNode) data.path("closure")).put("risks", "录用概率未知，编辑可能认为贡献过窄");
        } else {
            data.putObject("estimate").put("low", choice.low()).put("high", choice.high())
                    .put("basis", choice.basis()).put("uncertainty", choice.uncertainty());
            if (choice.low() < context.targetPercent()) exhausted(data);
        }
        return data;
    }

    @Test void sameEditionReviewPreservesTheVerbatimFirstChoiceEvidenceInItsOriginalLanguage() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        var primary = (ObjectNode) survey.at("/routes/0");
        String finding = "The journal recently published comparable short proofs on trees.";
        String uncertainty = "Only a small sample was available.";
        primary.put("本稿录用区间", "35-44").put("不确定性", uncertainty)
                .put("录用估计来源", primary.path("录用估计来源").asText().replace("合成检索依据 录用估计", finding));
        JournalSubmission.validate(survey);
        var context = start(survey, LINKED.replace(BEFORE, AFTER), true);
        var data = review(context);
        assertTrue(data.at("/estimate/basis").asText().endsWith(finding));
        assertEquals(uncertainty, data.at("/estimate/uncertainty").asText());
        ManuscriptSubmission.validate(3, data);
        var now = Instant.now();
        var translated = data.deepCopy();
        ((ObjectNode) translated.path("estimate")).put("uncertainty", "可用样本较少");
        var changed = data.deepCopy().put("body", data.path("body").asText().replace("We study", "We examine"));
        for (var invalid : List.of(translated, changed)) {
            ManuscriptSubmission.validate(3, invalid);
            var attempted = new Stage.Answer(invalid, UUID.randomUUID().toString(), true, now, now, false,
                    StepReport.Meaning.COMPLETE, List.of("https://synthetic.invalid/evidence"), null, null, true);
            assertTrue(stage.apply(context, attempted, null).receipts().isEmpty());
        }
        for (String field : List.of("basis", "uncertainty")) {
            var missing = data.deepCopy();
            ((ObjectNode) missing.path("estimate")).put(field, " ");
            assertThrows(IOException.class, () -> ManuscriptSubmission.validate(3, missing));
            var fresh = sample("bound");
            ((ObjectNode) fresh.path("estimate")).put(field, data.at("/estimate/" + field).textValue());
            assertThrows(IOException.class, () -> ManuscriptSubmission.validate(3, fresh));
        }
        var answer = new Stage.Answer(data, UUID.randomUUID().toString(), true, now, now, false,
                StepReport.Meaning.COMPLETE, List.of("https://synthetic.invalid/evidence"), null, null, true);
        var evidence = stage.apply(context, answer, null);
        assertEquals(List.of(Check.REVISIONS, Check.BUILD, Check.TARGET),
                evidence.receipts().stream().map(StepReport.Receipt::check).toList(), evidence.gaps()::toString);
        assertEquals(context.revision(), evidence.revision());
        var store = context.notebook().store();
        assertEquals(1, store.open(context.id()).versions().size());
        var report = JSON.readTree(store.readCommittedEvidence(context.id(), evidence.receipts().getFirst().location())
                .orElseThrow());
        assertEquals(data.path("estimate"), report.path("priorEstimate"));
        assertEquals(data.path("estimate"), report.at("/comparison/estimate"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"35-44", "21-39", "无法估计"})
    void firstReviewCanCloseOnTheVerifiedCurrentEditionWithoutInventingAnEdit(String range) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        ((ObjectNode) survey.at("/routes/0")).put("本稿录用区间", range);
        var context = start(survey, LINKED.replace(BEFORE, AFTER), true);
        var book = context.notebook();
        assertTrue(book.articleBuildVerified(context.id(), 1));
        var data = review(context);
        var evidence = apply(context, data);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(context.revision(), evidence.revision());
        assertEquals(1, book.store().open(context.id()).versions().size());
        var ending = range.equals("35-44") ? Check.TARGET : Check.EXHAUSTED;
        assertEquals(List.of(Check.REVISIONS, Check.BUILD, ending),
                evidence.receipts().stream().map(StepReport.Receipt::check).toList());
        assertEquals("editions/v001/build.json", evidence.receipts().get(1).location());
        var report = JSON.readTree(book.store().readEvidence(context.id(), evidence.receipts().getFirst().location()).orElseThrow());
        assertEquals(context.revision(), report.path("fromRevision").asText());
        assertEquals(context.revision(), report.path("revision").asText());
        assertEquals(AFTER, report.at("/comparison/before").asText());
        assertEquals(AFTER, report.at("/comparison/after").asText());
        assertEquals(data.path("estimate"), report.path("priorEstimate"));
        assertEquals(data.path("estimate"), report.at("/comparison/estimate"));
        var saved = book.saveRun(context.id(), finish(context, evidence));
        assertEquals(4, saved.step());
        assertTrue(OptimizeStage.searchReport(book, context.id(), saved.history().getLast()).orElseThrow().contains("同版复核"));
    }

    @Test void firstReviewCanWithdrawAnUnsupportedSurveyEstimateWithoutClaimingTheTarget() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        ((ObjectNode) survey.at("/routes/0")).put("本稿录用区间", "35-44");
        var context = start(survey, LINKED.replace(BEFORE, AFTER), true);
        var data = review(context);
        var prior = data.get("estimate");
        exhausted(data.putNull("estimate")).put("assessment", "复核发现样本均属特邀稿，无法估计普通稿录用概率。");
        ((ObjectNode) data.get("closure")).put("risks", "录用概率未知，按未达目标记录。");
        ManuscriptSubmission.validate(3, data);
        assertTrue(stage.apply(context, new Stage.Answer(data, "legacy", true), null).receipts().isEmpty());

        var now = Instant.now();
        var answer = new Stage.Answer(data, UUID.randomUUID().toString(), true, now, now, false,
                StepReport.Meaning.COMPLETE, List.of("https://example.org/trees"), null, null, true);
        var evidence = stage.apply(context, answer, null);
        assertEquals(List.of(Check.REVISIONS, Check.BUILD, Check.EXHAUSTED),
                evidence.receipts().stream().map(StepReport.Receipt::check).toList(), evidence.gaps()::toString);
        var store = context.notebook().store();
        assertEquals(1, store.open(context.id()).versions().size());
        var report = JSON.readTree(store.readCommittedEvidence(context.id(), evidence.receipts().getFirst().location())
                .orElseThrow());
        assertEquals(prior, report.path("priorEstimate"));
        assertTrue(report.at("/comparison/estimate").isNull());
        assertEquals(data.get("assessment"), report.at("/comparison/assessment"));

        var retry = context.notebook().saveRun(context.id(), finish(context, evidence, "核查尚未完成。"));
        assertEquals(3, retry.step());
        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        var ready = reopened.run(context.id()).orElseThrow();
        var next = reopened.saveRun(context.id(), ready.dispatch(context.revision(), context.run().pending().rulesVersion()));
        var again = new Stage.Context(reopened, HOME, profile, next, 1, 35, context.revision());
        var stale = review(again);
        assertEquals(prior, stale.get("estimate"));
        var replay = new Stage.Answer(stale, UUID.randomUUID().toString(), true, now, now, false,
                StepReport.Meaning.COMPLETE, List.of("https://example.org/trees"), null, null, true);
        var denied = stage.apply(again, replay, null);
        assertTrue(denied.receipts().isEmpty(), denied.receipts()::toString);
        var prompt = stage.context(again);
        assertTrue(prompt.contains("\"previous\":null"));
        assertTrue(prompt.contains("\"estimateWithdrawn\":true"));
        var closure = data.deepCopy().put("binding", stale.get("binding").textValue());
        var corrected = stage.apply(again, new Stage.Answer(closure, UUID.randomUUID().toString(), true, now, now,
                false, StepReport.Meaning.COMPLETE, List.of("https://example.org/trees"), null, null, true), null);
        assertEquals(List.of(Check.REVISIONS, Check.BUILD, Check.EXHAUSTED),
                corrected.receipts().stream().map(StepReport.Receipt::check).toList(), corrected.gaps()::toString);
        assertEquals(1, reopened.store().open(context.id()).versions().size());
    }

    @Test void firstReviewStillRequiresAnArchivedBuild() throws Exception {
        var context = start(JournalStageTest.sample(), LINKED.replace(BEFORE, AFTER), false);
        var evidence = apply(context, review(context));
        assertTrue(evidence.receipts().isEmpty());
        assertTrue(evidence.gaps().getFirst().contains("编译记录"));
    }

    @Test void aFirstReviewCannotInventAnImprovementOrLeaveWorkOpen() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start(JournalStageTest.sample(), LINKED.replace(BEFORE, AFTER), true);
        var data = review(context);
        var target = data.deepCopy().put("stop", "target").putNull("closure");
        var inflated = target.deepCopy();
        ((ObjectNode) inflated.path("estimate")).put("low", 35);
        var changedBasis = data.deepCopy();
        ((ObjectNode) changedBasis.path("estimate")).put("basis", "另行改写核查依据");
        var incomplete = data.deepCopy();
        ((ObjectNode) incomplete.path("closure")).remove("risks");
        for (var invalid : List.of(target, inflated, changedBasis, incomplete,
                data.deepCopy().put("before", CLAIM), data.deepCopy().put("support", BEFORE),
                data.deepCopy().put("stop", "continue").putNull("closure"))) {
            var blocked = apply(context, invalid);
            assertTrue(blocked.receipts().isEmpty());
            assertFalse(blocked.gaps().isEmpty());
        }
        var unsearched = new Stage.Answer(data, "review", false, Instant.now(), Instant.now(), false,
                StepReport.Meaning.COMPLETE, List.of(), null, null, true);
        assertTrue(stage.apply(context, unsearched, null).receipts().isEmpty());
        var pending = new Stage.Answer(data, "review", true, Instant.now(), Instant.now(), false, StepReport.Meaning.INCOMPLETE);
        assertTrue(stage.apply(context, pending, null).receipts().isEmpty());
        assertEquals(1, context.notebook().store().open(context.id()).versions().size());
    }

    @Test void retryAfterAnUnresolvedReviewDoesNotTreatItAsAnActualEdit() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        ((ObjectNode) survey.at("/routes/0")).put("本稿录用区间", "35-44");
        var context = start(survey, LINKED.replace(BEFORE, AFTER), true);
        var evidence = apply(context, review(context));
        assertTrue(evidence.gaps().isEmpty());
        var retry = finish(context, evidence, "核查尚未完成。");
        assertEquals(3, retry.step());
        var book = context.notebook();
        var next = book.saveRun(context.id(), retry.dispatch(context.revision(), context.run().pending().rulesVersion()));
        var again = new Stage.Context(book, HOME, profile, next, 1, 35, context.revision());
        assertTrue(stage.context(again).contains("\"previous\":null"));
        var done = apply(again, review(again));
        assertEquals(4, finish(again, done).step());
        assertEquals(1, book.store().open(context.id()).versions().size());
    }

    @Test void aNewLayoutKeepsOnlyTheCheckedVenueAndCurrentPageCountForBothReviewers() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var first = start(JournalStageTest.sample(), LINKED, false);
        var book = first.notebook();
        assertFalse(PublicationFit.context(first).contains("PDF 共"));
        book.saveArticle(first.id(), 1, TITLE, LINKED.replace(BEFORE, AFTER));
        String revision = Stage.revisionOf(book, first.id());
        var retry = first.run().finish(first.run().pending().id(), revision, StepReport.unverified(revision, "请复核新稿"));
        var next = book.saveRun(first.id(), retry.dispatch(revision, first.run().pending().rulesVersion()));
        var current = new Stage.Context(book, HOME, profile, next, 2, 35, revision);
        var choice = JournalStage.firstChoice(current);
        var layout = "第 2 版本机编译的 PDF 共 " + book.verifiedPageCount(first.id(), 2).orElseThrow() + " 页";
        assertTrue(stage.context(current).contains(layout));
        var review = new ReviewStage();
        for (boolean blind : List.of(true, false)) {
            String matter = review.material(current, blind);
            assertTrue(matter.contains(choice.journal()) && matter.contains(choice.route()));
            assertFalse(matter.contains(choice.basis()));
            assertFalse(matter.contains(profile.toString()));
            assertTrue(review.format(current, blind).contains(layout));
        }
        assertTrue(PublicationFit.context(current).contains(layout));
        assertTrue(PublicationFit.layout(4, java.util.OptionalInt.of(10001)).contains("10001 页"));
    }

    @Test void anOlderSelectionCannotCertifyTheCurrentUnchangedDraft() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        ((ObjectNode) survey.at("/routes/0")).put("本稿录用区间", "35-44");
        var context = start(survey, LINKED, false);
        var book = context.notebook();
        book.saveArticle(context.id(), 1, TITLE, LINKED.replace(BEFORE, AFTER));
        var revision = Stage.revisionOf(book, context.id());
        var retry = context.run().finish(context.run().pending().id(), revision, StepReport.unverified(revision, "请复核新稿"));
        var next = book.saveRun(context.id(), retry.dispatch(revision, context.run().pending().rulesVersion()));
        var current = new Stage.Context(book, HOME, profile, next, 2, 35, revision);
        assertEquals(context.revision(), JournalStage.firstChoice(current).revision());
        var data = review(current);
        assertEquals(35, data.at("/estimate/low").intValue());
        assertTrue(apply(current, data).receipts().isEmpty());
        var verified = apply(current, exhausted(data.putNull("estimate"))
                .put("assessment", "选刊估计来自旧稿，本版没有可用个案估计，按未达目标记录。"));
        assertTrue(verified.gaps().isEmpty(), verified.gaps()::toString);
        assertEquals(Check.EXHAUSTED, verified.receipts().getLast().check());
        var archived = JSON.readTree(book.store().readCommittedEvidence(context.id(),
                verified.receipts().getFirst().location()).orElseThrow());
        assertTrue(archived.path("priorEstimate").isNull());
        assertEquals(context.revision(), archived.at("/firstChoice/revision").textValue());
        assertEquals(2, book.store().open(context.id()).versions().size());
    }

    @Test void explicitSkipAllowsOnlyMainlineClosureWithoutAnotherVerifiedSelection() throws Exception {
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add(TITLE, "Is a path unique?").id(), "stable", 1).id();
        book.saveDraft(id, TITLE, BODY);
        var revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 2, 1).dispatch(revision, "journal");
        run = run.finish(run.pending().id(), StepReport.unverified(revision, "未确认"));
        run = run.skip().dispatch(revision, "optimize");
        book.saveRun(id, run);
        var context = new Stage.Context(book, HOME, profile, run, 1, 35, revision);
        assertTrue(stage.context(context).contains("\"firstChoice\":null"));
        var data = bound(context);
        assertFalse(apply(context, data).gaps().isEmpty());
        data.putNull("journal").putNull("route");
        assertFalse(apply(context, data).gaps().isEmpty());
        assertEquals(1, book.store().open(id).versions().size());
        var proposal = OptimizeStageProposal.read(exhausted(data.putNull("estimate")),
                data.path("binding").asText(), null, 35);
        assertEquals(Check.EXHAUSTED, proposal.ending(35));
    }

    @Test void anActualCompilerLineErrorKeepsTheVerifiedEditionAndRequestsCorrection() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start(JournalStageTest.sample(), LINKED, true);
        var body = LINKED.replace(BEFORE, AFTER + "\nThe invalid exponent is $x^2^3$.");
        var data = bound(context).put("body", body);
        ManuscriptSubmission.validate(3, data);
        assertTrue(TexPreflight.inspect(ArticleSource.write(TITLE, body)).issues().isEmpty());
        var result = apply(context, data);
        assertFalse(result.requiresPlayer());
        assertEquals(List.of("修订稿第 12 行排版未通过，请核对该行的文字、公式定界符和命令后重新交稿。"), result.gaps());
        assertTrue(result.receipts().isEmpty());
        assertEquals(context.revision(), context.currentRevision());
        assertTrue(context.notebook().articleBuildVerified(context.id(), 1));
        assertEquals(LINKED, context.notebook().draft(context.id()).orElseThrow().body());
    }

    @Test void localOptimizationCanImproveTheProofButCannotRebindTheCitationWithoutSearching() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var book = new Notebook(HOME, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add(TITLE, "Is a path unique?").id(), "stable", 1).id();
        book.saveArticle(id, 0, TITLE, LINKED);
        var revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 2, 1).dispatch(revision, "journal");
        run = run.finish(run.pending().id(), StepReport.unverified(revision, "未确认")).skip().dispatch(revision, "optimize");
        book.saveRun(id, run);
        var context = new Stage.Context(book, HOME, profile, run, 1, 35, revision);
        var pdf = Files.write(profile.resolve("local-source.pdf"), PaperPdf.draft("Example", "Every tree is connected."));
        String form = "操作=登记\n编号=S1\n题名=Trees\n来源=https://example.org/trees\n版本=v1\n页码=1\nPDF=" + pdf;
        assertTrue(SourceDesk.save(book, id, 1, HOME, profile, form).contains("已登记"));
        var data = exhausted(bound(context).putNull("journal").putNull("route").putNull("estimate"));
        String revised = LINKED.replace(BEFORE, AFTER);
        var now = Instant.now();
        var answer = new Stage.Answer(data, "writer", false, now, now, false, StepReport.Meaning.COMPLETE,
                List.of(), null, null, true);
        data.put("body", revised.replace("example.org/trees", "example.org/new-source"));
        assertEquals(List.of(RegisteredEvidence.REFRESH), stage.apply(context, answer, null).gaps());
        assertEquals(revision, context.currentRevision());
        data.put("body", revised);
        var evidence = stage.apply(context, answer, null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        var result = book.saveRun(id, finish(context, evidence));
        var report = OptimizeStage.searchReport(book, id, result.history().getLast()).orElseThrow();
        assertTrue(report.contains("本轮沿用第 1 版的登记原文"));
        assertFalse(report.contains(pdf.getFileName().toString()));
        assertEquals(revised, book.draft(id, 2).orElseThrow().body());
    }

    @Test void rejectedTypesettingPreflightIsRepairableWithoutLocalIntervention() throws Exception {
        var context = start(JournalStageTest.sample(), LINKED, false);
        var body = LINKED.replace(BEFORE, AFTER + " See ../synthetic.dat for details.");
        var data = bound(context).put("body", body);
        ManuscriptSubmission.validate(3, data);
        var result = apply(context, data);
        assertFalse(result.requiresPlayer());
        assertEquals(List.of("修订稿未通过本机排版预检，请核对公式定界符、命令和外部路径。"), result.gaps());
        assertTrue(result.receipts().isEmpty());
        assertEquals(context.revision(), context.currentRevision());
        assertEquals(LINKED, context.notebook().draft(context.id()).orElseThrow().body());
    }

    @Test void missingTypesetterPausesOptimizationAndRecoversTheUnpublishedCandidate() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(TexCompiler.available(), "Requires an unprovisioned TeX environment");
        var context = start(JournalStageTest.sample(), LINKED, false);
        var body = LINKED.replace(BEFORE, AFTER);
        var result = apply(context, bound(context).put("body", body));
        assertTrue(result.requiresPlayer());
        assertTrue(result.receipts().isEmpty());
        assertTrue(result.gaps().contains(TexCompiler.Unavailable.NOTICE));
        assertTrue(result.gaps().getLast().contains("载入待修稿"));
        assertEquals(context.revision(), context.currentRevision());
        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        assertEquals(LINKED, reopened.draft(context.id()).orElseThrow().body());
        assertEquals(new Notebook.Draft(TITLE, body),
                RevisionRecovery.load(reopened, context.id(), 1, profile).orElseThrow());
    }

    @Test void detachedCitationCannotBeSavedAsAnOptimizedEdition() throws Exception {
        var context = start(JournalStageTest.sample(), LINKED, false);
        var data = bound(context);
        for (String suffix : List.of(". [1]", ".\n[1]")) {
            var detached = LINKED.replace(BEFORE, AFTER).replace(" as in [1].", suffix);
            var result = apply(context, data.put("body", detached));
            assertEquals(1, context.notebook().store().open(context.id()).versions().size());
            assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("C1")));
            assertTrue(result.receipts().isEmpty());
            assertEquals(LINKED, context.notebook().draft(context.id()).orElseThrow().body());
        }
    }

    @Test void optimizationPreservesAnAuditableBibliographyWhileLegacyDraftsCanStillBeRepaired() throws IOException {
        var original = new Notebook.Draft(TITLE, LINKED);
        var legacy = new Notebook.Draft(TITLE, BODY);
        var withoutUrl = read(sample("bound"));
        assertThrows(ReferenceStageInventory.Missing.class, () -> withoutUrl.verifyChange(original, null));
        var fixed = OptimizeStageProposal.read(sample("bound").put("body", LINKED.replace(BEFORE, AFTER)),
                "bound", CHOICE, 35);
        fixed.verifyChange(legacy, null);
        fixed.verifyChange(original, null);
        fixed.verifyChange(original, fixed.comparison());
    }

    @Test void changedPlanOrInstructionNeverOverwritesTheArticle() throws Exception {
        var context = start();
        var data = bound(context);
        var book = context.notebook();
        String id = context.id();
        assertFalse(stage.needsIndependent(context));
        assertFalse(apply(context, data.deepCopy().put("before", "Not from this paper.")).gaps().isEmpty());
        var template = VenueDesk.template(book, id, 1, HOME, profile);
        VenueDesk.save(book, id, 1, HOME, profile, template.replace("首投=自动", "首投=Example 2 | regular"));
        assertEquals("Example 2", JournalStage.firstChoice(context).journal());
        assertFalse(apply(context, data).gaps().isEmpty());
        book.saveRun(id, context.run().instruct("late", "更正主定理"));
        assertThrows(IOException.class, () -> apply(context, data));
        assertEquals(1, book.store().open(id).versions().size());
        assertEquals(BODY, book.draft(id).orElseThrow().body());
    }

    @Test void restartingAfterAManualJournalSwitchPreservesTheEditButRequiresANewComparison() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var selection = JournalStageTest.sample();
        ((ObjectNode) selection.at("/routes/1")).put("本稿录用区间", "12-23");
        var first = start(selection);
        var book = first.notebook();
        var id = first.id();
        var edited = apply(first, bound(first).put("stop", "continue"));
        var retry = finish(first, edited);
        var original = retry.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, original.action());
        var rules = first.run().pending().rulesVersion();
        var pending = book.saveRun(id, retry.dispatch(edited.revision(), rules));
        var old = new Stage.Context(book, HOME, profile, pending, 2, 35, edited.revision());
        var late = bound(old);
        assertTrue(stage.context(old).contains(BEFORE));
        var sources = OptimizeStage.searchReport(book, id, original).orElseThrow();

        // Settle the interrupted request before editing the latest edition's local survey.
        var attempt = pending.pending().id();
        var paused = book.saveRun(id, pending.pause().interrupted(attempt, "请求已中断"));
        var survey = VenueDesk.template(book, id, 1, HOME, profile).split("\n", 2)[1];
        var token = VenueDesk.template(book, id, 2, HOME, profile).lines().findFirst().orElseThrow();
        var saved = VenueDesk.save(book, id, 2, HOME, profile,
                token + "\n" + survey.replace("首投=自动", "首投=Example 2 | regular"));
        assertTrue(saved.startsWith("已保存第 2 版选刊表"), saved);

        var reopened = new Notebook(HOME, profile, profile.resolve("collection"));
        var restored = reopened.run(id).orElseThrow();
        assertEquals(paused, restored);
        var revision = Stage.revisionOf(reopened, id);
        assertEquals(edited.revision(), revision);
        var current = reopened.saveRun(id, restored.recover().resume().dispatch(revision, rules));
        var next = new Stage.Context(reopened, HOME, profile, current, 2, 35, revision);
        var choice = JournalStage.firstChoice(next);
        assertEquals("Example 2", choice.journal());
        assertEquals(revision, choice.revision());
        assertEquals(12, choice.low());
        assertTrue(stage.context(next).contains("\"previous\":null"));
        assertEquals(current, current.finish(attempt, original.report()));
        assertThrows(IOException.class, () -> apply(old, late));
        assertTrue(apply(next, late).receipts().isEmpty());
        var proposal = bound(next).put("journal", choice.journal());
        assertTrue(apply(next, proposal).receipts().isEmpty());
        assertEquals(current, reopened.run(id).orElseThrow());
        assertEquals(2, reopened.store().open(id).versions().size());

        String before = "Connectivity gives existence.";
        String after = "Connectivity gives a walk. Removing each closed subwalk yields a simple path.";
        var body = BODY.replace(BEFORE, AFTER).replace(before, after);
        proposal.put("body", body).put("before", before).put("after", after)
                .put("weakness", "连通性到简单路径的推导过简").put("impact", "补充删去闭游走的构造")
                .put("assessment", "新刊短文注重构造，补充路径存在性的说明后更为完整");
        var result = apply(next, proposal);
        assertTrue(result.gaps().isEmpty(), result.gaps().toString());
        var passed = reopened.saveRun(id, finish(next, result));
        assertEquals(4, passed.step());
        var location = result.receipts().stream().filter(r -> r.check() == Check.REVISIONS)
                .findFirst().orElseThrow().location();
        var report = JSON.readTree(reopened.store().readCommittedEvidence(id, location, 512 * 1024).orElseThrow());
        assertEquals("Example 2", report.at("/firstChoice/journal").asText());
        assertEquals(12, report.at("/priorEstimate/low").asInt());
        assertEquals(revision, report.path("fromRevision").asText());
        assertEquals(sources, OptimizeStage.searchReport(reopened, id, original).orElseThrow());
        assertTrue(reopened.articleBuildVerified(id, 2));
        assertTrue(reopened.articleBuildVerified(id, 3));
        assertEquals(body, reopened.draft(id).orElseThrow().body());
        assertEquals(choice, JournalStage.firstChoice(new Stage.Context(reopened, HOME, profile, passed,
                3, 35, result.revision())));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void realSelectionBuildAndArchiveAreRequiredBeforeConcluding() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start();
        var data = bound(context);
        data.put("assessment", "路径重叠风险降低，私人投稿号 PRIVATE-SAMPLE");
        var sources = data.putObject("sources");
        sources.putArray("estimate").add("https://example.invalid/Proof?lang=en#details");
        sources.putArray("policy").add("https://example.invalid/guide?session=hidden");
        sources.putArray("comparable").add("https://example.invalid/other");
        var answer = new Stage.Answer(data, "coordinator", true, Instant.now(), Instant.now(), false,
                StepReport.Meaning.COMPLETE, List.of("https://EXAMPLE.invalid/Proof", "https://synthetic.invalid/evidence",
                "https://example.invalid/Proof?discard=private", "https://localhost/private"), null, null, true);
        var evidence = stage.apply(context, answer, null);
        var book = context.notebook();
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        assertEquals(Set.of(Check.BUILD, Check.REVISIONS, Check.TARGET),
                evidence.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        assertEquals(context.currentRevision(), evidence.revision());
        assertEquals(3, finish(context, evidence, "改稿完成，本稿录用估计下界仍未达到目标。").step());
        assertEquals(4, finish(context, evidence).step());
        assertEquals(context.run(), book.run(context.id()).orElseThrow());
        assertTrue(book.articleBuildVerified(context.id(), 2));
        assertEquals(BODY.replace(BEFORE, AFTER), book.draft(context.id()).orElseThrow().body());
        var report = JSON.readTree(book.store().readEvidence(context.id(), evidence.receipts().getFirst().location()).orElseThrow());
        assertEquals(context.revision(), report.get("fromRevision").asText());
        assertEquals(BEFORE, report.at("/comparison/before").asText());
        assertEquals(AFTER, report.at("/comparison/after").asText());
        assertEquals(21, report.at("/priorEstimate/low").asInt());
        assertEquals(35, report.at("/comparison/estimate/low").asInt());
        var pages = searchReport(context, evidence);
        assertTrue(pages.contains("21% 至 39%"));
        assertTrue(pages.contains("35% 至 44%"));
        assertTrue(pages.contains("下界变化 14 个百分点，上界变化 5 个百分点"));
        assertTrue(pages.contains("本轮估计依据 | `https://example.invalid/Proof` | 检索页 1"));
        assertTrue(pages.contains("选刊表估计依据 | `https://synthetic.invalid/evidence` | 检索页 2"));
        assertTrue(pages.contains("选刊表政策 · AI 研究 | `https://synthetic.invalid/evidence` | 检索页 2"));
        assertTrue(pages.contains("本轮同类论文 | `https://example.invalid/other` | 待核对"));
        assertTrue(pages.contains("本轮政策含无法公开比对的网址"));
        assertFalse(pages.contains("检索页 3"));
        for (var secret : List.of("localhost", "hidden", "private", "details", "lang=en", "PRIVATE-SAMPLE"))
            assertFalse(pages.contains(secret), secret);
        var finished = finish(context, evidence);
        var event = finished.history().getLast();
        assertThrows(IOException.class, () -> OptimizeStage.searchReport(book, context.id(), event));
        book.saveRun(context.id(), finished);
        assertEquals(pages, OptimizeStage.searchReport(book, context.id(), event).orElseThrow());
        var receipt = evidence.receipts().getFirst();
        var file = receipt.location().replace(".json", "-sources.md");
        book.store().saveEvidence(context.id(), file, "擅自替换".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> OptimizeStage.searchReport(book, context.id(), event));
    }

    @Test void aFailedExitCannotBePromotedToAnIntermediateEdition() throws Exception {
        var context = start();
        var insufficient = bound(context);
        ((ObjectNode) insufficient.path("estimate")).put("low", 34);
        var book = context.notebook();
        for (var rejected : List.of(insufficient, bound(context).putNull("estimate"), exhausted(bound(context)))) {
            var evidence = apply(context, rejected);
            assertTrue(evidence.receipts().isEmpty());
            assertFalse(evidence.gaps().isEmpty());
            assertEquals(context.revision(), evidence.revision());
        }
        var pending = bound(context).put("stop", "continue");
        for (var unapproved : List.of(new Stage.Answer(bound(context), "legacy", true),
                new Stage.Answer(pending, "unconfirmed", true, Instant.now(), Instant.now(), false,
                        StepReport.Meaning.INCOMPLETE), new Stage.Answer(pending, "contradictory", true,
                        Instant.now(), Instant.now(), false, StepReport.Meaning.COMPLETE, List.of(), null, null, true))) {
            var result = stage.apply(context, unapproved, null);
            assertTrue(result.receipts().isEmpty());
            assertFalse(result.gaps().isEmpty());
        }
        assertEquals(1, book.store().open(context.id()).versions().size());
        assertEquals(BODY, book.draft(context.id()).orElseThrow().body());
        assertEquals(context.revision(), context.currentRevision());
    }

    @Test void aVerifiedClosureMayReportMissingTheGoalButCannotExcuseUnfinishedProofs() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start();
        var data = exhausted(bound(context));
        ((ObjectNode) data.path("estimate")).put("low", 30);
        var evidence = apply(context, data);
        assertEquals(Check.EXHAUSTED, evidence.receipts().getLast().check());
        assertEquals(3, finish(context, evidence, "本稿估计尚未达到目标，证明尚未完成。").step());
        assertEquals(3, finish(context, evidence, "主证明尚未达标，初步修订完成。").step());
        assertEquals(3, finish(context, evidence, "主线已讲透，尚未达目标，仍需补充例外情况。").step());
        assertEquals(4, finish(context, evidence, "主线已讲透，录用率尚未达到目标，但无实质改进空间。").step());
        var completed = finish(context, evidence, "本稿估计尚未达到 35% 的录用目标，但主线已讲透，无实质改进空间。");
        assertEquals(4, completed.step());
        var saved = context.notebook().saveRun(context.id(), completed);
        assertEquals(4, saved.step());
    }

    private static String searchReport(Stage.Context context, Stage.Evidence evidence) throws IOException {
        var receipt = evidence.receipts().getFirst();
        var file = receipt.location().replace(".json", "-sources.md");
        var text = Files.readString(context.notebook().store().open(context.id()).directory().resolve(file));
        assertTrue(text.contains(Path.of(receipt.location()).getFileName().toString()));
        return text;
    }

    @Test void aLargeComparisonKeepsItsLastVerifiedPageAndIgnoresPrivateLinks() throws Exception {
        var context = start();
        var data = sample("bound");
        var links = data.putObject("sources").putArray("estimate");
        var pages = IntStream.rangeClosed(1, 200).mapToObj(i -> "https://example.org/paper-" + i).toList();
        pages.forEach(links::add);
        links.add("https://example.org/private?session=hidden");
        var answer = new Stage.Answer(data, "coordinator", true, Instant.now(), Instant.now(),
                false, StepReport.Meaning.COMPLETE, pages);
        var comparison = read(data).comparison();
        int round = context.run().history().size();
        String search = OptimizeStageSearchReport.render(context, answer, null, null, comparison, false, round);
        assertTrue(search.contains("本轮估计依据 | `https://example.org/paper-200` | 检索页 200"));
        assertTrue(search.contains("本轮估计依据含无法公开比对的网址"));
        assertFalse(search.contains("hidden"));

        // This explanatory field is archived with the revision but never shown in the source table.
        var event = context.run().pending();
        var report = JSON.createObjectNode().put("attempt", event.id()).put("rulesVersion", event.rulesVersion())
                .put("revision", context.revision()).put("searchDigest", sha(search.getBytes(UTF_8)));
        ObjectNode notes = JSON.valueToTree(comparison);
        report.set("comparison", notes.put("deferred", "Other tree case ".repeat(1_260_000)));
        byte[] bytes = JSON.writeValueAsBytes(report);
        var book = context.notebook();
        String location = "research/optimization/round-" + round;
        book.store().saveEvidence(context.id(), location + ".json", bytes);
        book.store().saveEvidence(context.id(), location + "-sources.md", search.getBytes(UTF_8));
        var receipt = new StepReport.Receipt(Check.REVISIONS, context.revision(), "optimization-" + sha(bytes),
                location + ".json");
        var retry = book.saveRun(context.id(), context.run().finish(event.id(), new StepReport(context.revision(),
                "需要复核", StepReport.Meaning.INCOMPLETE, "需要复核", List.of("复核主线"), List.of(receipt))));
        assertEquals(search, OptimizeStage.searchReport(book, context.id(), retry.history().getLast()).orElseThrow());
    }

    @Test void realUnknownSurveyCanCloseWithDocumentedRisksEvenWhenNoPagesWereReturned() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var survey = JournalStageTest.sample();
        ((ObjectNode) survey.at("/routes/0")).put("本稿录用区间", "无法估计")
                .put("不确定性", "没有可比的独立样本").put("AI披露", "未知")
                .put("名额", "未知").put("冷却天数", "未知").put("冷却适用", "未知");
        var context = start(survey);
        var data = bound(context);
        assertTrue(apply(context, data).receipts().isEmpty());
        exhausted(data.putNull("estimate")).put("assessment", "同刊论文样本有限，本稿无法估计");
        var evidence = apply(context, data);
        assertEquals(4, finish(context, evidence).step());
        assertEquals(Set.of(Check.BUILD, Check.REVISIONS, Check.EXHAUSTED),
                evidence.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet()));
        var report = searchReport(context, evidence);
        assertTrue(report.contains("本轮未回传可比对的公开页面"));
        assertTrue(report.contains("AI 披露未查明"));
        assertTrue(report.contains("期刊并行等待上限未查明"));
        assertTrue(report.contains("冷却期或适用条件未查明"));
        assertTrue(report.contains("同刊论文样本有限"));
        assertFalse(report.contains("-1%"));
        assertFalse(report.contains("检索页 1"));
    }

    @Test void retryCanReviewAnActualRevisionWithoutInflatingTheEstimateOrCreatingAnEmptyEdit() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        var context = start();
        var evidence = apply(context, bound(context).put("stop", "continue").putNull("estimate"));
        assertFalse(evidence.gaps().isEmpty());
        assertEquals(2, evidence.receipts().size());
        var run = finish(context, evidence).dispatch(evidence.revision(), "rules");
        assertEquals(3, run.step());
        var book = context.notebook();
        book.saveRun(context.id(), run);
        var retryEvent = run.history().stream().filter(event -> event.action() == ResearchRun.Action.RETRY)
                .findFirst().orElseThrow();
        assertEquals(searchReport(context, evidence),
                OptimizeStage.searchReport(book, context.id(), retryEvent).orElseThrow());
        var retry = new Stage.Context(book, HOME, profile, run, 2, 35, evidence.revision());
        var data = bound(retry);
        assertTrue(stage.context(retry).contains(BEFORE));
        assertTrue(apply(retry, data).receipts().isEmpty());
        var done = apply(retry, exhausted(data.putNull("estimate")));
        assertEquals(4, finish(retry, done).step());
        assertEquals(Check.EXHAUSTED, done.receipts().getLast().check());
        var search = searchReport(retry, done);
        assertTrue(search.contains("同版复核"));
        assertTrue(search.contains("本轮没有可靠的本稿概率"));
        assertTrue(search.contains("本轮未回传可比对的公开页面"));
        assertTrue(search.contains("编辑可能认为贡献过窄"));
        assertFalse(search.contains("检索页 1"));
        assertEquals(2, book.store().open(context.id()).versions().size());
        var file = book.store().open(context.id()).directory().resolve(evidence.receipts().getFirst().location());
        Files.writeString(file, "{}");
        assertThrows(IOException.class, () -> stage.context(retry));
    }
}
