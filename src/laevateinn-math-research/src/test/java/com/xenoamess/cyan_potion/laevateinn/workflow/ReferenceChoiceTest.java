package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class ReferenceChoiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REASON = "仍缺 R1 的公开原文。";
    private static final String CHOICE = ResearchRun.REFERENCE_CHOICE + REASON;

    private static ResearchRun blocked(ResearchRun run, String gap, int local) {
        var sent = run.dispatch("v1", "rules");
        var report = new StepReport("v1", "尚未核实。", StepReport.Meaning.BLOCKED, "尚未核实",
                List.of("仍需查证。", gap), List.of(), local);
        return sent.finish(sent.pending().id(), report);
    }

    private static void noDecision(ResearchRun run) {
        assertFalse(run.awaitingReferenceChoice());
        assertTrue(run.pendingReferenceRevision().isEmpty());
        assertEquals("", run.referenceChoiceReason());
        assertThrows(IllegalStateException.class, run::retryReferences);
        assertThrows(IllegalStateException.class, run::acceptUnverifiedReferences);
    }

    @Test void modelTextOtherStepsAndLegacySkipsConferNoDecision() throws Exception {
        var model = blocked(ResearchRun.start("paper", 6, 1), CHOICE, 0);
        noDecision(model);
        assertFalse(ResearchRun.referenceChoice(model.history().getLast()));
        assertThrows(IllegalStateException.class, model::skip);
        var historical = LegacySkip.skip(model);
        assertTrue(historical.skipped().contains(6));
        assertFalse(historical.acceptedUnverifiedReferences());
        assertFalse(JSON.writeValueAsString(historical).contains("referenceChoiceRevision"));
        assertFalse(ResearchRun.retriedReferences(model.extend().history().getLast()));
        var ordinary = blocked(ResearchRun.start("paper", 6), "转述：" + CHOICE, 1);
        noDecision(ordinary);
        assertFalse(ResearchRun.retriedReferences(ordinary.recover().history().getLast()));
        noDecision(blocked(ResearchRun.start("paper", 4), CHOICE, 1));
        noDecision(blocked(ResearchRun.start("paper", 7), CHOICE, 1));
    }

    @ParameterizedTest @ValueSource(ints = {ResearchRun.UNLIMITED, 1, 2})
    void blockingReportNeedsAnExplicitChoiceEvenAfterRestartAndHold(int limit) throws Exception {
        var run = blocked(ResearchRun.start("paper", 6, limit), CHOICE, 1);
        assertTrue(ResearchRun.referenceChoice(run.history().getLast()));
        assertEquals(limit == 1 ? Status.LIMIT : Status.BLOCKED, run.status());
        assertFalse(run.canContinueVerification());
        assertThrows(IllegalStateException.class, run::skip);
        assertThrows(IllegalStateException.class, run::extend);
        assertThrows(IllegalStateException.class, () -> run.extend(3));
        var paused = run.pause().stop().instruct("note", "先核查期刊页。");
        noDecision(paused);
        assertSame(paused, paused.recover());
        var restored = JSON.readValue(JSON.writeValueAsBytes(paused), ResearchRun.class).resume();
        assertSame(restored, restored.recover());
        assertTrue(restored.awaitingReferenceChoice());
        assertEquals(REASON, restored.referenceChoiceReason());
        assertEquals(Optional.of("v1"), restored.pendingReferenceRevision());
        assertThrows(IllegalStateException.class, () -> restored.dispatch("v1", "rules"));
        var accepted = restored.acceptUnverifiedReferences();
        noDecision(accepted);
        assertTrue(accepted.acceptedUnverifiedReferences());
        assertEquals(Optional.of("v1"), accepted.acceptedReferenceRevision());
        assertEquals(Set.of(6), accepted.skipped());
        assertEquals(7, accepted.step());
        assertEquals(Status.READY, accepted.status());
        assertEquals(1, accepted.total());
        var skip = accepted.history().getLast();
        assertEquals(Action.SKIP, skip.action());
        assertEquals(restored.gaps(), skip.gaps());
        assertNull(skip.report());
        assertNull(skip.attempt());
        assertFalse(accepted.history().stream().anyMatch(event -> event.action() == Action.PASS));
        assertFalse(accepted.reaudit().acceptedUnverifiedReferences());
    }

    private static ResearchRun checkpoint(Path home, ResearchRun next) throws IOException {
        var profile = home.resolve("player");
        assertEquals(next, new Notebook(home, profile).saveRun(next.id(), next));
        var actual = new Notebook(home, profile).run(next.id()).orElseThrow();
        assertEquals(next, actual);
        return actual;
    }

    @ParameterizedTest @ValueSource(ints = {ResearchRun.UNLIMITED, 1, 3})
    void oneRetryWithAnInstructionAndThenAnExplicitSkipReplayFromDisk(int limit, @TempDir Path home)
            throws Exception {
        var book = new Notebook(home, home.resolve("player"));
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), null, limit);
        var waiting = checkpoint(home, blocked(ResearchRun.start(paper.id(), 6, limit), CHOICE, 1));
        var ready = checkpoint(home, waiting.retryReferences().instruct("answer", "改查原始版本。"));
        noDecision(ready);
        var retry = ready.history().get(waiting.history().size());
        assertTrue(ResearchRun.retriedReferences(retry));
        assertEquals(limit == 1 ? Action.EXTEND : Action.RECOVER, retry.action());
        assertEquals(6, ready.step());
        assertEquals(limit == 1 ? 2 : 1, ready.group());
        assertEquals(limit == 1 ? 0 : 1, ready.used());
        assertEquals(1, ready.total());
        assertEquals("改查原始版本。", ready.instructions().getFirst().text());
        var again = checkpoint(home, blocked(ready, CHOICE, 1));
        assertTrue(again.awaitingReferenceChoice());
        assertSame(again, again.recover());
        var accepted = checkpoint(home, again.acceptUnverifiedReferences());
        assertTrue(accepted.acceptedUnverifiedReferences());
        assertTrue(book.auditApplies(accepted, "v1"));
        assertFalse(book.auditApplies(accepted, "v2"));
        assertEquals(2, accepted.total());
        var lessons = checkpoint(home, accepted.dispatch("v1", "rules"));
        assertTrue(lessons.acceptedUnverifiedReferences());
        var rejected = checkpoint(home, lessons.reject(lessons.pending().id(), "本轮未接收"));
        var reopened = checkpoint(home, rejected.reaudit());
        assertEquals(6, reopened.step());
        assertFalse(reopened.acceptedUnverifiedReferences());
        assertFalse(reopened.skipped().contains(6));
    }

    @Test void aRestoredChoiceCannotChangeItsEditionOrComeFromAModelGap() {
        var waiting = blocked(ResearchRun.start("paper", 6), CHOICE, 1);
        ObjectNode released = JSON.valueToTree(waiting);
        released.put("phase", "READY");
        assertThrows(IOException.class, () -> JSON.treeToValue(released, ResearchRun.class));
        for (var decision : List.of(waiting.retryReferences(), waiting.acceptUnverifiedReferences())) {
            ObjectNode other = JSON.valueToTree(decision);
            ((ObjectNode) other.at("/history/2")).put("referenceChoiceRevision", "v2");
            assertThrows(IOException.class, () -> JSON.treeToValue(other, ResearchRun.class));
            ObjectNode forged = JSON.valueToTree(decision);
            ((ObjectNode) forged.at("/history/1/report")).put("localGapCount", 0);
            assertThrows(IOException.class, () -> JSON.treeToValue(forged, ResearchRun.class));
            ObjectNode dropped = JSON.valueToTree(decision);
            ((ObjectNode) dropped.at("/history/2")).remove("referenceChoiceRevision");
            assertThrows(IOException.class, () -> JSON.treeToValue(dropped, ResearchRun.class));
        }
    }
}
