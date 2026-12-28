package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class OpeningStageCollisionTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PAGE = "https://example.org/paths";
    private static final List<String> PAGES = List.of(PAGE + "#p2", "https://EXAMPLE.org/paths?ref=sample#p3");

    private static ObjectNode comparison() {
        var data = JSON.createObjectNode().put("channels", "合成目录")
                .put("terms", "finite paths, edge count").put("limits", "仅查合成样例");
        data.putArray("prior").addObject().put("reference", "A. Example, Path lengths (2024).")
                .put("url", PAGE + "#p2").put("locator", "p. 2, Theorem 1")
                .put("assumptions", "有限路径").put("result", "边数为顶点数减一")
                .put("comparison", "假设一致且结论完全覆盖目标").put("relation", "covered");
        return data;
    }

    @Test void placeholdersCannotStandInForLocatedEvidence() {
        for (String key : List.of("locator", "assumptions", "result", "comparison")) {
            for (String placeholder : List.of("待核。", "（未知）", "ＴＢＤ！", "N/A.", "暂无", "null", "")) {
                var data = comparison();
                ((ObjectNode) data.at("/prior/0")).put(key, placeholder);
                var error = assertThrows(IOException.class,
                        () -> OpeningStageSearch.parse(data, LocalDate.now(), PAGES), key + " " + placeholder);
                assertTrue(error.getMessage().contains(key));
            }
        }
    }

    @Test void anExplicitLackOfAssumptionsDoesNotReplaceOtherCollisionEvidence() throws Exception {
        var data = comparison();
        var work = (ObjectNode) data.at("/prior/0");
        work.put("assumptions", "无");
        var search = OpeningStageSearch.parse(data, LocalDate.now(), PAGES);
        assertTrue(search.covered());
        assertTrue(search.report().contains("假设 无\n"));
        assertTrue(search.report().contains("匹配（检索页 1）"));
        for (String key : List.of("locator", "result", "comparison")) {
            var invalid = data.deepCopy();
            ((ObjectNode) invalid.at("/prior/0")).put(key, "无");
            assertThrows(IOException.class, () -> OpeningStageSearch.parse(invalid, LocalDate.now(), PAGES), key);
        }
        work.remove("assumptions");
        assertThrows(IOException.class, () -> OpeningStageSearch.parse(data, LocalDate.now(), PAGES));
        work.put("assumptions", "无 private@example.invalid");
        assertThrows(IOException.class, () -> OpeningStageSearch.parse(data, LocalDate.now(), PAGES));
    }

    @Test void multipleLocationsOfOnePaperCannotGiveItConflictingCoverage() throws Exception {
        var data = comparison();
        var search = OpeningStageSearch.parse(data.put("limits", "无"), LocalDate.now(), PAGES);
        assertTrue(search.report().contains("未查渠道与风险 无\n"));
        assertTrue(search.covered());
        assertTrue(search.references().endsWith(PAGE + "#p2"));
        assertTrue(search.report().contains("匹配（检索页 1）"));
        assertFalse(search.report().contains("检索页 2"));
        data.withArray("prior").add(((ObjectNode) data.at("/prior/0")).deepCopy()
                .put("url", "https://EXAMPLE.org/paths#p3").put("locator", "p. 3").put("relation", "partial"));
        assertThrows(IOException.class, () -> OpeningStageSearch.parse(data, LocalDate.now(), PAGES));
    }

    @Test void onlyEvidenceForTheAuthorizedQuestionCanStopTheLastRound(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Paths", "How many edges does a path have?").id(), "stable", 1).id();
        var revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, book.run(id).orElseThrow().dispatch(revision, "synthetic"));
        var context = new Stage.Context(book, home, profile, run, 0, 70, revision);
        var stage = new OpeningStage();
        var now = Instant.now();
        var malformed = comparison();
        malformed.putObject("derivative").put("question", "Count cycles instead.");
        for (var data : List.of(JSON.createObjectNode(), comparison().put("derivative", "Count cycles instead."), malformed)) {
            var answer = new Stage.Answer(data, "invalid", true, now, now, false, Meaning.COLLISION, PAGES);
            var rejected = stage.apply(context, answer, null);
            assertTrue(rejected.receipts().isEmpty());
            assertFalse(rejected.gaps().isEmpty());
        }
        String file = "research/opening/attempt-" + run.history().size() + "-prior.txt";
        assertTrue(book.store().readEvidence(id, file).isEmpty());

        var answer = new Stage.Answer(comparison(), "valid", true, now, now, false, Meaning.COLLISION, PAGES);
        var evidence = stage.apply(context, answer, null);
        String quote = "前作定理一覆盖当前问题。";
        var report = new StepReport(revision, quote, Meaning.COLLISION, quote, evidence.gaps(), evidence.receipts());
        var waiting = book.saveRun(id, run.finish(run.pending().id(), report));
        assertEquals(ResearchRun.Status.COLLISION, waiting.status());
        assertEquals(1, waiting.used());
        assertEquals(waiting, waiting.finish(run.pending().id(), report));

        for (var meaning : List.of(Meaning.COLLISION, Meaning.BLOCKED)) {
            var retry = book.saveRun(id, waiting.derive().dispatch(revision, "synthetic"));
            var next = new Stage.Context(book, home, profile, retry, 0, 70, revision);
            var data = comparison().put("derivative", "Count paths by their degree sequence.");
            if (meaning == Meaning.BLOCKED) ((ObjectNode) data.at("/prior/0")).put("relation", "partial");
            var result = stage.apply(next, new Stage.Answer(data, retry.pending().id(), true, now, now,
                    false, meaning, PAGES), null);
            var check = meaning == Meaning.COLLISION ? StepReport.Check.OVERLAP : StepReport.Check.PRIOR_WORK;
            assertEquals(List.of(check), result.receipts().stream().map(StepReport.Receipt::check).toList());
            String summary = meaning == Meaning.COLLISION ? "衍生问题仍被覆盖。" : "尚未找到可行的衍生问题。";
            var reply = new StepReport(revision, summary, meaning, summary, result.gaps(), result.receipts());
            waiting = book.saveRun(id, retry.finish(retry.pending().id(), reply));
            assertEquals(ResearchRun.Status.COLLISION, waiting.status());
        }
        assertTrue(book.store().open(id).versions().isEmpty());
    }
}
