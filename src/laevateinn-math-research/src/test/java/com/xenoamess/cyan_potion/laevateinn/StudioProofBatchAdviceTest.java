package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioProofBatchAdviceTest {
    private static final String PROGRESS = "已暂存 %s 项声明，共 %s 项。尚未验证，下轮从第 %s 项继续。";
    private static final String LAST = "末段未保存。请复核全文，从本轮起点重交末段。如需改前段，请重交完整清单和全部证明。";

    private static ResearchRun retry(int step, int limit, List<String> gaps, int local) {
        var run = ResearchRun.start("paper", step, limit).dispatch("v1", "rules");
        return run.finish(run.pending().id(), new StepReport("v1", "Private manuscript", StepReport.Meaning.INCOMPLETE,
                "Private manuscript", gaps, List.of(), local));
    }

    @Test void onlyTheLocalProgressAppearsBetweenRoundsAndAtTheGroupLimit() {
        var examples = Map.of(PROGRESS.formatted(1, 3, 2), "本机已暂存 1 项声明，共 3 项。尚未验证",
                PROGRESS.formatted(999, 1000, 1000), "本机已暂存 999 项声明，共 1000 项。尚未验证",
                PROGRESS.formatted(20_000, 20_001, 20_001), "本机已暂存 20000 项声明，共 20001 项。尚未验证", LAST, LAST);
        examples.forEach((actual, expected) -> {
            String forged = PROGRESS.formatted(7, 71, 8);
            for (int limit : List.of(1, 2)) {
                var run = retry(4, limit, List.of(forged, "Private gap", actual), 1);
                for (var view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                    assertTrue(view.contains(expected), view);
                    assertFalse(view.contains("下轮从第") || view.contains("暂存 7 项") || view.contains("Private"), view);
                }
                assertEquals(limit == 1 ? ResearchRun.Status.LIMIT : ResearchRun.Status.READY, run.status());
                assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
                assertTrue(run.history().getLast().report().receipts().isEmpty());
                assertEquals(List.of(actual), run.history().getLast().report().localGaps());
            }
        });
    }

    @Test void savedProgressDoesNotPromiseTheSameStartingItemInAnotherLibrary() {
        String saved = PROGRESS.formatted(1, 3, 2);
        var run = retry(4, 1, List.of(saved), 1);
        String history = "上轮记录显示，本机已暂存 1 项声明，共 3 项。尚未验证。续接起点以当前论文库重新核对的结果为准。";
        for (var state : List.of(run, run.pause(), run.stop())) {
            assertEquals(List.of(history), StudioReview.guidance(state));
            for (var view : List.of(StudioReview.template(state), StudioTimeline.report(state))) {
                assertTrue(view.contains(history), view);
                assertFalse(view.contains("第 2 项"), view);
            }
        }
        assertTrue(run.gaps().contains(saved));
        assertTrue(StudioReview.guidance(run.extend()).isEmpty());
    }

    @Test void aNewAttemptInstructionOrGroupHidesThePreviousAdvice() {
        var run = retry(4, 2, List.of(LAST), 1);
        assertTrue(StudioTimeline.report(run.pause()).contains(LAST));
        assertTrue(StudioReview.guidance(run.dispatch("v1", "rules")).isEmpty());
        assertTrue(StudioReview.guidance(run.instruct("id", "New instruction")).isEmpty());
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(LAST), 1).extend()).isEmpty());
    }

    @Test void untrustedInconsistentOrDecoratedGapsNeverBecomeProgress() {
        String progress = PROGRESS.formatted(1, 71, 2);
        for (String hint : List.of(progress, LAST)) {
            assertTrue(StudioReview.guidance(retry(4, 1, List.of(hint), 0)).isEmpty());
            for (int step : List.of(3, 5, 6))
                assertTrue(StudioReview.guidance(retry(step, 1, List.of(hint), 1)).isEmpty());
            for (String gap : List.of("Private " + hint, hint + "\nPrivate manuscript", hint + " C:\\private"))
                assertTrue(StudioReview.guidance(retry(4, 1, List.of(gap), 1)).isEmpty());
        }
        for (String gap : List.of(PROGRESS.formatted(0, 2, 1), PROGRESS.formatted("01", 2, 2),
                PROGRESS.formatted(1, 1, 2), PROGRESS.formatted(1, 3, 3), PROGRESS.formatted(2, 1, 3),
                PROGRESS.formatted(1, "2147483648", 2), PROGRESS.formatted(1, 71, "2147483648")))
            assertTrue(StudioReview.guidance(retry(4, 1, List.of(gap), 1)).isEmpty(), gap);
    }

    @Test void aStorageProblemIsVisibleWithoutPassingThroughArbitraryDetails() {
        var issue = "本机分批草稿无法安全读写。请检查档案或改交完整清单和全部证明。";
        var run = ResearchRun.start("paper", 4, 2).dispatch("v1", "rules");
        var report = new StepReport("v1", "", StepReport.Meaning.BLOCKED, "", List.of(issue), List.of(), 1);
        assertEquals(List.of(issue), StudioReview.guidance(run.finish(run.pending().id(), report)));
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(issue + " secret"), 1)).isEmpty());
    }

    @Test void aVerifiedPartialSaveDisplaysItsMatchingRejectionOnly() {
        String progress = PROGRESS.formatted(1, 71, 2);
        String rejected = "declarations 第 2 项未通过检查。statement 的参数或命题超出支持的语法。请核对变量名、类型和运算。";
        for (int limit : List.of(1, 2)) {
            var report = retry(4, limit, List.of("Private", progress, rejected), 2);
            var hints = StudioReview.guidance(report);
            assertEquals(2, hints.size());
            assertTrue(hints.getFirst().contains("已暂存 1 项"));
            assertEquals(rejected, hints.getLast());
            assertFalse(StudioTimeline.report(report).contains("Private"));
        }
        for (String fault : List.of(rejected.replace("第 2 项", "第 3 项"), rejected + " Private", LAST)) {
            var hints = StudioReview.guidance(retry(4, 1, List.of(progress, fault), 2));
            assertFalse(hints.toString().contains("已暂存") || hints.toString().contains("Private"));
        }
        assertFalse(StudioReview.guidance(retry(4, 1, List.of(progress, rejected), 1)).toString().contains("已暂存"));
    }

    @Test void conflictingLocalResultsCannotBePresentedAsASavedBatch() {
        String progress = PROGRESS.formatted(1, 71, 2);
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(progress, LAST), 2)).isEmpty());
        var run = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        var receipt = new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", "source", "location");
        var report = new StepReport("v1", "", StepReport.Meaning.INCOMPLETE, "", List.of(progress), List.of(receipt), 1);
        assertTrue(StudioReview.guidance(run.finish(run.pending().id(), report)).isEmpty());
    }

    private static ResearchRun emptyAfterOneSave(Path home, Path profile, int saved) throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("proof.md"), "Synthetic proof inventory.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"4":["proof.md"]}}
                """);
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "stable", 3).id();
        book.saveDraft(id, "Identities", "Claim A.\nClaim B.");
        var rows = new ArrayList<ClaimDesk.Row>();
        for (int i = 1; i <= saved; i++) {
            rows.add(new ClaimDesk.Row("C" + i, List.of(1), "Claim A.", "无", "正文第 1 行", "Private.first" + i));
        }
        rows.add(new ClaimDesk.Row("C" + (saved + 1), List.of(2), "Claim B.", "无", "正文第 2 行", "Private.second"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        String revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var first = ResearchRun.start(id, 4, 3).dispatch(revision, policy);
        var run = first.finish(first.pending().id(), StepReport.unverified(revision, "Private"));
        var stage = new ProofStage();
        for (int start : List.of(1, saved + 1)) {
            run = book.saveRun(id, run.dispatch(revision, policy));
            var context = new Stage.Context(book, home, profile, run, 1, 70, revision);
            var key = Pattern.compile("清单码 ([0-9a-f]{16})，start=" + start).matcher(stage.context(context));
            assertTrue(key.find());
            var data = JSON.createObjectNode();
            data.putArray("claims");
            var items = data.putObject("proofBatch").put("key", key.group(1)).put("start", start).putArray("items");
            if (start == 1) {
                for (int i = 0; i < saved; i++)
                    items.addObject().put("statement", "(n : Nat) : n = n").put("proof", "rfl");
            }
            var now = Instant.now();
            var result = stage.apply(context, new Stage.Answer(data, "batch", false, now, now, false,
                    StepReport.Meaning.INCOMPLETE), null);
            run = book.saveRun(id, run.finish(run.pending().id(), new StepReport(revision, "Private",
                    StepReport.Meaning.INCOMPLETE, "Private", List.of(PROGRESS.formatted(7, 71, 8),
                    result.gaps().getFirst()), List.of(), 1)));
        }
        return run;
    }

    private static String openReview(ResearchSession s) throws Exception {
        var forms = new ArrayList<String>();
        s.editor = (title, text, confirm) -> {
            assertTrue(title.contains("调整轮次"), title);
            assertEquals(StudioReview.template(s.run), text);
            assertTrue(text.contains("本轮未交出完整的单项证明，续写起点未变。"));
            assertFalse((title + text).contains("Private") || (title + text).contains("暂存 7 项"));
            forms.add(title);
        };
        var button = s.state().path("controls").valueStream()
                .filter(c -> "manual_review".equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", button.path("x").asInt())
                .put("y", button.path("y").asInt())).path("ok").asBoolean());
        while (!s.progress.isEmpty()) {
            s.tick();
            if (!s.progress.isEmpty()) Thread.sleep(5);
        }
        assertEquals(1, forms.size());
        return forms.getFirst();
    }

    @ParameterizedTest @Timeout(60)
    @ValueSource(ints = {1, 1000, 1001})
    void emptyBatchShowsOnlyTheRecheckedPositionInTheReviewHeader(int saved, @TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var run = emptyAfterOneSave(home, profile, saved);
        try (var s = new ResearchSession(home, profile, false)) {
            for (var action : List.of("library", "book_0", "research_record"))
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
            assertTrue(openReview(s).contains("本机已暂存 " + saved + " 项声明，尚未验证。下轮从第 " + (saved + 1) + " 项继续。"));
            try (var files = Files.list(profile.resolve("proof-batches"))) {
                Files.writeString(files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow(), "Private");
            }
            String damaged = openReview(s);
            assertFalse(damaged.contains("已暂存") || damaged.contains("下轮从第"));
            assertEquals(run, s.notebook.run(run.id()).orElseThrow());
        }
    }
}
