package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class LessonRevisionTest {
    private static final String BEFORE = "Every finite tree contains an edge.";
    private static final String AFTER = "A finite tree with at least two vertices contains an edge.";
    private static final String ANCHOR = "【第1版正文第3行】" + BEFORE;
    private static final String WRAPPED_BEFORE = BEFORE.replace("tree contains", "tree\n  contains");
    private static final String WRAPPED_AFTER = AFTER.replace("two vertices", "two\nvertices");
    private static final String PATH = "research/optimization/round-1.json";
    private static final String PRIVATE = "UNSHARED_MATERIAL";
    private static final JsonMapper JSON = new JsonMapper();
    private final LessonsStage stage = new LessonsStage();
    @TempDir Path home;

    // Archive synthetic step-three evidence through the actual paper store. The old and
    // revised articles both precede the final edition that the lesson will be bound to.
    private Stage.Context ready(String variant) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "When does a finite tree contain an edge?");
        var id = book.start(card.id(), "", 1).id();
        String quote = variant.equals("private") ? "Contact the author at private@example.org." : BEFORE;
        if (variant.startsWith("short")) quote = "n > 0";
        if (variant.equals("numbers")) quote = "1 > 0";
        boolean wrapped = variant.startsWith("wrapped");
        if (wrapped) quote = WRAPPED_BEFORE;
        if (variant.equals("wrapped-blank")) quote = quote.replace("\n", "\n\n");
        if (variant.equals("wrapped-contact")) quote = BEFORE + " private@example.\norg";
        String original = PRIVATE + "\n\n" + quote;
        if (variant.equals("wrapped-duplicate")) original += "\n" + BEFORE;
        if (variant.equals("wrapped-private")) original += " private@example.org";
        if (variant.equals("duplicate") || variant.equals("short-duplicate")) original += "\n" + quote;
        if (variant.equals("whole")) original = quote;
        if (variant.equals("attribution") || variant.equals("short-attribution")) original = PRIVATE + "\nAuthor: " + quote;
        book.saveDraft(id, 0, "Trees", original);
        String old = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 3, 1).dispatch(old, "test-optimization");
        String corrected = wrapped ? WRAPPED_AFTER : AFTER;
        book.saveDraft(id, 1, "Trees", PRIVATE + "\n" + corrected);
        String revised = Stage.revisionOf(book, id);
        var row = JSON.createObjectNode().put("attempt", run.pending().id())
                .put("rulesVersion", run.pending().rulesVersion()).put("fromRevision", old).put("revision", revised);
        row.putObject("comparison").put("before", quote).put("after", corrected).put("assessment", PRIVATE);
        if (variant.equals("wrapped-splice")) row.withObject("comparison").put("before", quote + "\n" + corrected);
        if (variant.equals("wrapped-mismatch")) row.withObject("comparison").put("before", BEFORE);
        if (variant.equals("foreign")) row.put("attempt", "other-attempt-1");
        if (variant.equals("version")) row.put("fromRevision", revised);
        if (variant.equals("invented")) row.withObject("comparison").put("before", "Invented claim about trees.");
        byte[] bytes = JSON.writeValueAsBytes(row);
        book.store().saveEvidence(id, PATH, bytes);
        var receipt = new StepReport.Receipt(Check.REVISIONS, revised,
                "optimization-" + ReferenceStageInventory.sha(bytes), PATH);
        var report = new StepReport(revised, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of("需复查"), List.of(receipt));
        run = run.finish(run.pending().id(), revised, report).skip();
        while (run.step() < 7) {
            var dispatched = run.dispatch(revised, "test");
            run = LegacySkip.skip(dispatched.finish(dispatched.pending().id(), StepReport.unverified(revised, PRIVATE)));
        }
        String current = "A singleton tree has no edges.";
        if (variant.equals("restored")) current += "\n" + BEFORE.replace("finite tree", "finite\ntree");
        book.saveDraft(id, 2, "Trees", current);
        book.saveRun(id, run);
        return new Stage.Context(book, home, profile, run, 3, 50, Stage.revisionOf(book, id));
    }

    private static ObjectNode data(String prompt) {
        var binding = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(prompt);
        assertTrue(binding.find());
        return JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", ANCHOR)
                .put("judgment", "原以为树中必有边。").put("discovery", "单顶点树构成反例，需要增加顶点数条件。")
                .put("scope", "允许单顶点的有限树。").put("nextCheck", "证明存在边之前先检查最小规模。");
    }

    private static Stage.Context reserve(Stage.Context ready) throws Exception {
        var run = ready.run().dispatch(ready.revision(), "test-lessons");
        ready.notebook().saveRun(ready.id(), run);
        return new Stage.Context(ready.notebook(), ready.home(), ready.profile(), run, ready.edition(),
                ready.targetPercent(), ready.revision());
    }

    @Test void readsTheActualOptimizationRecordAfterAnEarlierStepAndALocalBuild() throws Exception {
        verifyOptimization(BEFORE, AFTER, "7");
    }

    @Test void readsWrappedExcerptsFromTheActualOptimizationRecordAfterALocalBuild() throws Exception {
        verifyOptimization(WRAPPED_BEFORE, WRAPPED_AFTER, "7至8");
    }

    @Test void aShortRevisedHypothesisSurvivesOptimizationAndAutomaticShelving() throws Exception {
        var ready = optimize("A tree on $n$ vertices contains an edge if $n > 0$.", "n > 0", "n > 1");
        verifyShelving(ready, "n > 0", 7, "n > 1", 7);
    }

    @Test void aShortQuoteStillRequiresTheExactArchivedTextAndEdition() throws Exception {
        var c = reserve(ready("short"));
        String prompt = stage.context(c);
        String locator = "【第1版正文第3行】n > 0";
        assertTrue(prompt.contains(locator));
        for (var wrong : List.of("【第1版正文第3行】n>0", "【第2版正文第3行】n > 0", "【第1版正文第3行】n > 1")) {
            var response = LessonsStageTest.approved(data(prompt).put("anchor", wrong), "local");
            assertTrue(stage.apply(c, response, null).receipts().isEmpty());
        }
        assertFalse(Files.exists(home.resolve("paper_lessons_learned")));
    }

    private void verifyOptimization(String before, String after, String lines) throws Exception {
        var ready = optimize(before, before, after);
        String material = stage.context(ready);
        assertTrue(material.contains("【第1版正文第" + lines + "行】" + BEFORE));
        assertTrue(material.contains("【第2版正文第" + lines + "行】" + AFTER));
    }

    private Stage.Context optimize(String statement, String before, String after) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a supported local TeX installation");
        copyRules(2);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "When does a finite tree contain an edge?");
        var id = book.start(card.id(), "", 1).id();
        String support = "Any path joining two distinct vertices uses at least one edge.";
        String body = "# Abstract\nWe study edge existence.\n\n# Introduction\nWe use finite trees as in [1].\n\n"
                + "Theorem. " + statement + "\n\n# Proof\n" + support
                + "\n\n# References\n[1] Synthetic example, Trees (2020). https://example.org/trees";
        book.saveDraft(id, 0, "Trees", body);
        String old = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 2, 1).dispatch(old, "journal");
        run = run.finish(run.pending().id(), StepReport.unverified(old, "未选刊")).skip().dispatch(old, "optimize");
        book.saveRun(id, run);
        var c = new Stage.Context(book, home, profile, run, 1, 50, old);
        var optimization = new OptimizeStage();
        var code = Pattern.compile("本轮绑定码 ([a-f0-9]+)").matcher(optimization.context(c));
        assertTrue(code.find());
        var data = JSON.createObjectNode().put("binding", code.group(1)).putNull("journal").putNull("route")
                .put("targetPercent", 50).put("title", "Trees").put("body", body.replace(before, after))
                .put("claim", statement.replace(before, after)).put("support", support)
                .put("before", before).put("after", after)
                .put("question", "有限树何时至少有一条边").put("deferred", "暂缓无限图上的类似问题")
                .put("weakness", "此前遗漏单点树").put("impact", "排除单个顶点的情形")
                .put("assessment", "补足必要的顶点数假设").putNull("estimate").put("stop", "continue");
        var answer = new Stage.Answer(data, "synthetic", true, Instant.now(), Instant.now(), false,
                StepReport.Meaning.INCOMPLETE, List.of(), null, null, true);
        var edit = optimization.apply(c, answer, null);
        assertTrue(edit.receipts().stream().anyMatch(r -> r.check() == Check.REVISIONS), edit.gaps()::toString);
        assertTrue(book.articleBuildVerified(id, 2));
        var report = new StepReport(edit.revision(), "继续修订", StepReport.Meaning.INCOMPLETE,
                "继续修订", edit.gaps(), edit.receipts());
        run = run.finish(run.pending().id(), edit.revision(), report).skip();
        while (run.step() < 7) {
            var sent = run.dispatch(edit.revision(), "test");
            run = LegacySkip.skip(sent.finish(sent.pending().id(), StepReport.unverified(edit.revision(), PRIVATE)));
        }
        book.saveRun(id, run);
        var ready = new Stage.Context(book, home, profile, run, 2, 50, edit.revision());
        String material = stage.context(ready);
        assertFalse(material.contains("此前遗漏单点树") || material.contains(support));
        return ready;
    }

    private void copyRules(int step) throws Exception {
        var rules = Path.of("math_research_public");
        for (String name : new RuleLoader(rules).snapshot(step, RuleLoader.Role.COORDINATOR).paths()) {
            var file = home.resolve(rules).resolve(name);
            Files.createDirectories(file.getParent());
            if (Files.notExists(file)) Files.copy(rules.resolve(name), file);
        }
    }

    @Test void pilotUsesOnlyCommittedExcerptsAndStoresOnlyTheTwoVerifiedLocations() throws Exception {
        verifyShelving(ready("valid"), BEFORE, 3, AFTER, 2);
    }

    private void verifyShelving(Stage.Context ready, String before, int from, String after, int to) throws Exception {
        copyRules(7);
        String old = "【第1版正文第" + from + "行】" + before;
        String revised = "【第2版正文第" + to + "行】" + after;
        String prompt = stage.context(ready);
        assertTrue(prompt.contains(old));
        assertTrue(prompt.contains(revised));
        String summary = "研究经验整理完成。如果下次要证明一棵树至少有一条边，先检查单顶点情形。";
        var calls = new AtomicInteger();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(1, calls.incrementAndGet());
                assertEquals(7, step);
                assertFalse(search || independent);
                assertTrue(message.input().contains(old));
                assertTrue(message.input().contains(revised));
                assertFalse(message.input().contains(PRIVATE));
                assertFalse(message.input().contains(PATH));
                var fields = data(message.input()).put("anchor", old);
                fields.putObject("selfCheck").put("evidence", true).put("scope", true).put("nextAction", true);
                return """
                        {"status":"COMPLETE","summary":"%s","quote":"整理完成","gaps":[],"data":%s}
                        """.formatted(summary, fields);
            }
        };
        try (var pilot = new ResearchPilot(ready.notebook(), home, ready.profile(), 1, Map.of(7, stage), ignored -> {})) {
            var done = pilot.start(ready.run(), 50, ready.revision(), channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
            assertEquals(1, calls.get());
            assertEquals(3, done.history().getLast().report().receipts().size());
        }
        var reopened = new Notebook(home, ready.profile());
        var saved = reopened.run(ready.id()).orElseThrow();
        assertEquals(ResearchRun.Status.SHELVED, saved.status());
        var last = saved.history().getLast();
        assertEquals(ResearchRun.Action.PASS, last.action());
        assertEquals(summary, last.report().reply());
        assertTrue(last.report().gaps(7).isEmpty());
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(ready.id()));
        var savedBook = new LessonBook(home).inspect(reopened.store(), ready.id(), ready.edition());
        assertTrue(savedBook.indexed() && savedBook.checklistReady());
        assertEquals(1, savedBook.lessons().size());
        assertEquals("第 1 版正文第 " + from + " 行，修订后第 2 版正文第 " + to + " 行",
                savedBook.lessons().getFirst().evidence());
        for (String file : List.of(ready.id() + ".md", "README.md", "paper_checklist.md")) {
            String text = Files.readString(home.resolve("paper_lessons_learned").resolve(file));
            assertFalse(text.contains(before) || text.contains(after) || text.contains(PRIVATE));
        }
    }

    @Test void aFoldedHistoricalQuoteKeepsBothEditionAndLineRangesAfterReopening() throws Exception {
        var c = reserve(ready("wrapped"));
        var prompt = stage.context(c);
        String old = "【第1版正文第3至4行】" + BEFORE;
        String corrected = "【第2版正文第2至3行】" + AFTER;
        assertTrue(prompt.contains(old) && prompt.contains(corrected));
        assertFalse(prompt.contains(PRIVATE) || prompt.contains(PATH));
        for (var wrong : List.of(ANCHOR, "【第1版正文第2至4行】" + BEFORE, "【第2版正文第3至4行】" + BEFORE,
                "【第1版正文第3至4行】Every finite tree contains", old + " " + AFTER, corrected)) {
            var result = stage.apply(c, LessonsStageTest.approved(data(prompt).put("anchor", wrong), "local"), null);
            assertTrue(result.receipts().isEmpty());
        }
        assertFalse(Files.exists(home.resolve("paper_lessons_learned")));
        var reply = LessonsStageTest.approved(data(prompt).put("anchor", old), "local");
        var saved = stage.apply(c, reply, null);
        assertEquals(3, saved.receipts().size(), saved.gaps()::toString);
        var reopened = new Notebook(home, c.profile());
        var lesson = new LessonBook(home).inspect(reopened.store(), c.id(), 3).lessons().getFirst();
        assertEquals("第 1 版正文第 3 至 4 行，修订后第 2 版正文第 2 至 3 行", lesson.evidence());
        for (String file : List.of(c.id() + ".md", "README.md", "paper_checklist.md")) {
            var text = Files.readString(home.resolve("paper_lessons_learned").resolve(file));
            assertFalse(text.contains(BEFORE) || text.contains(AFTER) || text.contains(PRIVATE));
        }
    }

    @Test void aVerifiedRevisionCodeResolvesBothArchivedRangesWithoutRequiringAnExcerpt() throws Exception {
        var c = reserve(ready("wrapped"));
        var prompt = stage.context(c);
        assertTrue(prompt.contains("修订定位码 【V1-V2】"));
        assertTrue(prompt.contains("【V3-S0-P1】"));
        for (String wrong : List.of("【V2-V3】", "【V1-V3】", "【V2-V1】", "【V1-S0-P1】")) {
            var rejected = stage.apply(c, LessonsStageTest.approved(data(prompt).put("anchor", wrong), "local"), null);
            assertTrue(rejected.receipts().isEmpty());
        }
        assertFalse(Files.exists(home.resolve("paper_lessons_learned")));
        var reply = LessonsStageTest.approved(data(prompt).put("anchor", "【V1-V2】"), "local");
        var saved = stage.apply(c, reply, null);
        assertEquals(3, saved.receipts().size(), saved.gaps()::toString);
        var reopened = new Notebook(home, c.profile());
        var lesson = new LessonBook(home).inspect(reopened.store(), c.id(), 3).lessons().getFirst();
        assertEquals("第 1 版正文第 3 至 4 行，修订后第 2 版正文第 2 至 3 行", lesson.evidence());
    }

    @Test void theLocatorMustMatchTheOfferedOldQuoteExactlyAndRemainBoundThroughSave() throws Exception {
        var ready = ready("valid");
        String prompt = stage.context(ready);
        var c = reserve(ready);
        assertEquals(prompt, stage.context(c));
        assertTrue(prompt.contains(ANCHOR));
        for (String locator : List.of(BEFORE, "【第1版正文第1行】" + BEFORE, "【第2版正文第2行】" + AFTER,
                "【第1版正文第3行】Every finite tree", "【第1版正文第1行】" + PRIVATE)) {
            var result = stage.apply(c, LessonsStageTest.approved(data(prompt).put("anchor", locator), "local"), null);
            assertTrue(result.receipts().isEmpty());
            assertFalse(result.gaps().toString().contains(PRIVATE));
        }
        c.notebook().store().saveEvidence(c.id(), PATH, JSON.writeValueAsBytes(Map.of("changed", true)));
        assertFalse(stage.context(c).contains(BEFORE));
        var stale = stage.apply(c, LessonsStageTest.approved(data(prompt).put("anchor", "【V1-V2】"), "local"), null);
        assertTrue(stale.receipts().isEmpty());
        assertTrue(stale.gaps().getFirst().contains("绑定码"));
        var refused = stage.apply(c, LessonsStageTest.approved(data(prompt), "local"), null);
        assertTrue(refused.receipts().isEmpty());
        assertTrue(refused.gaps().getFirst().contains("绑定码"));
        assertFalse(Files.exists(home.resolve("paper_lessons_learned")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"foreign", "version", "invented", "restored", "private", "attribution", "duplicate", "whole",
            "wrapped-blank", "wrapped-splice", "wrapped-mismatch", "wrapped-duplicate", "wrapped-private",
            "wrapped-contact", "short-duplicate", "short-attribution", "numbers"})
    void unverifiedAmbiguousPrivateOrRestoredExcerptsAreNeverOfferedOrAccepted(String variant) throws Exception {
        var c = reserve(ready(variant));
        var prompt = stage.context(c);
        assertFalse(prompt.contains("修订前摘句") || prompt.contains(BEFORE) || prompt.contains(AFTER)
                || prompt.contains("private@example") || prompt.contains(PRIVATE));
        assertFalse(prompt.contains("【V1-V2】"));
        var wrong = LessonsStageTest.approved(data(prompt).put("anchor", "【V1-V2】"), "local");
        assertTrue(stage.apply(c, wrong, null).receipts().isEmpty());
        assertTrue(stage.apply(c, LessonsStageTest.approved(data(prompt), "local"), null).receipts().isEmpty());
        assertFalse(Files.exists(home.resolve("paper_lessons_learned")));
    }
}
