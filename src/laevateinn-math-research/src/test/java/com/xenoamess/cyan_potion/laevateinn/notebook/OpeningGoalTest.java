package com.xenoamess.cyan_potion.laevateinn.notebook;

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

    @Test void aGoalFromAnotherSearchCannotReplaceTheAcceptedTargetOnTheSameRevision() throws IOException {
        var book = new Notebook(root, root.resolve("player"));
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "").id();
        var pending = book.run(id).orElseThrow().dispatch("draft", "rules");
        var overlap = new Receipt(Check.OVERLAP, "draft", "first", "prior");
        var collision = pending.finish(pending.pending().id(), new StepReport("draft", "已覆盖",
                StepReport.Meaning.COLLISION, "已覆盖", List.of(), List.of(overlap)));
        var next = collision.derive().dispatch("draft", "rules");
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
