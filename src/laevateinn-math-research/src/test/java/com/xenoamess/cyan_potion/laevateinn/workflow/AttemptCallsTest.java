package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.CallIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AttemptCallsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STATE = "research/workflow/state.json";
    private final ResearchInstructions instructions = new ResearchInstructions(new RuleLoader(Path.of("math_research_public")));

    private static ResearchInstructions.Paper material(ResearchRun run) {
        return new ResearchInstructions.Paper(run.id(), "v1", "Paths", "How many paths?",
                "核对本版", "Anonymous frozen manuscript");
    }

    private static ResearchRun ready(Notebook book, int step) throws IOException {
        var card = book.topics().add("Paths", "How many paths?");
        var id = book.start(card.id(), "stable", 1).id();
        var run = book.run(id).orElseThrow();
        while (run.step() < step) {
            run = run.dispatch("v1", "rules");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified("v1", "待核对")));
        }
        return book.saveRun(id, run);
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 6})
    void schedulerCommitsBothIdsBeforeCallingSenderAndReopensWithoutReplay(int step, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var start = ready(book, step);
        var original = instructions.prepare(start, material(start));
        var sent = new AtomicInteger();
        var planner = instructions.plannerWithCalls(AttemptCallsTest::material, (reserved, round) -> {
            sent.incrementAndGet();
            assertEquals(original, round);
            var calls = reserved.pending().calls();
            assertNotNull(calls);
            assertNotEquals(calls.independent(), calls.coordinator());
            var persisted = book.store().readCommittedEvidence(start.id(), STATE, 1 << 20).orElseThrow();
            assertEquals(reserved, JSON.treeToValue(JSON.readTree(persisted).path("run"), ResearchRun.class));
            for (var id : List.of(calls.independent(), calls.coordinator())) {
                assertEquals(4, id.version());
                assertFalse(reserved.toString().contains(id.toString()));
                for (var message : List.of(round.coordinator(), round.independent().orElseThrow())) {
                    assertFalse(message.input().contains(id.toString()));
                    assertFalse(message.instructions().contains(id.toString()));
                }
            }
            return Result.unknown();
        });
        ResearchRun parked;
        try (var scheduler = new ResearchScheduler(book, 1, planner)) {
            parked = scheduler.schedule(start.id()).toCompletableFuture().get(30, TimeUnit.SECONDS);
        }
        assertEquals(ResearchRun.Status.UNKNOWN, parked.status());
        assertNotNull(parked.pending().calls());
        var reopened = new Notebook(home, profile);
        try (var scheduler = new ResearchScheduler(reopened, 1, planner)) {
            assertEquals(parked, scheduler.schedule(start.id()).toCompletableFuture().get(30, TimeUnit.SECONDS));
        }
        assertEquals(1, sent.get());
    }

    @Test void legacyPendingSurvivesStrictNotebookDecodeWithoutInventingCalls(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var pending = ready(book, 5).dispatch("v1", "rules").pause().instruct("note", "请核对正文").resume();
        String id = pending.id();
        book.saveRun(id, pending);
        var bytes = book.store().readCommittedEvidence(id, STATE, 1 << 20).orElseThrow();
        var tree = JSON.readTree(bytes);
        assertTrue(tree.findValues("calls").isEmpty());
        assertTrue(Notebook.inspectCheckpoint(id, bytes).pending());
        var reopened = new Notebook(home, profile);
        assertEquals(pending, reopened.run(id).orElseThrow());
        var recovered = reopened.saveRun(id, pending.recover());
        assertEquals(ResearchRun.Status.UNKNOWN, recovered.status());
        assertNull(recovered.pending().calls());
        assertTrue(JSON.valueToTree(recovered).findValues("calls").isEmpty());
        ((ObjectNode) tree.path("run").path("pending")).remove("instructionCount");
        assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, JSON.writeValueAsBytes(tree)));
    }

    @Test void legacyPlannerAndOtherStepsKeepTheirOriginalReservations() throws Exception {
        var legacy = instructions.planner(AttemptCallsTest::material, (run, round) -> Result.unknown());
        var pilot = instructions.plannerWithCalls(AttemptCallsTest::material, (run, round) -> Result.unknown());
        for (int step : List.of(4, 5, 6, 7)) {
            var ready = ResearchRun.start("paper", step);
            var plan = legacy.prepare(ready);
            assertNull(plan.calls());
            var reserved = ready.dispatch(plan.revision(), plan.rulesVersion());
            assertNull(reserved.pending().calls());
            plan.worker().send(reserved, "");
            assertEquals(step == 5 || step == 6, pilot.prepare(ready).calls() != null);
        }
    }

    @Test void refusedSlotGetsFreshIdsAndCannotSendWithTheOldPlan() throws Exception {
        var planner = instructions.plannerWithCalls(AttemptCallsTest::material, (run, round) -> Result.unknown());
        var start = ResearchRun.start("paper", 5);
        var first = planner.prepare(start);
        var old = start.dispatch(first.revision(), first.rulesVersion(), first.calls());
        var retry = old.reject(old.pending().id(), "未受理").recover();
        var next = planner.prepare(retry);
        var swapped = new CallIds(next.calls().coordinator(), next.calls().independent());
        var wrong = retry.dispatch(next.revision(), next.rulesVersion(), swapped);
        assertThrows(IllegalStateException.class, () -> next.worker().send(wrong, ""));
        var reserved = retry.dispatch(next.revision(), next.rulesVersion(), next.calls());
        assertEquals(old.pending().number(), reserved.pending().number());
        assertThrows(IllegalStateException.class, () -> first.worker().send(reserved, ""));
        next.worker().send(reserved, "");
        assertThrows(IllegalStateException.class, () -> next.worker().send(reserved, ""));
        var reused = new CallIds(first.calls().coordinator(), next.calls().coordinator());
        assertThrows(IllegalArgumentException.class, () -> retry.dispatch("v1", "rules", reused));
        var recovered = reserved.pause().instruct("note", "核对正文").recover().resume();
        assertEquals(recovered, JSON.readValue(JSON.writeValueAsBytes(recovered), ResearchRun.class));
        assertEquals(next.calls(), recovered.pending().calls());
    }

    @Test void damagedOrMismatchedReservationsFailClosed() {
        var ids = CallIds.random();
        assertThrows(IllegalArgumentException.class, () -> new CallIds(null, ids.coordinator()));
        assertThrows(IllegalArgumentException.class, () -> new CallIds(ids.independent(), null));
        assertThrows(IllegalArgumentException.class, () -> new CallIds(ids.coordinator(), ids.coordinator()));
        assertThrows(IllegalArgumentException.class, () -> ResearchRun.start("paper", 4).dispatch("v", "r", ids));
        var pending = ResearchRun.start("paper", 6).dispatch("v", "r", ids);
        ObjectNode tree = JSON.valueToTree(pending);
        ((ObjectNode) tree.path("pending")).set("calls", JSON.valueToTree(CallIds.random()));
        assertThrows(IOException.class, () -> JSON.treeToValue(tree, ResearchRun.class));
    }
}
