package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StudioDispatchReceiptTest {
    @TempDir Path home;
    private final UUID owner = UUID.randomUUID();
    private final Instant started = Instant.now();

    private StudioDispatchReceipt receipt(Path profile, Path shelf, String paper, Instant time) {
        return new StudioDispatchReceipt(profile, shelf,
                new StudioDeskResume.Entry(paper, owner, StudioExecution.Mode.CODEX, 70, time));
    }

    @Test void onlyTheSameDelegationAndOriginalReservationCanUseThePointer() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Paths", "Count paths through a vertex.");
        String id = notebook.start(card.id(), "stable", 1).id();
        var ready = notebook.run(id).orElseThrow();
        var pending = notebook.saveRun(id, ready.dispatch("private-revision", "private-rules"));
        var record = receipt(profile, notebook.collection(), id, started);
        var request = UUID.randomUUID();
        record.observe(notebook, request, true);
        assertTrue(record.first(pending).isEmpty());
        record.observe(notebook, request, false);
        assertEquals(request, record.first(pending).orElseThrow());
        assertEquals(request, record.first(pending.recover()).orElseThrow());
        assertTrue(record.first(pending.pause()).isEmpty());
        assertTrue(record.first(pending.stop()).isEmpty());
        assertTrue(record.first(pending.pause().resume()).isEmpty());
        assertTrue(record.first(pending.instruct("new", "Check the updated assumptions.")).isEmpty());
        assertTrue(record.first(ready.dispatch("changed", "private-rules")).isEmpty());
        assertTrue(record.first(ready.dispatch("private-revision", "changed")).isEmpty());
        assertTrue(receipt(profile, notebook.collection(), id, started.plusNanos(1)).first(pending).isEmpty());
        assertTrue(receipt(profile, Files.createDirectory(home.resolve("other")), id, started).first(pending).isEmpty());
        String scope = StudioDeskTimes.scope(profile, notebook.collection(), id, "desk-dispatch");
        var path = profile.resolve("desk-dispatch").resolve(scope);
        var text = Files.readString(path);
        for (String secret : List.of(owner.toString(), id, "private", card.question())) assertFalse(text.contains(secret));
        Files.writeString(path, text.replace(request.toString(), UUID.randomUUID().toString()));
        assertTrue(record.first(pending).isEmpty());
    }

    @Test void aRefusalMustMatchTheExactRequestOwnerPaperStepAndRole() throws IOException {
        var calls = ResearchRun.CallIds.random();
        var run = ResearchRun.start("paper", 5).dispatch("v1", "rules", calls);
        for (String wrong : List.of("owner", "paper", "step", "role", "request", "none")) {
            Path profile = Files.createDirectory(home.resolve(wrong));
            var record = receipt(profile, home, run.id(), started);
            var budget = new StudioBudget(profile);
            var first = budget.begin(wrong.equals("owner") ? UUID.randomUUID() : owner,
                    wrong.equals("paper") ? "other" : run.id(), wrong.equals("step") ? 6 : 5,
                    !wrong.equals("role"), "model", wrong.equals("request") ? UUID.randomUUID() : calls.independent());
            first.finish(Outcome.REJECTED);
            assertEquals(wrong.equals("none"), record.rejected(BudgetLog.load(profile), run, calls.independent()));
            budget.begin(owner, run.id(), 5, false, "model", calls.coordinator()).finish(Outcome.COMPLETED);
            assertFalse(record.rejected(BudgetLog.load(profile), run, calls.independent()));
        }
    }

    @Test void aReconnectCannotBeMistakenForTheOriginalRefusal() throws IOException {
        var run = ResearchRun.start("paper", 1).dispatch("v1", "rules");
        var record = receipt(home, home, run.id(), started);
        var request = UUID.randomUUID();
        var first = new StudioBudget(home).begin(owner, run.id(), 1, false, "model", request);
        first.finish(Outcome.UNKNOWN);
        var retry = UUID.randomUUID();
        first.reconnect(retry).finish(Outcome.REJECTED);
        var log = BudgetLog.load(home);
        assertFalse(record.rejected(log, run, request));
        assertFalse(record.rejected(log, run, retry));
    }
}
