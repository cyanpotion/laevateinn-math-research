package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Evidence;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewStageTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Test void onlyAnEmptyIndependentSearchForTheSameManuscriptAndInstructionsIsTransparent() {
        var attempt = new ResearchRun.Attempt("missing", 6, 1, 1, "v3", "rules", 2, ResearchRun.CallIds.random());
        var next = new ResearchRun.Attempt("next", 6, 2, 1, "v3", "rules", 2, ResearchRun.CallIds.random());
        var empty = StepReport.missingReviewSource("v3");
        var retry = new ResearchRun.Event(ResearchRun.Action.RETRY, 6, 1, attempt, null, empty, List.of());
        assertTrue(ResearchRun.skippedSearch(retry, next));
        for (var other : List.of(new ResearchRun.Attempt("other", 6, 2, 1, "v4", "rules", 2),
                new ResearchRun.Attempt("other", 6, 2, 1, "v3", "newRules", 2),
                new ResearchRun.Attempt("other", 6, 2, 1, "v3", "rules", 3),
                new ResearchRun.Attempt("other", 5, 2, 1, "v3", "rules", 2))) {
            assertFalse(ResearchRun.skippedSearch(retry, other));
        }
        assertFalse(ResearchRun.skippedSearch(new ResearchRun.Event(ResearchRun.Action.RETRY, 6, 1, attempt,
                null, StepReport.localRetry("v3", empty.reply() + "。"), List.of()), next));
        assertFalse(ResearchRun.skippedSearch(new ResearchRun.Event(ResearchRun.Action.RETRY, 6, 1,
                new ResearchRun.Attempt("legacy", 6, 1, 1, "v3", "rules", 2), null, empty, List.of()), next));
    }

    private static final Path HOME = Path.of("");
    private static final String TITLE = "Leaves of a tree";
    private static final String SENTENCE = "Consider a tree with two leaves.";
    private static final String SECOND = "Both leaves are endpoints.";
    private static final String BODY = SENTENCE + "\n" + SECOND;
    private static final String ORIGIN = "https://example.org/trees";
    private static final String CITED = BODY + "\nA leaf has degree one [1].\n\n# References\n"
            + "[1] A. Example, Finite trees (2025). " + ORIGIN;
    private static final String ISSUE = "首行请注明树是有限的";
    private final Stage stage = new ReviewStage();
    @TempDir Path root;

    private Context start() throws IOException, InterruptedException {
        return start(false);
    }

    private Context start(boolean compiled) throws IOException, InterruptedException {
        return start(compiled, 10);
    }

    private Context start(boolean compiled, int limit) throws IOException, InterruptedException {
        return start(compiled, limit, BODY);
    }

    private Context start(boolean compiled, int limit, String body) throws IOException, InterruptedException {
        var book = new Notebook(root, root);
        var paper = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable", limit);
        String id = paper.id();
        if (compiled) book.saveArticle(id, 0, TITLE, body);
        else book.saveDraft(id, TITLE, body);
        var run = ResearchRun.start(id, 4, limit);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch("earlier", "previous");
            run = run.finish(run.pending().id(), StepReport.unverified("earlier", "无本机工具"));
        }
        return reserve(book, LegacySkip.skip(run));
    }

    private Context reserve(Notebook book, ResearchRun ready) throws IOException {
        String id = ready.id();
        String digest = RuleLoader.selected(HOME, root)
                .snapshot(ready.step(), RuleLoader.Role.COORDINATOR).digest();
        var run = ready.dispatch(Stage.revisionOf(book, id), digest);
        book.saveRun(id, run);
        return new Context(book, HOME, root, run, book.store().open(id).versions().size(), 70, run.pending().revision());
    }

    private ResearchRun finish(Context c, Evidence evidence) throws IOException {
        assertEquals(c.run(), c.notebook().run(c.id()).orElseThrow());
        String answer = "本轮核对完毕";
        var meaning = evidence.requiresPlayer() ? StepReport.Meaning.BLOCKED : StepReport.Meaning.COMPLETE;
        var report = new StepReport(evidence.revision(), answer, meaning, answer,
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        return c.run().finish(c.run().pending().id(), c.currentRevision(), report);
    }

    private Context next(Context c, Evidence evidence) throws IOException {
        var ready = finish(c, evidence);
        assertEquals(c.run().step(), ready.step());
        return reserve(new Notebook(root, root), ready);
    }

    private ObjectNode review(Context c, String excerpt) throws IOException {
        var json = JSON.createObjectNode().put("basis", "ref-1").put("excerpt", excerpt)
                .put("review", "核对了第一段及其端点条件").put("noAdvice", true).put("exhausted", true);
        json.putArray("issues");
        var scores = json.putObject("scores");
        for (String line : ReviewDesk.template(c.notebook(), c.id(), c.edition(), HOME, root).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 4.5).put("at", "第一段")
                        .put("reason", "第一段中已核定两端点条件").put("gap", "无").put("confidence", "高");
            }
        }
        return json;
    }

    private ObjectNode coordination(String excerpt) {
        var json = JSON.createObjectNode().put("clear", true).put("excerpt", excerpt)
                .put("impact", "核对首行和末行，端点判断的适用范围一致").putNull("replacement");
        json.putArray("resolutions");
        return json;
    }

    private static Answer answer(ObjectNode data, String id, boolean blind) {
        var time = Instant.EPOCH.plusSeconds(blind ? 0 : 5);
        return new Answer(data, id, false, time, time.plusSeconds(1), blind, StepReport.Meaning.COMPLETE);
    }

    private Evidence submit(Context c, ObjectNode blind, ObjectNode main) throws Exception {
        int number = c.run().history().size();
        return stage.apply(c, answer(main, "main-" + number, false), answer(blind, "reader-" + number, true));
    }

    private Evidence searched(Context c, ObjectNode blind, ObjectNode main) throws Exception {
        int number = c.run().history().size();
        var reader = new Answer(blind, "reader-" + number, true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                true, StepReport.Meaning.COMPLETE, List.of(ORIGIN));
        return stage.apply(c, answer(main, "main-" + number, false), reader);
    }

    private static Set<Check> checks(Evidence e) {
        return e.receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet());
    }

    private RuleSelection selectLibrary(Path library) throws IOException {
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"4":["MEMORY.md"],"5":[
                "docs/research/REVIEW_RUBRIC.md","docs/research/RESEARCH_REVIEW_V2.json","analysis/render_review_zh.py"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Local annotation\nCheck the endpoints explicitly.");
        for (var file : List.of("docs/research/REVIEW_RUBRIC.md", "docs/research/RESEARCH_REVIEW_V2.json",
                "analysis/render_review_zh.py")) {
            Files.createDirectories(library.resolve(file).getParent());
            Files.copy(HOME.resolve("math_research_public").resolve(file), library.resolve(file));
        }
        var choice = new RuleSelection(HOME, root);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        choice.approve(choice.preview("docs/research/REVIEW_RUBRIC.md", "1"));
        choice.approve(choice.preview("docs/research/RESEARCH_REVIEW_V2.json", "1-3"));
        return choice;
    }

    @Test void privateReviewRejectsChangedScorerAndSourceBeforeArchiving(@TempDir Path library) throws Exception {
        var choice = selectLibrary(library);
        var book = new Notebook(root, root);
        var id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveDraft(id, TITLE, BODY);
        var c = reserve(book, ResearchRun.start(id, 5));
        assertEquals(c.run().pending().rulesVersion(), ReviewStage.dispatchRules(c, stage));
        var proof = ReviewStage.proofRules(c);
        var instructions = stage.format(c, false);
        assertTrue(instructions.contains("Check the endpoints explicitly."));
        assertFalse(instructions.contains("Local annotation"));
        assertFalse(instructions.contains(proof.digest()));
        assertFalse(instructions.contains("rulesVersion"));
        assertFalse(stage.format(c, true).contains("Check the endpoints explicitly."));
        var reader = review(c, SECOND);
        var main = coordination(SENTENCE);
        Files.writeString(library.resolve("analysis/render_review_zh.py"), "# different local copy\n");
        assertThrows(ReviewStage.Unavailable.class, () -> ReviewStage.dispatchRules(c, stage));
        assertThrows(IOException.class, () -> submit(c, reader, main));
        choice.useBundled();
        assertThrows(IOException.class, () -> stage.format(c, false));
        assertThrows(IOException.class, () -> stage.format(c, true));
        assertThrows(IOException.class, () -> submit(c, reader, main));
        assertFalse(Files.exists(root.resolve("reviews")));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void privateReviewPairReopensOnlyUnderItsSelectedRules(@TempDir Path library, @TempDir Path mirror) throws Exception {
        var choice = selectLibrary(library);
        var c = start(true);
        var first = submit(c, review(c, SENTENCE), coordination(SECOND));
        var saved = c.notebook().store().readEvidence(c.id(), first.receipts().getFirst().location()).orElseThrow();
        assertEquals(c.run().pending().rulesVersion(), JSON.readTree(saved).path("rules").textValue());
        c = next(c, first);
        var second = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(StepReport.required(5), checks(second));
        c.notebook().saveRun(c.id(), finish(c, second));
        var book = new Notebook(root, root);
        var replay = new Context(book, HOME, root, book.run(c.id()).orElseThrow(), c.edition(), 70, c.revision());
        assertTrue(ReviewStage.current(replay));
        assertEquals(c.run().pending().rulesVersion(), ReviewStage.dispatchRules(replay, new ReferenceStage()));
        // Reapproving byte-identical files in a different library cannot transfer the scored pair.
        selectLibrary(mirror);
        assertFalse(ReviewStage.current(replay));
        choice.useBundled();
        assertFalse(ReviewStage.current(replay));
    }

    @Test void onlyTheCoordinatorReceivesTheRendererSyntaxForReplacements() throws Exception {
        var c = start(false, 10, CITED);
        String prompt = StageReply.instruction(stage.format(c, false));
        assertTrue(prompt.contains("impact 和每项 change 均需具体的单行中文说明"));
        assertFalse(prompt.contains("2048"));
        assertTrue(prompt.contains("resolutions 填 []"));
        assertTrue(prompt.contains("before") && prompt.contains("删除") && prompt.contains("实际"));
        assertTrue(prompt.contains("不能只改题名"));
        String syntax = ArticleSource.formulaSyntax();
        assertTrue(prompt.contains(syntax));
        assertEquals(prompt.indexOf(syntax), prompt.lastIndexOf(syntax));
        String blind = StageReply.instruction(stage.format(c, true));
        assertTrue(blind.contains("只读独立评审"));
        assertTrue(blind.contains("主动检索直接前作"));
        assertTrue(blind.contains("投稿副本不设摘要，只在 review 提醒投稿前调整"));
        assertTrue(blind.contains("不列入 issues 或 gaps"));
        assertTrue(blind.contains("摘要本身的错误、缺证或与正文矛盾仍须作为研究稿问题处理"));
        assertTrue(prompt.contains("研究稿仍须保留已有摘要"));
        assertTrue(prompt.contains("同版前轮编号仅可凭本轮核实的 sourceUrls 或 proofTargets 处理"));
        assertTrue(blind.contains("REVIEW_RUBRIC.md"));
        assertTrue(blind.contains("证据介于相邻两档"));
        assertTrue(blind.contains("形式化覆盖和你本轮抽查的范围"));
        assertTrue(blind.contains("若确有缺证，在 issues 中指出具体位置"));
        assertTrue(prompt.contains("尚有缺证时明确列入 gaps 并填 INCOMPLETE"));
        assertTrue(blind.contains("七个"));
        assertFalse(blind.contains("64 KiB") || blind.contains("2048") || blind.contains("512 个字符"));
        assertTrue(blind.contains("noAdvice 与 exhausted 均填 false"));
        assertTrue(blind.contains("noAdvice 与 exhausted 只判断本稿承诺范围"));
        assertTrue(blind.contains("须对照新版实际改动复核的待办"));
        assertTrue(prompt.contains("未来研究方向和评分差距本身不妨碍 clear 为 true"));
        assertTrue(prompt.contains("不要求分项或综合分相等"));
        assertTrue(prompt.contains("两轮对结论、证明或证据有分歧"));
        assertTrue(prompt.contains("仍须逐项核对本轮意见与旧待办"));
        assertFalse(blind.contains(syntax));
        assertFalse(blind.contains("replacement"));
        assertFalse(blind.contains("resolutions"));
        assertFalse(blind.contains("before"));

        String formula = "$\\frac{1}{n}$";
        String example = JSON.writeValueAsString(formula);
        assertTrue(prompt.contains(example));
        assertFalse(blind.contains(example));
        var main = coordination(SECOND).put("clear", false);
        String body = CITED.replace(SECOND, SECOND + " Assign each vertex weight " + formula + ".");
        main.putObject("replacement").put("title", TITLE).put("body", body);
        var reply = StageReply.parse("""
                {"status":"INCOMPLETE","summary":"仍需复审。","quote":"仍需复审。","gaps":["复审"],"data":%s}
                """.formatted(main));
        var edit = reply.data().path("replacement");
        String source = ArticleSource.write(edit.path("title").textValue(), edit.path("body").textValue());
        assertTrue(TexPreflight.inspect(source).issues().isEmpty());
        assertEquals(new Notebook.Draft(TITLE, body), ArticleSource.read(source).orElseThrow());
    }

    @Test void missingTypesetterPausesAfterTheReviewAndPreservesTheActualRevision() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(TexCompiler.available(), "Requires an unprovisioned TeX environment");
        var c = start();
        var blind = review(c, SENTENCE).put("noAdvice", false).put("exhausted", false);
        blind.withArray("issues").add(ISSUE);
        String updated = "Consider a finite tree with two leaves.\n" + SECOND;
        var main = coordination(SENTENCE).put("clear", false);
        main.putObject("replacement").put("title", TITLE).put("body", updated);

        var blocked = submit(c, blind, main);
        assertTrue(blocked.requiresPlayer());
        assertEquals(ResearchRun.Status.BLOCKED, finish(c, blocked).status());
        assertEquals(Set.of(Check.REVIEW), checks(blocked));
        var gaps = blocked.gaps();
        assertTrue(gaps.stream().allMatch(ReviewStage::revisionNotice));
        assertTrue(gaps.getFirst().contains("不会自动重发"));
        assertEquals("未找到可用的本机排版工具 pdfLaTeX 或所需依赖。恢复排版环境后可重试。", gaps.get(1));
        assertTrue(gaps.getLast().contains("载入待修稿"));
        assertFalse(ReviewStage.revisionNotice(gaps.get(1) + root));
        assertFalse(ReviewStage.revisionGaps(new IOException(gaps.get(1)), true).contains(gaps.get(1)));
        assertEquals(c.revision(), c.currentRevision());
        var reopened = new Notebook(root, root);
        assertEquals(BODY, reopened.draft(c.id()).orElseThrow().body());
        assertEquals(new Notebook.Draft(TITLE, updated),
                RevisionRecovery.load(reopened, c.id(), c.edition(), root).orElseThrow());
    }

    @Test void anUnsupportedReplacementCommandRetriesWithoutArchivingAReviewOrAlteringTheDraft() throws Exception {
        var c = start(false, 10, CITED);
        var main = coordination(SECOND).put("clear", false);
        main.putObject("replacement").put("title", TITLE)
                .put("body", CITED.replace(SECOND, SECOND + " The identity to be proved is $\\boxed{x=x}$."));
        var blind = review(c, SENTENCE);
        var rejected = submit(c, blind, main);
        assertFalse(rejected.requiresPlayer());
        assertTrue(rejected.receipts().isEmpty());
        assertEquals(ResearchRun.Status.READY, finish(c, rejected).status());
        assertEquals(1, rejected.gaps().size());
        String reason = rejected.gaps().getFirst();
        assertTrue(ReviewStage.revisionNotice(reason));
        assertTrue(reason.contains("未支持的命令"));
        assertTrue(reason.contains("审稿表未保存"));
        assertFalse(reason.contains("boxed"));
        assertFalse(Files.exists(root.resolve("reviews")));
        assertEquals(CITED, c.notebook().draft(c.id()).orElseThrow().body());
        var retry = next(c, rejected);
        assertTrue(stage.context(retry).contains(reason));
        assertFalse(stage.context(retry).contains("boxed"));
        assertEquals(c.revision(), retry.revision());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {5, 6})
    void renewedReviewKeepsOnlyTheLocalCorrectionUntilNewInstructions(int step) throws Exception {
        var c = start(false, 1);
        var rejected = submit(c, review(c, SECOND), coordination("This rejected quote is private."));
        var gap = rejected.gaps().getFirst();
        assertTrue(gap.contains("data.excerpt"));
        var run = step == 5 ? c.run() : ResearchRun.start(c.id(), step, 1)
                .dispatch(c.revision(), c.run().pending().rulesVersion());
        String reply = "Private reviewer answer.";
        var report = new StepReport(c.revision(), reply, StepReport.Meaning.INCOMPLETE, reply,
                List.of("private comment", gap), List.of(), 1);
        var ready = run.finish(run.pending().id(), report).extend();
        var pending = ready.dispatch(c.revision(), run.pending().rulesVersion());
        for (var next : List.of(ready, pending, ready.instruct("new", "改查另一处"))) {
            var context = new Context(c.notebook(), HOME, root, next, c.edition(), 70, c.revision());
            String feedback = stage.context(context);
            assertEquals(next.instructions().isEmpty(), feedback.contains(gap));
            assertFalse(feedback.contains("private"));
            assertFalse(feedback.contains(reply));
        }
    }

    @Test void anUnmatchedCoordinatorQuoteRequiresAFreshPairAndForwardsOnlyTheLocalDiagnosis() throws Exception {
        var c = start();
        var invalid = submit(c, review(c, SECOND), coordination("The rejected sentence is private."));
        assertFalse(invalid.requiresPlayer());
        assertTrue(invalid.receipts().isEmpty());
        assertFalse(Files.exists(root.resolve("reviews")));
        var gap = invalid.gaps().getFirst();
        assertTrue(gap.contains("data.excerpt"));
        assertTrue(ReviewStage.revisionNotice(gap));
        assertFalse(ReviewStage.revisionNotice(gap + " private"));
        var retry = next(c, invalid);
        assertEquals(1, retry.run().used());
        assertEquals(c.revision(), retry.revision());
        assertTrue(stage.context(retry).contains(gap));
        assertFalse(stage.context(retry).contains("private"));
        var repaired = submit(retry, review(retry, SECOND), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(repaired));
        assertFalse(stage.context(next(retry, repaired)).contains(gap));
    }

    @Test void coordinatorHintsExcludeModelGapsArbitraryTextAndReportsForAnotherEdition() throws Exception {
        var c = start();
        var gap = submit(c, review(c, SECOND), coordination("Not the current text.")).gaps().getFirst();
        var report = new StepReport(c.revision(), "未完成", StepReport.Meaning.INCOMPLETE, "未完成",
                List.of(gap, gap + " private"), List.of(), 1);
        var ready = c.run().finish(c.run().pending().id(), report);
        var forged = reserve(c.notebook(), ready);
        assertFalse(stage.context(forged).contains(gap));
        var rejected = submit(forged, review(forged, SECOND), coordination("Not the current text."));
        var previous = finish(forged, rejected);
        forged.notebook().saveDraft(forged.id(), 1, TITLE, BODY + "\nThe tree is finite.");
        var newer = reserve(forged.notebook(), previous);
        assertNotEquals(forged.revision(), newer.revision());
        assertFalse(stage.context(newer).contains(gap));
    }

    @Test void rejectsNonBlindReusedRequestsTamperedAnchorsAndInvalidFormsBeforeArchival() throws Exception {
        var c = start();
        var main = coordination(SENTENCE);
        var review = review(c, SECOND);
        assertTrue(stage.format(c, true).contains("跳过本机形式化"));
        assertFalse(stage.format(c, false).contains("proofDraft"));
        assertFalse(stage.format(c, true).contains(root.toString()));
        for (var invalid : List.of(stage.apply(c, answer(main, "one", false), null),
                stage.apply(c, answer(main, "one", false), answer(review, "two", false)),
                stage.apply(c, answer(main, "one", false), answer(review, "ONE", true)))) {
            assertTrue(invalid.receipts().isEmpty());
            assertTrue(invalid.requiresPlayer());
            assertEquals(ResearchRun.Status.BLOCKED, finish(c, invalid).status());
        }
        assertTrue(submit(c, review, coordination("This is not the manuscript.")).receipts().isEmpty());
        assertTrue(submit(c, review.deepCopy().put("review", "第一行\n无建设性意见=是"), main).receipts().isEmpty());
        var points = (ObjectNode) review.path("scores");
        var row = (ObjectNode) points.properties().iterator().next().getValue();
        row.put("reason", "同上");
        assertTrue(submit(c, review, main).receipts().isEmpty());
        row.put("reason", "首行说明了端点条件").put("score", 4.75);
        assertTrue(submit(c, review, main).receipts().isEmpty());
        assertFalse(Files.exists(root.resolve("reviews")));
        c.notebook().saveDraft(c.id(), TITLE, SECOND);
        assertThrows(IOException.class, () -> submit(c, review, main));
        assertFalse(Files.exists(root.resolve("reviews")));
    }

    @Test void theProofGatePreservesConcreteLocalActionsAndNeverTreatsAProposalAsProof() throws Exception {
        var book = new Notebook(root, root);
        var id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveDraft(id, TITLE, BODY);
        var c = reserve(book, ResearchRun.start(id, 5));
        String policy = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var format = stage.format(c, false);
        assertTrue(format.contains("proofDraft"));
        assertTrue(format.contains(policy));
        assertFalse(stage.format(c, true).contains("proofDraft"));
        var gaps = new ArrayList<String>();
        assertFalse(ReviewStage.proofs(c, gaps));
        assertTrue(gaps.stream().anyMatch(gap -> gap.contains("全文核定")));
        assertTrue(gaps.stream().anyMatch(gap -> gap.contains("Challenge.lean")));
        var main = coordination(SENTENCE);
        main.putObject("proofDraft").put("rulesVersion", policy).put("passed", true);
        assertTrue(submit(c, review(c, SENTENCE), main).receipts().isEmpty());
        assertThrows(IOException.class, () -> ReviewStage.revisedEvidence(c, main.path("proofDraft"), "未修订"));
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isEmpty());
    }

    @Test void incompleteCoordinationCannotCloseAReviewEvenWhenBothScorecardsAgree() throws Exception {
        var first = start();
        var second = next(first, submit(first, review(first, SENTENCE), coordination(SECOND)));
        var main = new Answer(coordination(SENTENCE), "incomplete", false, Instant.EPOCH.plusSeconds(2),
                Instant.EPOCH.plusSeconds(3), false, StepReport.Meaning.INCOMPLETE);
        var result = stage.apply(second, main, answer(review(second, SECOND), "fresh", true));
        assertEquals(Set.of(Check.REVIEW, Check.EQUAL_REVIEWS), checks(result));
        assertFalse(result.requiresPlayer());
        assertFalse(result.gaps().isEmpty());
    }

    @Test void checksFreshEvidenceAndArchivedCopiesWithoutAdoptingAnUncompiledPreview() throws Exception {
        Context c = start();
        var first = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertTrue(checks(first).contains(Check.REVIEW));
        assertFalse(checks(first).contains(Check.EQUAL_REVIEWS));
        var location = first.receipts().getFirst().location();
        var saved = c.notebook().store().readEvidence(c.id(), location).orElseThrow();
        var archive = JSON.readTree(saved);
        assertTrue(archive.path("computed").size() > 10);
        assertTrue(ReviewDesk.report(c.notebook(), c.id(), 1, HOME, root).contains("research/reviews"));
        assertFalse(ReviewDesk.excerpt(c.notebook(), c.id(), 1, HOME, root).contains("手录审稿"));
        assertFalse(archive.toString().contains(root.toString()));
        c = next(c, first);
        var copied = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertFalse(checks(copied).contains(Check.EQUAL_REVIEWS));
        c = next(c, copied);
        var fresh = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW, Check.EQUAL_REVIEWS, Check.NO_IMPROVEMENTS), checks(fresh));
        assertTrue(fresh.gaps().stream().anyMatch(s -> s.contains("编译")));
        c = next(c, fresh);
        c.notebook().store().saveEvidence(c.id(), fresh.receipts().getFirst().location(), new byte[]{0});
        var changed = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertFalse(checks(changed).contains(Check.EQUAL_REVIEWS));
    }

    @Test void aLegacyReviewReceiptWithAnIndependentVetoCannotSeedConvergence() throws Exception {
        var c = start();
        var first = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertTrue(checks(first).contains(Check.REVIEW));
        var gaps = new ArrayList<>(first.gaps());
        gaps.add("独立复核答复仍有缺口，请继续核对。");
        // Older reports have real scorer receipts but no count separating local and model gaps.
        c = next(c, new Evidence(first.revision(), first.receipts(), gaps));
        var fresh = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(fresh));
        c = next(c, fresh);
        var repeated = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertTrue(checks(repeated).contains(Check.EQUAL_REVIEWS));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void citedPaperRequiresASearchAndTheCodeForThisEditionEvenWithTheSameSources() throws Exception {
        var c = start(true, 10, CITED);
        var old = ReviewBasis.read(c).orElseThrow();
        var blind = review(c, SECOND).put("basis", old.receiptId());
        var unsearched = submit(c, blind, coordination(SENTENCE));
        assertTrue(unsearched.receipts().isEmpty());
        assertTrue(unsearched.gaps().stream().anyMatch(g -> g.contains("检索")));
        assertTrue(searched(c, blind.deepCopy().put("basis", old.externalId()), coordination(SENTENCE))
                .receipts().isEmpty());
        assertFalse(Files.exists(root.resolve("reviews")));

        var broken = coordination(SECOND).put("clear", false);
        broken.putObject("replacement").put("title", TITLE).put("body", CITED.replace("one [1].", "one. [1]"));
        var rejected = searched(c, blind, broken);
        assertTrue(rejected.receipts().isEmpty());
        assertTrue(rejected.gaps().stream().anyMatch(g -> g.contains("同句主张")));
        assertFalse(Files.exists(root.resolve("reviews")));
        assertEquals(1, c.notebook().store().open(c.id()).versions().size());

        // Keep the quotes, bibliography and citation coordinates identical. Only the notation changes.
        var edit = coordination(SECOND).put("clear", false);
        edit.putObject("replacement").put("title", TITLE)
                .put("body", CITED.replace("degree one", "degree $1$"));
        c = next(c, searched(c, blind, edit));
        assertEquals(2, c.edition());
        var fresh = ReviewBasis.read(c).orElseThrow();
        assertEquals(old.externalId(), fresh.externalId());
        assertNotEquals(old.receiptId(), fresh.receiptId());
        var stale = searched(c, blind, coordination(SENTENCE));
        assertTrue(stale.receipts().isEmpty());
        assertTrue(stale.gaps().stream().anyMatch(g -> g.contains("核对码")));
        var first = searched(c, blind.deepCopy().put("basis", fresh.receiptId()), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(first));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void replayChecksTheOriginalBasisAndBothCommittedCopiesOfACompletedPair() throws Exception {
        var c = start(true, 10, CITED);
        var basis = ReviewBasis.read(c).orElseThrow();
        assertEquals(basis.material(), stage.material(c, true));
        var first = searched(c, review(c, SENTENCE).put("basis", basis.receiptId()), coordination(SECOND));
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(first));
        c = next(c, first);
        assertEquals(basis.material(), stage.material(c, true));
        var second = searched(c, review(c, SECOND).put("basis", basis.receiptId()), coordination(SENTENCE));
        assertEquals(StepReport.required(5), checks(second));
        var finished = c.notebook().saveRun(c.id(), finish(c, second));
        assertEquals(6, finished.step());
        var book = new Notebook(root, root);
        var replay = new Context(book, HOME, root, book.run(c.id()).orElseThrow(), c.edition(), 70, c.revision());
        assertTrue(ReviewStage.current(replay));
        String before = first.receipts().getFirst().source();
        String latest = second.receipts().getFirst().source();
        String foreign = "RV1-" + "0".repeat(64);
        assertFalse(ReviewStageArchive.current(book, c.id(), c.edition(), HOME, root, latest, before,
                basis.externalId(), foreign));
        assertFalse(ReviewStageArchive.current(book, c.id(), c.edition(), HOME, root, latest, before,
                "EXT1-" + "0".repeat(64), basis.receiptId()));
        assertFalse(ReviewStageArchive.current(book, c.id(), c.edition(), HOME, root, latest, before, null, null));

        for (var round : List.of(first, second)) {
            String path = round.receipts().getFirst().location();
            byte[] bytes = book.store().readCommittedEvidence(c.id(), path, 1 << 20).orElseThrow();
            var record = JSON.readTree(bytes);
            assertTrue(record.path("scores").asText().lines().anyMatch(("证据基准=" + basis.externalId())::equals));
            assertTrue(record.path("issues").asText().lines().anyMatch(("# 本版核对码 " + basis.receiptId())::equals));
            // Recommit only a different code, leaving the same raw and calculated scores.
            String changed = new String(bytes, UTF_8).replace(basis.receiptId(), foreign);
            book.store().saveEvidence(c.id(), path, changed.getBytes(UTF_8));
            assertFalse(ReviewStage.current(replay));
            book.store().saveEvidence(c.id(), path, bytes);
            assertTrue(ReviewStage.current(replay));
        }
    }

    @Test void retainsEveryIssueAndTheCoordinatorsFullResponseInBothArchives() throws Exception {
        var c = start();
        var blind = review(c, SECOND).put("noAdvice", false).put("exhausted", false)
                .put("basis", "R1-".repeat(300)).put("review", "核对首段的端点条件。".repeat(400));
        String note = "请在第一段列出适用条件，解释有限树的端点为什么互不相同，并注明该条件如何用于证明。";
        var issues = blind.withArray("issues");
        for (int i = 1; i <= 10_000; i++) issues.add(note + i);
        String impact = "复查端点定义及其在计数论证中的应用。".repeat(2_000);
        var main = coordination(SECOND).put("clear", false).put("impact", impact);
        ReviewStage.checkIndependent(c, answer(blind, "reader", true));
        var evidence = submit(c, blind, main);
        assertEquals(Set.of(Check.REVIEW), checks(evidence), evidence.gaps()::toString);
        var committed = c.notebook().store().readCommittedEvidence(c.id(),
                evidence.receipts().getFirst().location()).orElseThrow();
        assertTrue(committed.length > 1024 * 1024);
        assertTrue(JSON.readTree(committed).path("issues").asText().contains(impact));
        var pending = ReviewStageArchive.outstanding(new Notebook(root, root), c.id(), root);
        assertEquals(10_000, pending.size());
        assertEquals(note + "10000", pending.get("1.10000").text());
    }

    @Test void aDeletedCounterexampleNeedsBothVerifiedEditionsAndARealNeighbour() throws Exception {
        String falseClaim = "$0=1$";
        String last = "In particular the tree has at least two vertices.";
        var c = start(false, 10, SENTENCE + "\n" + falseClaim + "\n" + SECOND + "\n" + last);
        var advice = review(c, falseClaim).put("noAdvice", false).put("exhausted", false);
        String issue = "第二行等式错误，请删除并确认端点推导不依赖该等式";
        advice.withArray("issues").add(issue);
        var ready = finish(c, submit(c, advice, coordination(SECOND).put("clear", false)));
        c.notebook().saveDraft(c.id(), 1, TITLE, BODY + "\n" + last);
        c = reserve(c.notebook(), ready);
        String context = stage.context(c);
        assertTrue(context.contains(issue));
        assertTrue(context.contains("旧 2  " + falseClaim));
        assertTrue(context.contains("邻 2  " + SECOND));
        assertFalse(context.contains(last));
        assertFalse(stage.material(c, true).contains(falseClaim));
        assertFalse(stage.format(c, true).contains(issue));
        String body = c.notebook().draft(c.id(), c.edition()).orElseThrow().body();
        var paper = new ResearchInstructions.Paper(c.id(), c.revision(), TITLE, "Which trees are paths?", context, body);
        var requests = new ResearchInstructions(RuleLoader.selected(HOME, root)).prepare(ready, paper);
        assertTrue(requests.coordinator().input().contains(falseClaim));
        assertEquals(body, requests.independent().orElseThrow().input());

        var main = coordination(SECOND);
        var row = main.withArray("resolutions").addObject().put("id", "1.1")
                .put("change", "已删除错误等式，复查两端点由叶子的定义直接得到").put("excerpt", SECOND);
        for (var bad : List.of(row.deepCopy(), row.deepCopy().put("before", "invented"),
                row.deepCopy().put("before", SENTENCE), row.deepCopy().put("before", falseClaim).put("excerpt", last))) {
            main.withArray("resolutions").set(0, bad);
            var rejected = submit(c, review(c, SECOND), main);
            assertTrue(rejected.receipts().isEmpty());
            assertFalse(rejected.requiresPlayer());
            assertTrue(rejected.gaps().getFirst().contains("data.resolutions"));
            assertTrue(stage.context(c).contains(issue));
        }
        main.withArray("resolutions").set(0, row.put("before", falseClaim));
        var original = c.notebook().store().open(c.id()).versions().getFirst().source();
        var bytes = Files.readAllBytes(original);
        var frozen = c;
        var blind = review(c, SECOND);
        try {
            Files.writeString(original, "tampered");
            assertThrows(IOException.class, () -> stage.context(frozen));
            assertThrows(IOException.class, () -> submit(frozen, blind, main));
        } finally {
            Files.write(original, bytes);
        }
        var accepted = submit(c, review(c, SECOND), main);
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(accepted));
        assertFalse(stage.context(c).contains(falseClaim));
        assertFalse(stage.context(c).contains(issue));
        var saved = c.notebook().store().readCommittedEvidence(c.id(), accepted.receipts().getFirst().location());
        String record = JSON.readTree(saved.orElseThrow()).path("issues").asText();
        assertTrue(record.contains("第 1 版第 2 行「" + falseClaim + "」"));
        assertTrue(record.contains("第 2 版第 2 行「" + SECOND + "」"));
    }

    @Test void changedFormulasAreBoundToTheirPassageAndWhitespaceIsNotAWithdrawal() throws Exception {
        String first = "$0=1$";
        String second = "$1=1$";
        var changed = new ReviewChanges(1, first + "\n" + SECOND + "\nend A", 3,
                second + "\n" + SECOND + "\nend B");
        assertTrue(changed.material().contains("新 1  " + second));
        assertNotNull(changed.evidence(first, second));
        assertNull(changed.evidence(first, "end B"));
        assertNull(changed.evidence(first, SECOND));
        var reflowed = new ReviewChanges(1, SENTENCE + "\n" + first, 2,
                SENTENCE + "\n$0 =\n  1$\n" + SECOND);
        assertNull(reflowed.evidence(first, SECOND));
        var moved = new ReviewChanges(1, first + "\n" + SECOND, 2, SECOND + "\n" + first);
        assertNull(moved.evidence(first, SECOND));
        var ambiguous = new ReviewChanges(1, SENTENCE + "\n" + first + "\n" + SECOND, 2, BODY);
        assertNull(ambiguous.evidence(first, "leaves"));
        assertNotNull(ambiguous.evidence(first, SECOND));
    }

    @Test void anUnshareableOriginalCannotBeQuotedInReviewMaterial() {
        var failure = assertThrows(IOException.class,
                () -> new ReviewChanges(1, SENTENCE + "\nsecret@example.test", 2, SENTENCE));
        assertFalse(failure.getMessage().contains("secret"));
    }

    @Test void reflowingAnOldSentenceCannotCloseItsReviewIssue() throws Exception {
        String formula = "Both endpoints have degree $d=1$.";
        var c = start(false, 10, BODY.replace("tree with", "tree\nwith") + "\n" + formula);
        var advice = review(c, SECOND).put("noAdvice", false).put("exhausted", false);
        advice.withArray("issues").add(ISSUE);
        var ready = finish(c, submit(c, advice, coordination(SECOND).put("clear", false)));
        String added = "The tree is finite.";
        String spaced = formula.replace("d=1", "d = 1");
        c.notebook().saveDraft(c.id(), 1, TITLE, BODY + "\n" + spaced + "\n" + added);
        c = reserve(c.notebook(), ready);
        var main = coordination(added);
        var resolution = main.withArray("resolutions").addObject().put("id", "1.1")
                .put("change", "明确树是有限的");
        for (String old : List.of(SENTENCE, spaced)) {
            resolution.put("excerpt", old);
            var stale = submit(c, review(c, SECOND), main);
            assertTrue(stale.receipts().isEmpty());
            assertFalse(stale.requiresPlayer());
            assertTrue(stale.gaps().getFirst().contains("data.resolutions"));
            assertEquals(ResearchRun.Status.READY, finish(c, stale).status());
            assertTrue(stage.context(c).contains(ISSUE));
        }
        resolution.put("excerpt", added);
        var accepted = submit(c, review(c, SECOND), main);
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(accepted));
        assertFalse(stage.context(c).contains(ISSUE));
    }

    @Test void returningTheFrozenDraftVerbatimRetriesWithoutCountingAReviewOrReopeningProofs() throws Exception {
        var book = new Notebook(root, root);
        var id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveDraft(id, TITLE, BODY);
        var c = reserve(book, ResearchRun.start(id, 5));
        assertFalse(c.run().skipped().contains(4));
        var main = coordination(SENTENCE).put("clear", false);
        main.putObject("replacement").put("title", TITLE).put("body", BODY);
        ReviewSubmission.validate(main, false);
        var rejected = submit(c, review(c, SECOND), main);
        assertFalse(rejected.requiresPlayer());
        assertTrue(rejected.receipts().isEmpty());
        assertFalse(Files.exists(root.resolve("reviews")));
        assertEquals(1, rejected.gaps().size());
        String reason = rejected.gaps().getFirst();
        assertTrue(reason.contains("data.replacement") && reason.contains("null") && reason.contains("data.impact"));
        assertTrue(ReviewStage.revisionNotice(reason));
        assertFalse(reason.contains(TITLE) || reason.contains(SENTENCE));

        var retry = next(c, rejected);
        assertEquals(5, retry.run().step());
        assertEquals(c.revision(), retry.revision());
        assertTrue(stage.context(retry).contains(reason));
        var corrected = coordination(SENTENCE).put("impact", "核对了首段及末段，无需改动正文。");
        var first = submit(retry, review(retry, SENTENCE), corrected);
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(first));
        var second = next(retry, first);
        corrected.put("impact", "补充核对两端点的定义，结论适用范围不变。");
        var pair = submit(second, review(second, SECOND), corrected);
        assertTrue(checks(pair).contains(Check.EQUAL_REVIEWS));
        assertEquals(c.revision(), pair.revision());
        assertEquals(5, finish(second, pair).step()); // The unchanged draft still lacks a verified build.
    }

    @Test void whitespaceOnlyEditsCannotTurnATitleChangeIntoARevision() throws Exception {
        var c = start();
        var main = coordination(SENTENCE).put("clear", false);
        main.putObject("replacement").put("title", "Tree leaves")
                .put("body", BODY.replace("tree with", "tree  with"));
        var rejected = submit(c, review(c, SECOND), main);
        assertTrue(rejected.requiresPlayer());
        assertTrue(rejected.receipts().isEmpty());
        assertEquals(c.revision(), c.currentRevision());
        assertFalse(Files.exists(root.resolve("reviews")));
    }

    @Test void handEnteredOpinionsNeverReachTheAutomaticPromptOrCloseByDeclaration() throws Exception {
        var c = start();
        String form = ReviewDesk.template(c.notebook(), c.id(), 1, HOME, root)
                .replace("审稿编号=", "审稿编号=manual").replace("证据基准=", "证据基准=ref-1")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4.5")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=首行")
                .replaceFirst("(?m)^意见=", "意见=private-local-review");
        ReviewDesk.save(c.notebook(), c.id(), 1, HOME, root, form);
        assertFalse(stage.context(c).contains("private-local-review"));
        var result = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW), checks(result));
        var record = c.notebook().store().readEvidence(c.id(), result.receipts().getFirst().location());
        assertFalse(JSON.readTree(record.orElseThrow()).toString().contains("private-local-review"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void aDeferredFixCannotDisappearAtTheLimitOrPassOnMatchingScoresAfterExtension() throws Exception {
        var c = start(false, 2);
        var advice = review(c, SENTENCE).put("noAdvice", false).put("exhausted", false);
        advice.withArray("issues").add(ISSUE);
        String extra = "The two endpoints are distinct.";
        var edit = coordination(SECOND).put("clear", false);
        edit.putObject("replacement").put("title", TITLE).put("body", BODY + "\n" + extra);
        c = next(c, submit(c, advice, edit));
        assertEquals(2, c.edition());
        var deferred = coordination(extra);
        deferred.withArray("resolutions").addObject().put("id", "1.1").put("change", "首行尚未修改，下一轮再补")
                .put("excerpt", extra);
        var stopped = finish(c, submit(c, review(c, SECOND), deferred));
        assertEquals(ResearchRun.Status.LIMIT, stopped.status());
        c = reserve(new Notebook(root, root), stopped.extend());
        var repeated = submit(c, review(c, extra), coordination(SECOND));
        assertEquals(5, finish(c, repeated).step());
        assertFalse(checks(repeated).contains(Check.NO_IMPROVEMENTS));
        assertFalse(checks(repeated).contains(Check.EQUAL_REVIEWS));
        c = next(c, repeated);
        assertTrue(stage.context(c).contains(ISSUE));
        String fixed = "Consider a finite tree with two leaves.";
        var repair = coordination(SENTENCE).put("clear", false);
        repair.putObject("replacement").put("title", TITLE).put("body", fixed + "\n" + SECOND + "\n" + extra);
        var repaired = finish(c, submit(c, review(c, SENTENCE), repair));
        assertEquals(ResearchRun.Status.LIMIT, repaired.status());
        c = reserve(new Notebook(root, root), repaired.extend());
        assertEquals(3, c.edition());
        var verified = coordination(fixed);
        verified.withArray("resolutions").addObject().put("id", "1.1").put("change", "首行明确限定为有限树")
                .put("excerpt", fixed);
        var first = submit(c, review(c, fixed), verified);
        assertFalse(checks(first).contains(Check.EQUAL_REVIEWS));
        c = next(c, first);
        assertFalse(stage.context(c).contains(ISSUE));
        var second = submit(c, review(c, SECOND), coordination(fixed));
        assertEquals(6, finish(c, second).step());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void oneMoreIndependentReviewAfterReopeningAtTheGroupLimitCompletesThePair() throws Exception {
        var first = start(true, 1);
        var initial = submit(first, review(first, SENTENCE), coordination(SECOND));
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(initial));
        var limit = first.notebook().saveRun(first.id(), finish(first, initial));
        assertEquals(ResearchRun.Status.LIMIT, limit.status());
        assertFalse(limit.canContinueVerification());

        var book = new Notebook(root, root);
        var restored = book.run(first.id()).orElseThrow();
        assertEquals(initial.receipts(), restored.history().getLast().report().receipts());
        var second = reserve(book, restored.extend(1));
        assertEquals(2, second.run().group());
        assertEquals(first.revision(), second.revision());
        var repeated = submit(second, review(second, SECOND), coordination(SENTENCE));
        assertEquals(StepReport.required(5), checks(repeated));
        var passed = book.saveRun(first.id(), finish(second, repeated));
        assertEquals(6, passed.step());
        assertEquals(2, passed.history().stream()
                .filter(e -> e.step() == 5 && e.action() == ResearchRun.Action.DISPATCH).count());
        assertTrue(ReviewStage.current(new Context(book, HOME, root, passed, first.edition(), 70, first.revision())));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void keepsTheEditionForEvidenceChecksAndDoesNotDemandPerfectScoresOrNewResults() throws Exception {
        var c = start(true);
        var original = c.revision();
        var pending = review(c, SECOND).put("review", "原始来源仍需核对。");
        var time = Instant.EPOCH;
        var partial = new Answer(pending, "checking", false, time, time.plusSeconds(1), true,
                StepReport.Meaning.INCOMPLETE);
        var wait = stage.apply(c, answer(coordination(SENTENCE).put("clear", false), "check", false), partial);
        assertTrue(wait.receipts().isEmpty());
        assertFalse(wait.requiresPlayer());
        c = next(c, wait);
        assertEquals(original, c.revision());

        var first = review(c, SENTENCE).put("review", "已核对第一段的端点。无限树推广可留作另一课题。");
        assertEquals(4.5, first.path("scores").valueStream().findFirst().orElseThrow().path("score").asDouble());
        var initial = submit(c, first, coordination(SECOND));
        assertFalse(checks(initial).contains(Check.EQUAL_REVIEWS));
        c = next(c, initial);
        var second = review(c, SECOND).put("review", "已对照原文核对末段及其有限性前提。");
        var done = submit(c, second, coordination(SENTENCE));
        assertEquals(original, c.currentRevision());
        assertEquals(6, finish(c, done).step(), done.gaps()::toString);
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void aPositiveSummaryCannotOverrideAnUnfinishedReviewOrCoordination() throws Exception {
        var c = start(true);
        c = next(c, submit(c, review(c, SENTENCE), coordination(SECOND)));
        var partial = review(c, SECOND).put("review", "本轮仅完成一半，末段证明尚未核对，仍有建设性意见。");
        var stopped = submit(c, partial, coordination(SENTENCE));
        assertEquals(5, finish(c, stopped).step());
        assertTrue(stopped.receipts().isEmpty());
        c = next(c, stopped);
        var incomplete = coordination(SECOND).put("impact", "审稿意见仍需处理，修订只做了一半。");
        var pending = submit(c, review(c, SENTENCE), incomplete);
        assertTrue(pending.receipts().isEmpty());
        c = next(c, pending);
        var resumed = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertFalse(checks(resumed).contains(Check.EQUAL_REVIEWS));
        c = next(c, resumed);
        var done = submit(c, review(c, SENTENCE), coordination(SECOND));
        assertEquals(6, finish(c, done).step());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void cosmeticChangesToTheSameEvidenceCannotAdvanceACompiledPaper() throws Exception {
        var c = start(true);
        var old = review(c, SENTENCE);
        c = next(c, submit(c, old, coordination(SECOND)));
        var repeated = old.deepCopy().put("review", old.path("review").textValue() + "。");
        var same = submit(c, repeated, coordination(SECOND));
        assertEquals(5, finish(c, same).step());
        assertFalse(checks(same).contains(Check.EQUAL_REVIEWS));
        c = next(c, same);
        var fresh = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(6, finish(c, fresh).step());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void aCompiledArticleWithoutTheRequiredProofReplayCannotPassOnScoresAlone() throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveArticle(id, 0, TITLE, BODY);
        var first = reserve(book, ResearchRun.start(id, 5));
        assertFalse(first.run().skipped().contains(4));
        var c = next(first, submit(first, review(first, SENTENCE), coordination(SECOND)));
        var result = submit(c, review(c, SECOND), coordination(SENTENCE));
        assertEquals(Set.of(Check.REVIEW, Check.EQUAL_REVIEWS, Check.NO_IMPROVEMENTS), checks(result));
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("形式化")));
        assertTrue(result.requiresPlayer());
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("整理结论")));
        var stopped = finish(c, result);
        assertEquals(5, stopped.step());
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void revisionSeedsTheNewCandidateAndReturnsToFormalizationWithoutHumanApproval() throws Exception {
        var book = new Notebook(root, root);
        var title = "Reflexivity";
        var prior = "Theorem 1. One equals one.";
        var revised = "Theorem 1. Every natural number equals itself.";
        var id = book.start(book.topics().add(title, "What does reflexivity say?").id(), "stable").id();
        book.saveDraft(id, title, prior);
        var c = reserve(book, ResearchRun.start(id, 5));
        var main = coordination(prior).put("clear", false);
        main.putObject("replacement").put("title", title)
                .put("body", revised + "\nProof. The identity to be proved follows by reflexivity.");
        String policy = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var proposal = main.putObject("proofDraft").put("rulesVersion", policy).putObject("data");
        proposal.putArray("claims").addObject().put("line", 1).put("statement", revised)
                .put("target", "Example.identity").put("premises", "无").put("evidenceLine", 2);
        proposal.putArray("declarations").addObject().put("target", "Example.identity")
                .put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        var blind = review(c, prior).put("noAdvice", false).put("exhausted", false);
        blind.withArray("issues").add("首行请给出一般自然数上的自反性");
        var edit = submit(c, blind, main);
        assertNotEquals(c.revision(), edit.revision());
        assertTrue(edit.receipts().isEmpty());
        assertFalse(edit.requiresPlayer());
        assertTrue(edit.gaps().contains(ResearchRun.REVISION_PROOF_GAP));
        assertTrue(book.articleBuildVerified(id, 2));
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isEmpty());
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v2.json").isPresent());
        assertTrue(book.store().readEvidence(id, "lean/Challenge.lean").isPresent());
        assertTrue(ClaimDesk.automatic(book, id, 2, root).isPresent());
        assertTrue(ClaimDesk.reviewed(book, id, 2, root).isEmpty());
        var preview = ClaimDesk.template(book, id, 2, HOME, root);
        assertTrue(preview.contains(revised));
        assertTrue(preview.contains("自动研究已启用本版候选"));
        var routed = finish(c, edit);
        assertEquals(ResearchRun.Status.READY, routed.status());
        assertEquals(4, routed.step());
        assertEquals(0, routed.used());
        var resumed = reserve(book, routed);
        assertFalse(ProofStage.current(resumed));
        assertFalse(ReviewStage.current(resumed));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void staleRulesOrOldQuotesCannotStageAProposalAtTheGroupLimit() throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add("Equality", "Which numbers are equal?").id(), "stable", 1).id();
        String old = "One equals one.";
        String updated = "Two equals two.";
        book.saveDraft(id, "Equality", old);
        var c = reserve(book, ResearchRun.start(id, 5, 1));
        book.saveArticle(id, 1, "Equality", updated);
        var revised = new Context(book, HOME, root, c.run(), 2, 70, c.currentRevision());
        String policy = new RuleLoader(HOME.resolve("math_research_public"))
                .snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var proposal = JSON.createObjectNode();
        var data = proposal.putObject("data");
        var claim = data.putArray("claims").addObject().put("line", 1).put("target", "Example.two");
        data.putArray("declarations").addObject().put("target", "Example.two")
                .put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
        for (boolean staleRules : List.of(true, false)) {
            proposal.put("rulesVersion", staleRules ? "outdated" : policy);
            claim.put("statement", staleRules ? updated : old);
            var pending = ReviewStage.revisedEvidence(revised, proposal, "已重编");
            assertFalse(pending.requiresPlayer());
            assertTrue(pending.receipts().isEmpty());
            assertTrue(pending.gaps().contains(ResearchRun.REVISION_PROOF_GAP));
            assertEquals(ResearchRun.Status.LIMIT, finish(c, pending).status());
            assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v2.json").isEmpty());
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void recompileThenCheckTwoSeparateReviewsBeforeAdvancing() throws Exception {
        var c = start();
        var review = review(c, SENTENCE).put("noAdvice", false).put("exhausted", false);
        review.withArray("issues").add(ISSUE);
        var main = coordination(SENTENCE).put("clear", false);
        String updated = "Consider a finite tree with two leaves.";
        main.putObject("replacement").put("title", TITLE).put("body", updated + "\n" + SECOND);
        // Partial feedback can still fix a concrete defect, but is never a completed assessment.
        var time = Instant.EPOCH;
        var partial = new Answer(review, "partial", false, time, time.plusSeconds(1), true,
                StepReport.Meaning.INCOMPLETE);
        var edit = stage.apply(c, answer(main, "respond", false), partial);
        assertFalse(edit.requiresPlayer());
        assertNotEquals(c.revision(), edit.revision());
        assertTrue(edit.receipts().isEmpty());
        assertTrue(c.notebook().articleBuildVerified(c.id(), 2));
        c = next(c, edit);
        assertTrue(stage.context(c).contains(ISSUE));
        var copied = coordination(updated);
        copied.withArray("resolutions").addObject().put("id", "1.1").put("change", "只照抄末行")
                .put("excerpt", SECOND);
        assertTrue(submit(c, review(c, updated), copied).receipts().isEmpty());
        var response = coordination(updated);
        response.withArray("resolutions").addObject().put("id", "1.1").put("change", "首行已限定为有限树")
                .put("excerpt", updated);
        var first = submit(c, review(c, updated), response);
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(first));
        c = next(c, first);
        assertFalse(stage.context(c).contains(ISSUE));
        var second = submit(c, review(c, SECOND), coordination(updated));
        assertEquals(StepReport.required(5), checks(second));
        assertTrue(second.gaps().isEmpty());
        var finished = finish(c, second);
        assertEquals(6, finished.step());
        assertTrue(finished.skipped().contains(4));
        c.notebook().saveRun(c.id(), finished);
        var settled = new Context(c.notebook(), HOME, root, finished, c.edition(), 70, c.revision());
        assertTrue(ReviewStage.current(settled));
        c.notebook().store().saveEvidence(c.id(), first.receipts().getFirst().location(), new byte[]{0});
        assertFalse(ReviewStage.current(settled));

        // A reference repair changes the archive. Old scores cannot clear the new version.
        c.notebook().saveArticle(c.id(), 2, TITLE, updated + "\n" + SECOND + "\nThe endpoints are distinct.");
        c = reserve(c.notebook(), finished);
        assertFalse(ReviewStage.current(c));
        var missingPolicy = ReviewStage.recheck(c, answer(coordination(updated), "main-r", false),
                answer(review(c, updated), "blind-r", true));
        assertTrue(missingPolicy.receipts().isEmpty());
        var prior = supplementary(c, SECOND);
        var gaps = new ArrayList<>(prior.gaps());
        gaps.add(ResearchPilot.INDEPENDENT_INCOMPLETE);
        var veto = new StepReport(c.revision(), "协调完成", StepReport.Meaning.COMPLETE, "完成",
                gaps, prior.receipts(), gaps.size());
        c = reserve(c.notebook(), c.run().finish(c.run().pending().id(), c.currentRevision(), veto));
        assertFalse(ReviewStage.current(c));
        first = supplementary(c, updated);
        assertEquals(Set.of(Check.REVIEW, Check.NO_IMPROVEMENTS), checks(first));
        c = next(c, first);
        assertFalse(ReviewStage.current(c));
        second = supplementary(c, SECOND);
        assertEquals(StepReport.required(5), checks(second));
        c = next(c, second);
        assertTrue(ReviewStage.current(c));
        assertEquals(6, c.run().step());
    }

    @Test void supplementarySheetErrorsCanBeRepairedWithoutReusingAnInvalidReview() throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveDraft(id, 0, TITLE, CITED);
        var c = reserve(book, ResearchRun.start(id, 6));
        String rules = RuleLoader.selected(HOME, root).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        var blind = review(c, SENTENCE).put("reviewRules", rules);
        var main = coordination(SECOND).put("reviewRules", rules);
        var denied = answer(main, "blocked", false);
        var blocked = new Answer(main, denied.requestId(), true, denied.started(), denied.submitted(), false,
                StepReport.Meaning.BLOCKED);
        var reader = answer(blind, "reader", true);
        var incomplete = ReviewStage.recheck(c, blocked, reader);
        assertFalse(incomplete.requiresPlayer());
        assertTrue(incomplete.receipts().isEmpty());
        assertEquals(ResearchRun.Status.READY, finish(c, incomplete).status());
        c = next(c, incomplete);
        main.put("excerpt", "An unrelated excerpt.");
        var invalid = ReviewStage.recheck(c, answer(main, "format", false), answer(blind, "reader2", true));
        assertFalse(invalid.requiresPlayer());
        assertTrue(invalid.receipts().isEmpty());
        c = next(c, invalid);
        main.put("excerpt", SECOND).put("clear", false).putObject("replacement").put("title", TITLE)
                .put("body", CITED.replace(SENTENCE, "Take $\\boxed{x}$ as a parameter. " + SENTENCE));
        var badEdit = ReviewStage.recheck(c, answer(main, "edit", false), answer(blind, "reader3", true));
        assertFalse(badEdit.requiresPlayer());
        assertTrue(badEdit.gaps().getFirst().contains("排版格式检查"));
        assertTrue(badEdit.receipts().isEmpty());
        assertEquals(c.revision(), c.currentRevision());
        assertEquals(ResearchRun.Status.READY, finish(c, badEdit).status());
        assertTrue(ReviewStage.recheck(c, answer(main, "missing", false), null).requiresPlayer());
    }

    @Test void sameUnscoredSupplementStopsAcrossGroupsAndOneRetryDoesNotStartAnotherLoop() throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable", 2).id();
        book.saveDraft(id, 0, TITLE, CITED);
        var c = reserve(book, ResearchRun.start(id, 6, 2));
        c = next(c, unscored(c, 1));
        var limit = finish(c, unscored(c, 1));
        assertEquals(ResearchRun.Status.LIMIT, limit.status());
        assertFalse(limit.awaitingReferenceChoice());
        c = reserve(book, limit.extend());
        var choice = finish(c, unscored(c, 1));
        assertTrue(choice.awaitingReferenceChoice(), choice.gaps()::toString);
        assertTrue(choice.referenceChoiceReason().contains("3 次"));
        book.saveRun(id, choice);
        var loaded = new Notebook(root, root).run(id).orElseThrow();
        assertEquals(choice, loaded);
        var skipped = loaded.acceptUnverifiedReferences();
        assertEquals(7, skipped.step());
        assertTrue(skipped.acceptedUnverifiedReferences());
        assertTrue(skipped.history().stream().noneMatch(event -> event.action() == ResearchRun.Action.PASS));
        c = reserve(book, loaded.retryReferences());
        var stopped = finish(c, unscored(c, 1));
        assertTrue(stopped.awaitingReferenceChoice());
        assertTrue(stopped.referenceChoiceReason().contains("再试 1 次"));
        assertTrue(stopped.history().getLast().report().receipts().isEmpty());
    }

    @Test void fillingOneScoreOrAddingAnInstructionBreaksTheSupplementStreak() throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add(TITLE, "Which trees are paths?").id(), "stable").id();
        book.saveDraft(id, 0, TITLE, CITED);
        var c = reserve(book, ResearchRun.start(id, 6));
        c = next(c, unscored(c, 2));
        c = next(c, unscored(c, 2));
        c = next(c, unscored(c, 1));
        c = next(c, unscored(c, 1));
        c = next(c, unscored(c, 1, "ref-2"));
        var ready = finish(c, unscored(c, 1, "ref-2"));
        assertEquals(ResearchRun.Status.READY, ready.status());
        c = reserve(book, ready.instruct("one", "请按附录核对。"));
        c = next(c, unscored(c, 1, "ref-2"));
        var full = supplementary(c, SENTENCE);
        assertFalse(full.requiresPlayer());
        assertTrue(full.receipts().stream().anyMatch(r -> r.check() == Check.REVIEW));
    }

    private Evidence unscored(Context c, int count) throws Exception {
        return unscored(c, count, "ref-1");
    }

    private Evidence unscored(Context c, int count, String basis) throws Exception {
        String rules = RuleLoader.selected(HOME, root).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        var blind = review(c, SENTENCE).put("reviewRules", rules).put("basis", basis);
        var scores = blind.path("scores").iterator();
        for (int i = 0; i < count; i++) ((ObjectNode) scores.next()).putNull("score");
        var main = coordination(SECOND).put("reviewRules", rules);
        int number = c.run().history().size();
        return ReviewStage.recheck(c, answer(main, "coordinator-" + number, false),
                answer(blind, "reader-" + number, true));
    }

    private Evidence supplementary(Context c, String anchor) throws Exception {
        var loader = new RuleLoader(HOME.resolve("math_research_public"));
        int number = c.run().history().size();
        var blind = review(c, anchor).put("reviewRules", loader.snapshot(5, RuleLoader.Role.INDEPENDENT).digest());
        var main = coordination(anchor).put("reviewRules", loader.snapshot(5, RuleLoader.Role.COORDINATOR).digest());
        return ReviewStage.recheck(c, answer(main, "coordinator-" + number, false),
                answer(blind, "blind-" + number, true));
    }
}
