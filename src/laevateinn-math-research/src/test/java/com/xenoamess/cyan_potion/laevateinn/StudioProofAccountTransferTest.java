package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioProofAccountTransferTest {
    private static final ProofScratch.Draft DRAFT = new ProofScratch.Draft(
            "theorem unfinished (n : Nat) : n = n := by sorry\n",
            "theorem unfinished (n : Nat) : n = n := by\n  rfl\n",
            "[{\"target\":\"unfinished\",\"line\":1}]\n");
    private static final String UPDATED = DRAFT.solution() + "-- Continued locally\n";
    private static final ProofScratch.Draft LOCAL_INVENTORY = new ProofScratch.Draft("", "", "[\n");
    @TempDir Path home;
    private ResearchSession room;
    private Path profile;
    private UUID original, next;
    private String id, revision;
    private ProofScratch source, destination;
    private ResearchRun stopped;

    @BeforeEach void setUp() throws Exception {
        profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        original = advisor.addAccount("Original");
        next = advisor.addAccount("Replacement");
        advisor.login(original);
        advisor.login(next);
        assertTrue(advisor.followPriority());
        var book = room.notebook;
        var topic = book.topics().add("Identity", "Check the identity.");
        id = book.startReviewed(topic, "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Identity", "Each natural number equals itself.");
        revision = Stage.revisionOf(book, id);
        approve("First grant", 1);
        assertEquals(original, room.consent.binding(id));
        var pending = ResearchRun.start(id, 4, 10).dispatch(revision, "rules");
        stopped = book.saveRun(id, pending.interrupted(pending.pending().id(), "Interrupted"));
        source = new ProofScratch(profile, id, revision, original.toString(), "DIRECT");
        destination = new ProofScratch(profile, id, revision, next.toString(), "DIRECT");
        source.save(DRAFT);
        StageHistory.append(profile, id, 4, original.toString(), "DIRECT", "old", revision,
                "original-answer", "original-diagnostics");
        SyntheticAccounts.open(profile).markUsageLimited(original);
        assertTrue(advisor.refreshUsagePause());
        assertTrue(advisor.followPriority());
        var selected = StudioConsent.previewAccount(advisor.profiles());
        assertEquals(next, selected.id());
        advisor.seedModels(selected, List.of(new Model("local", "Fixture", List.of("high"))));
        advisor.select("local", "high");
        room.openQueued(id);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void approve(String text, int count) throws IOException {
        record Dialog(String text, ResearchSession.Edit edit) { }
        var dialogs = new ArrayList<Dialog>();
        room.consent.request(room.advisor::profiles,
                (title, body, accept) -> dialogs.add(new Dialog(body, accept)),
                error -> fail(error), id, "Study", text, approved -> assertEquals(text, approved));
        for (int i = 0; i < count; i++) dialogs.get(i).edit().accept(dialogs.get(i).text());
        assertEquals(count, dialogs.size());
    }

    private record Local(boolean editTransferredDraft, ProofScratch otherWindow) implements ResearchProvider {
        @Override public String id() { return "local"; }
        @Override public String label() { return "Offline fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    assertNotNull(request.tools());
                    if (editTransferredDraft) {
                        control.posts().beforeTool(1, 1);
                        assertEquals(DRAFT.challenge(), read("lean/Challenge.lean"));
                        assertEquals(DRAFT.solution(), read("lean/Solution.lean"));
                        assertEquals(DRAFT.claims(), read("lean/claims.json"));
                        var edit = JsonNodeFactory.instance.objectNode().put("path", "lean/Solution.lean")
                                .put("content", UPDATED);
                        assertEquals("saved", request.tools().call("edit", "write_file", edit));
                        if (otherWindow != null) otherWindow.save(LOCAL_INVENTORY);
                        assertNotEquals(request.id(), control.posts().next());
                        control.check();
                    }
                    return new Result("draft", List.of(), 1, 1);
                }
                private String read(String path) throws IOException, InterruptedException {
                    return request.tools().call(UUID.randomUUID().toString(), "read_file",
                            JsonNodeFactory.instance.objectNode().put("path", path));
                }
                @Override public void close() { }
            };
        }
    }

    private StudioChannel channel(boolean editTransferredDraft) throws IOException {
        return channel(editTransferredDraft, null);
    }

    private StudioChannel channel(boolean editTransferredDraft, ProofScratch otherWindow) throws IOException {
        var routes = new ResearchRoutes(List.of(new Local(editTransferredDraft, otherWindow)));
        return new StudioChannel(room, id, profile, 70, 4, routes);
    }

    private void handoff(StudioChannel channel, String preview) throws IOException {
        var target = StudioConsent.previewAccount(room.advisor.profiles());
        room.consent.handoff(id, original, target, room.advisor::profiles, () -> {
            assertEquals(preview, room.authorizationText(stopped, 70, channel));
            room.checkpoint(stopped.recover());
        });
        assertEquals(next, room.consent.binding(id));
    }

    private ProofSources files(StudioChannel channel) throws Exception {
        return channel.coordinate(UUID.randomUUID(), new Message("Check the proof.", "Identity"),
                false, 4, revision, true).sources();
    }

    @Test void ordinaryAccountChangeDoesNotApproveOrImportThePreviousRegistrationsWorkspace() throws Exception {
        room.checkpoint(stopped.recover());
        try (var channel = channel(false)) {
            String text = room.authorizationText(room.run, 70, channel);
            assertFalse(text.contains("unfinished"));
            assertFalse(text.contains("original-answer"));
            assertFalse(text.contains("original-diagnostics"));
            approve(text, 2);
            assertEquals(next, room.consent.binding(id));
            assertTrue(channel.previousAttempts(4).isEmpty());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            assertEquals(new ProofSources("", "", ""), files(channel));
            assertEquals(DRAFT, source.load().orElseThrow());
            assertTrue(destination.load().isEmpty());
        }
    }

    @Test void explicitTransferPreviewsAllThreeFilesAndOnlyTheNewOwnerSavesEdits() throws Exception {
        try (var channel = channel(true)) {
            assertTrue(channel.offerProofTransfer(original, revision));
            String without = room.authorizationText(stopped, 70, channel);
            assertFalse(without.contains("unfinished"));
            channel.includeProofTransfer(true);
            String preview = room.authorizationText(stopped, 70, channel);
            for (String field : List.of("原账号", "lean/Challenge.lean", "lean/Solution.lean", "lean/claims.json",
                    DRAFT.challenge(), DRAFT.solution(), DRAFT.claims())) assertTrue(preview.contains(field));
            assertFalse(preview.contains("original-answer"));
            assertFalse(preview.contains("original-diagnostics"));
            channel.includeProofTransfer(false);
            assertEquals(without, room.authorizationText(stopped, 70, channel));
            channel.includeProofTransfer(true);
            assertEquals(preview, room.authorizationText(stopped, 70, channel));
            assertEquals(original, room.consent.binding(id));
            assertTrue(destination.load().isEmpty());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());

            handoff(channel, preview);
            assertTrue(channel.previousAttempts(4).isEmpty());
            assertEquals(new ProofSources(DRAFT.challenge(), UPDATED, DRAFT.claims()), files(channel));
            assertEquals(new ProofScratch.Draft(DRAFT.challenge(), UPDATED, DRAFT.claims()),
                    destination.load().orElseThrow());
            assertEquals(DRAFT, source.load().orElseThrow());
            assertTrue(room.notebook.store().readEvidence(id, "lean/Solution.lean").isEmpty());
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(2, receipts.size());
            assertTrue(receipts.stream().allMatch(r -> r.request().owner().registration().equals(next)));
        }
    }

    @Test void evenAnUnfinishedInventoryAlreadyOwnedByTheDestinationPreventsTransfer() throws Exception {
        destination.save(LOCAL_INVENTORY);
        try (var channel = channel(false)) {
            assertFalse(channel.offerProofTransfer(original, revision));
            assertThrows(IOException.class, () -> channel.includeProofTransfer(true));
            assertFalse(room.authorizationText(stopped, 70, channel).contains("unfinished"));
            assertEquals(LOCAL_INVENTORY, destination.load().orElseThrow());
            assertEquals(DRAFT, source.load().orElseThrow());
        }
    }

    @Test void anotherWindowSavingTheDestinationDuringToolUseWinsWithoutReplayingThePost() throws Exception {
        var otherWindow = new ProofScratch(profile, id, revision, next.toString(), "DIRECT");
        try (var channel = channel(true, otherWindow)) {
            assertTrue(channel.offerProofTransfer(original, revision));
            channel.includeProofTransfer(true);
            handoff(channel, room.authorizationText(stopped, 70, channel));
            var conflict = assertThrows(ResearchPilot.Unavailable.class, () -> files(channel));
            assertEquals(ResearchPilot.Delivery.ACCEPTED, conflict.delivery());
            assertEquals(ResearchPilot.Unavailable.Issue.WORKSPACE, conflict.issue());
            assertEquals(LOCAL_INVENTORY, destination.load().orElseThrow());
            assertEquals(DRAFT, source.load().orElseThrow());
            assertEquals(2, BudgetLog.load(profile).receipts().size());
        }
    }

    @Test void aChangedSourceAfterConfirmationStopsBeforeTheFirstPost() throws Exception {
        try (var channel = channel(false)) {
            assertTrue(channel.offerProofTransfer(original, revision));
            channel.includeProofTransfer(true);
            handoff(channel, room.authorizationText(stopped, 70, channel));
            source.save(LOCAL_INVENTORY);
            var failure = assertThrows(ResearchPilot.Unavailable.class, () -> files(channel));
            assertEquals(ResearchPilot.Delivery.REJECTED, failure.delivery());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            assertTrue(destination.load().isEmpty());
            assertEquals(LOCAL_INVENTORY, source.load().orElseThrow());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void changingEitherDraftAfterPreviewRequiresFreshApproval(boolean changeSource) throws Exception {
        try (var channel = channel(false)) {
            assertTrue(channel.offerProofTransfer(original, revision));
            channel.includeProofTransfer(true);
            assertTrue(room.authorizationText(stopped, 70, channel).contains(DRAFT.claims()));
            var changed = new ProofScratch.Draft(DRAFT.challenge(), DRAFT.solution(), "[\n");
            (changeSource ? source : destination).save(changed);
            assertThrows(IOException.class, () -> room.authorizationText(stopped, 70, channel));
            assertEquals(original, room.consent.binding(id));
            assertEquals(changeSource ? changed : DRAFT, source.load().orElseThrow());
            if (changeSource) assertTrue(destination.load().isEmpty());
            else assertEquals(changed, destination.load().orElseThrow());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }
}
