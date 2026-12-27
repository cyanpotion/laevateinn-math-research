package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class JournalMigrationTest {
    private static final Path HOME = Path.of(".");
    private static final String BASIS = "同刊公开资料没有同类稿件的独立录用统计";
    private static final String UNCERTAINTY = "有限树短证明的样本不足以推断本稿概率";
    @TempDir Path root;
    private Stage.Context selected;

    @BeforeEach void selectWithoutAnEstimate() throws IOException {
        var profile = root.resolve("original");
        var book = new Notebook(HOME, profile, root.resolve("collection"));
        var id = book.start(book.topics().add("Finite trees", "Is a path unique?").id(), "stable").id();
        book.store().saveDraft(id, "A tree has a unique path between any two vertices.", null);
        var revision = Stage.revisionOf(book, id);
        var opening = book.run(id).orElseThrow().dispatch(revision, "opening");
        var receipts = StepReport.required(1).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", "synthetic")).toList();
        var next = opening.finish(opening.pending().id(), new StepReport(revision, "初稿完成",
                StepReport.Meaning.COMPLETE, "初稿完成", List.of(), receipts));
        var rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR);
        var run = book.saveRun(id, next.dispatch(revision, rules.digest()));
        var context = new Stage.Context(book, HOME, profile, run, 1, 70, revision);
        var data = JournalStageTest.sample();
        var row = (ObjectNode) data.at("/routes/0");
        row.put("本稿录用区间", "无法估计").put("不确定性", UNCERTAINTY)
                .put("录用估计来源", row.path("录用估计来源").asText().replace("合成检索依据 录用估计", BASIS));
        var evidence = new JournalStage().apply(context, new Stage.Answer(data, "survey", true), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var report = new StepReport(revision, "选刊完成", StepReport.Meaning.COMPLETE,
                "选刊完成", List.of(), evidence.receipts());
        var ready = book.saveRun(id, run.finish(run.pending().id(), report));
        assertEquals(3, ready.step());
        selected = new Stage.Context(book, HOME, profile, ready, 1, 70, revision);
    }

    private Stage.Context moveProfile(Stage.Context source, String directory) throws IOException {
        var target = root.resolve(directory);
        Files.createDirectories(target.resolve("journal"));
        Files.copy(source.profile().resolve("journal/plans.json"), target.resolve("journal/plans.json"));
        Files.createDirectory(target.resolve("venues"));
        try (var forms = Files.newDirectoryStream(source.profile().resolve("venues"), "*.txt")) {
            for (var form : forms) Files.copy(form, target.resolve("venues").resolve(form.getFileName()));
        }
        // Only the profile moves. The paper, workflow history and rules are the same.
        var book = new Notebook(HOME, target, root.resolve("collection"));
        var run = book.run(source.id()).orElseThrow();
        assertEquals(source.run(), run);
        assertEquals(source.revision(), Stage.revisionOf(book, source.id()));
        var reopened = new Stage.Context(book, HOME, target, run, 1, 70, source.revision());
        var original = form(source).split("\n", 2);
        var moved = form(reopened).split("\n", 2);
        assertNotEquals(original[0], moved[0], "The editor must remain bound to the profile path");
        assertEquals(original[1], moved[1]);
        return reopened;
    }

    private static String form(Stage.Context context) throws IOException {
        return VenueDesk.template(context.notebook(), context.id(), 1, HOME, context.profile());
    }

    @Test void unchangedGeneratedSurveyRetainsTheExplanationAcrossProfilePaths() throws IOException {
        var before = JournalStage.firstChoice(selected);
        assertEquals(BASIS, before.basis());
        assertEquals(UNCERTAINTY, before.uncertainty());
        assertEquals(-1, before.low());
        assertEquals(-1, before.high());
        var reopened = moveProfile(selected, "迁移后 profile");
        var after = JournalStage.firstChoice(reopened);
        assertEquals(BASIS, after.basis());
        assertEquals(UNCERTAINTY, after.uncertainty());
        assertEquals(before, after);
        var input = new OptimizeStage().context(selected);
        assertTrue(input.contains(BASIS) && input.contains(UNCERTAINTY));
        assertEquals(input, new OptimizeStage().context(reopened));
    }

    @Test void manualNotesNeverRestoreTheOldForecastOrEnterTheNextRequest() throws IOException {
        var reopened = moveProfile(selected, "new profile");
        var localBasis = "仅供本人查阅的样本清单";
        var localUncertainty = "留待本地讨论的个人判断";
        var edited = form(reopened).replace(BASIS, localBasis).replace(UNCERTAINTY, localUncertainty);
        assertTrue(edited.contains("本稿录用区间=无法估计"));
        var saved = VenueDesk.save(reopened.notebook(), reopened.id(), 1, HOME, reopened.profile(), edited);
        assertTrue(saved.startsWith("已保存"), saved);
        var stored = form(reopened);
        assertTrue(stored.contains(localBasis) && stored.contains(localUncertainty));
        for (var current : List.of(reopened, moveProfile(reopened, "second move"))) {
            var desk = new VenueAutomation(current.notebook(), current.id(), 1, HOME, current.profile());
            assertTrue(desk.deskPlan().selected().estimate().isEmpty());
            var choice = JournalStage.firstChoice(current);
            assertEquals("Example 1", choice.journal());
            assertEquals(-1, choice.low());
            assertEquals(-1, choice.high());
            var input = new OptimizeStage().context(current);
            assertTrue(input.contains(choice.journal()));
            for (var excluded : List.of(BASIS, UNCERTAINTY, localBasis, localUncertainty)) {
                assertFalse(choice.basis().contains(excluded) || choice.uncertainty().contains(excluded));
                assertFalse(input.contains(excluded));
            }
        }
    }
}
