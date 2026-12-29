package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NotebookGroupLimitTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STATE = "research/workflow/state.json";

    @TempDir Path root;

    private Notebook open() throws IOException {
        return new Notebook(root, root.resolve("profile"));
    }

    private ResearchRun start(int rounds) throws IOException {
        var book = open();
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), null, rounds);
        return book.run(paper.id()).orElseThrow();
    }

    private ResearchRun reload(ResearchRun run) throws IOException {
        assertEquals(run, open().saveRun(run.id(), run));
        var restored = open().run(run.id()).orElseThrow();
        assertEquals(run, restored);
        assertEquals(List.of(run), open().readShelf((entry, kind, progress, origin) -> progress.orElseThrow()).readable());
        return restored;
    }

    private static ResearchRun retry(ResearchRun run) {
        var pending = run.dispatch("v", "rules");
        return pending.finish(pending.pending().id(), StepReport.unverified("v", "仍待检查"));
    }

    @Test void onlyOneGroupChangesAndAnOldDefaultExtensionCanStillBeReadAndExtended() throws Exception {
        var original = reload(retry(retry(start(2))));
        var custom = reload(original.extend(3));
        assertEquals(2, custom.limit());
        assertEquals(3, custom.groupLimit());
        assertEquals(3, custom.history().getLast().nextLimit());
        var refused = custom.dispatch("v", "rules");
        var again = refused.reject(refused.pending().id(), "未接收").recover().dispatch("v", "rules");
        var second = reload(retry(again.interrupted(again.pending().id(), "中断").recover()));
        assertEquals(2, second.used());
        assertEquals(Status.READY, second.status());
        var third = reload(retry(second));
        assertEquals(Status.LIMIT, third.status());
        var standard = reload(third.extend());
        assertEquals(3, standard.group());
        assertEquals(2, standard.groupLimit());
        assertNull(standard.history().getLast().nextLimit());
        var events = JSON.readTree(open().store().readEvidence(standard.id(), STATE).orElseThrow())
                .path("run").path("history");
        assertFalse(events.get(events.size() - 1).has("nextLimit"));
        var next = reload(retry(retry(standard)).extend(1).dispatch("v", "rules"));
        var following = reload(next.finish(next.pending().id(), StepReport.unverified("v", "待核")).skip());
        assertEquals(2, following.step());
        assertEquals(1, following.group());
        assertEquals(2, following.groupLimit());
        assertEquals(0, following.used());
    }

    @Test void oldCheckpointsDoNotNeedAnOverrideFieldButNumbersCannotBeCoerced() throws Exception {
        var old = reload(retry(start(1)).extend());
        byte[] snapshot = open().store().readEvidence(old.id(), STATE).orElseThrow();
        var tree = JSON.readTree(snapshot);
        for (var event : tree.path("run").path("history")) assertFalse(event.has("nextLimit"));
        ObjectNode grant = (ObjectNode) tree.at("/run/history/2");
        for (var invalid : List.of(JSON.readTree("0"), JSON.readTree("-1"), JSON.readTree("2147483648"),
                JSON.readTree("1.5"), JSON.readTree("\"4\""))) {
            grant.set("nextLimit", invalid);
            assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(old.id(), JSON.writeValueAsBytes(tree)));
        }
        grant.remove("nextLimit");
        ((ObjectNode) tree.at("/run/history/0")).put("nextLimit", 5);
        assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(old.id(), JSON.writeValueAsBytes(tree)));
        assertArrayEquals(snapshot, open().store().readEvidence(old.id(), STATE).orElseThrow());
        assertEquals(1000, reload(retry(old).extend(1000)).groupLimit());
    }

    private static ResearchRun forged(ResearchRun run, int group, Event grant) {
        var history = new ArrayList<>(run.history());
        history.add(grant);
        return new ResearchRun(run.id(), run.limit(), run.step(), group, 0, Status.READY,
                ResearchRun.Hold.NONE, null, run.gaps(), history);
    }

    @Test void extendingBeforeExhaustionReusingOrChangingAnExistingGrantNeverRewritesTheCheckpoint() throws Exception {
        var first = reload(retry(start(2)));
        var full = retry(first);
        var custom = full.extend(3);
        var grant = custom.history().getLast();
        var book = open();
        String id = first.id();
        assertThrows(IOException.class, () -> book.saveRun(id, forged(first, 2, grant)));
        assertThrows(IOException.class, () -> book.saveRun(id, forged(full.pause(), 2, grant)));
        assertThrows(IOException.class, () -> book.saveRun(id, forged(full, 3, grant)));
        assertThrows(IOException.class, () -> book.saveRun(id, forged(custom, 2, grant)));
        assertEquals(first, book.run(id).orElseThrow());
        var active = reload(custom);
        assertThrows(IOException.class, () -> book.saveRun(id, retry(full.extend(9))));
        assertEquals(active, open().run(id).orElseThrow());

        var state = JSON.readTree(book.store().readEvidence(id, STATE).orElseThrow());
        ((ObjectNode) state.at("/run/history/4")).put("step", 3);
        assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, JSON.writeValueAsBytes(state)));
    }

    private static ResearchRun prove(ResearchRun run, String revision) {
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var receipts = StepReport.required(4).stream()
                .map(c -> new StepReport.Receipt(c, revision, "local", c.name())).toList();
        var report = new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), receipts)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
        var pending = run.dispatch(revision, "rules").pause();
        return pending.finish(pending.pending().id(), report).resume();
    }

    @Test void reopeningAnOldSkippedAuditDoesNotReuseTheAbandonedLessonGrant() throws Exception {
        String id = start(1).id();
        var lessons = LegacySkip.skip(retry(ResearchRun.start(id, 6, 1)));
        var extended = reload(retry(lessons).extend(4));
        var audit = reload(extended.reaudit());
        assertEquals(6, audit.step());
        assertEquals(2, audit.group());
        assertEquals(1, audit.groupLimit());
        var restarted = reload(LegacySkip.skip(retry(audit)));
        assertEquals(7, restarted.step());
        assertEquals(1, restarted.group());
        assertEquals(1, restarted.groupLimit());
        assertEquals(2, reload(retry(restarted).extend(2)).groupLimit());
    }

    @Test void aDerivativeResetsTheGrantEvenWhenTheOldAndNewStepsHaveTheSameNumber() throws Exception {
        var pending = retry(start(1)).extend(6).dispatch("v", "rules");
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, "v", "local", "record");
        var report = new StepReport("v", "发现重复", StepReport.Meaning.COLLISION, "发现重复",
                List.of(), List.of(overlap));
        var derivative = reload(pending.finish(pending.pending().id(), report).derive());
        assertEquals(1, derivative.step());
        assertEquals(1, derivative.group());
        assertEquals(1, derivative.groupLimit());
        assertEquals(0, derivative.used());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void editingAtTheLimitReturnsToTheSpentProofGroupThenBackToTheNewEditingGrant(int editing) throws Exception {
        String id = start(1).id();
        var review = prove(ResearchRun.start(id, 4, 1), "v1");
        var pending = (editing == 5 ? review : retry(review).skip()).dispatch("v1", "rules");
        var edit = new StepReport("v2", "修订完成。", StepReport.Meaning.INCOMPLETE, "修订完成。",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var capped = reload(pending.finish(pending.pending().id(), "v2", edit));
        var proof = reload(capped.stop().resume().extend(5));
        assertEquals(4, proof.step());
        assertEquals(1, proof.groupLimit());
        assertEquals(Status.LIMIT, proof.status());
        var next = reload(proof.extend(2));
        assertEquals(2, next.groupLimit());
        var restored = reload(prove(next, "v2"));
        assertEquals(editing, restored.step());
        assertEquals(2, restored.group());
        assertEquals(5, restored.groupLimit());
        assertEquals(0, restored.used());
    }
}
