package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OpeningGoalTest {
    @TempDir Path root;

    @Test void existingGoalNamesKeepTheirOriginalUtf8Binding() {
        assertEquals("research/opening/goal-353c75b5282f3abc2011fd25ca020252b4f72c30b8fddff1d96b2db55966a340.txt",
                OpeningGoal.path("paths", "current", OpeningGoal.text("Count vertices.")));
    }

    private static ResearchRun derive(Notebook book, String id) throws IOException {
        var pending = book.run(id).orElseThrow().dispatch("draft", "rules");
        var overlap = new Receipt(Check.OVERLAP, "draft", "first", "prior");
        var collision = pending.finish(pending.pending().id(), new StepReport("draft", "已覆盖",
                StepReport.Meaning.COLLISION, "已覆盖", List.of(), List.of(overlap)));
        return collision.derive().dispatch("draft", "rules");
    }

    @Test void longGoalSurvivesReopeningForContinuationAndLocalComparisonOnlyWhileIntact() throws IOException {
        var profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "").id();
        var next = derive(book, id);
        String prefix = "比较每条路径的权重。".repeat(1000);
        String target = prefix + "末项只计入一次。";
        var accepted = goal(book, id, "current", target);
        book.saveRun(id, finish(next, accepted));

        var reopened = new Notebook(root, profile);
        var run = reopened.run(id).orElseThrow();
        assertEquals(2, run.step());
        var context = new Stage.Context(reopened, root, profile, run, 0, 70, "draft");
        var opening = new OpeningStage();
        assertEquals(target, opening.question(context, "How many edges?"));
        assertTrue(reopened.topicShelf().localExclusions().contains(target));

        String edited = prefix + "末项只计入两次。";
        reopened.store().saveEvidence(id, accepted.location(), OpeningGoal.text(edited).getBytes(UTF_8));
        assertThrows(IOException.class, () -> opening.question(context, "How many edges?"));
        var exclusions = reopened.topicShelf().localExclusions();
        assertFalse(exclusions.contains(target));
        assertFalse(exclusions.contains(edited));
    }

    @Test void aPrivateSuffixBeyondTheOldByteLimitStillBlocksDisclosure() throws IOException {
        var book = new Notebook(root, root.resolve("player"));
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "").id();
        String target = "比较所有有限路径。".repeat(500) + " owner@example.org";
        var run = finish(derive(book, id), goal(book, id, "current", target));
        book.saveRun(id, run);
        var failure = assertThrows(IOException.class,
                () -> OpeningGoal.read(book.store(), id, run.history().getLast()));
        assertEquals("本轮资料可能含私人信息、凭据或未匿名的盲核材料，请核对后重新授权。", failure.getMessage());
        assertFalse(book.topicShelf().localExclusions().contains(target));
    }

    @Test void aGoalFromAnotherSearchCannotReplaceTheAcceptedTargetOnTheSameRevision() throws IOException {
        var book = new Notebook(root, root.resolve("player"));
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "").id();
        var next = derive(book, id);
        var original = goal(book, id, "current", "Count vertices.");
        var earlier = goal(book, id, "previous", "Count leaves.");
        var passed = finish(next, original);
        assertEquals("Count vertices.", OpeningGoal.read(book.store(), id, passed.history().getLast()).orElseThrow());

        var mixed = finish(next, earlier);
        book.saveRun(id, mixed);
        var last = book.run(id).orElseThrow().history().getLast();
        assertEquals(ResearchRun.Action.PASS, last.action());
        assertTrue(OpeningGoal.read(book.store(), id, last).isEmpty());
        assertFalse(book.topicShelf().localExclusions().contains("Count leaves."));
    }

    private static Receipt goal(Notebook book, String id, String request, String target) throws IOException {
        String text = OpeningGoal.text(target);
        String path = OpeningGoal.path(id, request, text);
        book.store().saveEvidence(id, path, text.getBytes(UTF_8));
        return new Receipt(Check.DERIVATIVE, "draft", request, path);
    }

    private static ResearchRun finish(ResearchRun next, Receipt goal) {
        var receipts = new ArrayList<Receipt>();
        for (var check : StepReport.required(1)) receipts.add(new Receipt(check, "draft", "current", check.name()));
        receipts.add(goal);
        return next.finish(next.pending().id(), new StepReport("draft", "已完成",
                StepReport.Meaning.COMPLETE, "已完成", List.of(), receipts));
    }
}
