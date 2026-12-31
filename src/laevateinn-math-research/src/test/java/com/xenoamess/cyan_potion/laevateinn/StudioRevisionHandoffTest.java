package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class StudioRevisionHandoffTest {
    private static final String WRITER = "editing-model", PROVER = "proof-model";

    private static final class Local implements ResearchProvider {
        final List<String> models = new ArrayList<>();
        @Override public String id() { return "local"; }
        @Override public String label() { return "Offline fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException {
                    control.check();
                    models.add(request.model());
                    var sources = request.search() ? List.of("https://example.test/fixture") : List.<String>of();
                    return new Result("reply", sources, 2, 1);
                }
                @Override public void close() { }
            };
        }
    }

    private static void setProofModel(ResearchSession room, String choice) {
        room.editor = (title, text, accept) ->
                accept.accept(text.replaceFirst("4 本机形式化=[^\\n]+", "4 本机形式化=" + choice));
        room.models.request(room, false);
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void revisionUsesTheNextRoundProofModelOnTheApprovedAccount(int editingStep, @TempDir Path home)
            throws Exception {
        Path profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            var a = advisor.addAccount("Original");
            var b = advisor.addAccount("Replacement");
            advisor.login(a);
            advisor.login(b);
            assertTrue(advisor.followPriority());
            var book = room.notebook;
            var card = book.topics().add("Trees", "Count the edges.");
            String id = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
            var confirm = new AtomicReference<ResearchSession.Edit>();
            room.consent.request(advisor::profiles, (title, text, edit) -> confirm.set(edit),
                    error -> fail(error), id, "Study", "Start", approved -> {});
            confirm.get().accept("Start");
            assertEquals(a, room.consent.binding(id));
            var initial = ResearchRun.start(id, editingStep, 10).dispatch("v1", "rules");
            var stopped = initial.interrupted(initial.pending().id(), "Interrupted");
            assertEquals(ResearchRun.Action.INTERRUPT, StudioHandoff.researchStop(stopped));
            SyntheticAccounts.open(profile).markUsageLimited(a);
            assertTrue(advisor.refreshUsagePause());
            assertTrue(advisor.followPriority());
            var target = StudioConsent.previewAccount(advisor.profiles());
            assertEquals(b, target.id());
            advisor.seedModels(target, List.of(new Model(WRITER, "Editing", List.of("high")),
                    new Model(PROVER, "Proof", List.of("high"))));
            advisor.select(WRITER, "high");
            setProofModel(room, "2 high");
            assertEquals(PROVER, room.models.resolve(room, id, 4).slug());
            if (editingStep == 6) {
                var audit = room.models.snapshot(room, id, editingStep);
                assertThrows(IllegalArgumentException.class, () -> audit.choice(5));
            }
            var lessons = room.models.snapshot(room, id, 7);
            assertThrows(IllegalArgumentException.class, () -> lessons.choice(4));
            StageHistory.append(profile, id, 4, a.toString(), "DIRECT", "prior", "v1", "owner-A", "prior");
            StageHistory.append(profile, id, 4, b.toString(), "DIRECT", "other", "v1", "owner-B", "prior");
            var local = new Local();
            try (var channel = new StudioChannel(room, id, profile, 70, editingStep,
                    new ResearchRoutes(List.of(local)))) {
                assertEquals(StudioExecution.Mode.DIRECT, channel.mode());
                String preview = channel.description();
                assertTrue(channel.previewBudget().paperLine().contains("第 4 步"));
                var grant = new CompletableFuture<Void>();
                room.consent.handoff(id, a, target, advisor::profiles,
                        () -> room.models.track(id, editingStep, grant));
                assertEquals(b, room.consent.binding(id));
                var resumed = stopped.recover().dispatch("v1", "rules");
                var message = new Message("Check the draft", "Trees");
                channel.beginRound();
                channel.sendObserved(UUID.randomUUID(), message, editingStep == 6, false, editingStep);
                var edited = new StepReport("v2", "修订稿已保存。", StepReport.Meaning.INCOMPLETE, "修订稿已保存。",
                        List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
                var proof = resumed.finish(resumed.pending().id(), "v2", edited);
                assertEquals(ResearchRun.Status.READY, proof.status());
                assertEquals(4, proof.step());
                String prior = channel.previousAttempts(proof.step());
                assertTrue(prior.contains("owner-B"));
                assertFalse(prior.contains("owner-A"));
                assertTrue(preview.contains(PROVER));
                assertTrue(preview.contains("第 4 步"));
                setProofModel(room, "继承");
                assertEquals(WRITER, room.models.resolve(room, id, 4).slug());
                assertEquals(PROVER + "\0high", channel.reviewModel(4));
                channel.beginRound();
                channel.sendObserved(UUID.randomUUID(), message, false, false, proof.step());
                assertEquals(List.of(WRITER, WRITER), local.models);
                var rows = BudgetLog.load(profile).receipts();
                assertEquals(List.of(editingStep, 4), rows.stream().map(r -> r.request().step()).toList());
                assertTrue(rows.stream().allMatch(r -> r.request().paper().equals(id)
                        && r.request().owner().registration().equals(b)));
                grant.complete(null);
                setProofModel(room, "2 high");
                assertTrue(channel.valid());
                channel.beginRound();
                assertEquals(PROVER + "\0high", channel.reviewModel(4));
                assertTrue(lessons.valid(room));
            }
        }
    }
}
