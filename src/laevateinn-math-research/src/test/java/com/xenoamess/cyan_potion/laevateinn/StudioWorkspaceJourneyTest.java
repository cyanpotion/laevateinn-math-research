package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Real coordinator workspaces and budget. A local adapter performs file calls only, without Lean or HTTP. */
@Timeout(45)
class StudioWorkspaceJourneyTest {
    private static final String MODEL = "fixture-math";
    private static final Message PAPER = new Message("Check the proof.", "A singleton tree has no edges.");
    private static final Message BLIND = new Message("Review independently.", "Count the edges of a tree.");
    private static final List<String> LINKS = List.of("https://example.test/trees");
    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String SOLUTION = "lean/Solution.lean";
    private static final String STATEMENT = "theorem demo (n : ℕ) : n = n := by sorry\r\n";
    private static final String PROOF = "theorem demo (n : ℕ) : n = n := by rfl\n";
    @TempDir Path home;
    private Path profile;
    private ResearchSession room;
    private UUID owner;
    private String id;
    private String revision;

    @BeforeEach void open() throws Exception {
        profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成注册甲");
        advisor.login(owner);
        activate(owner);
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        id = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", PAPER.input());
        revision = Stage.revisionOf(book, id);
    }

    private void activate(UUID registration) throws IOException {
        var advisor = room.advisor;
        advisor.moveAccount(registration, 0);
        assertTrue(advisor.followPriority());
        var selected = advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow();
        assertEquals(registration, selected.id());
        advisor.seedModels(selected, List.of(new Model(MODEL, "Fixture", List.of("high"))));
        advisor.select(MODEL, "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @FunctionalInterface private interface ToolBatch {
        void run(ResearchTools tools) throws IOException, InterruptedException;
    }

    private record Local(ToolBatch batch, AtomicReference<String> instructions) implements ResearchProvider {
        Local(ToolBatch batch) { this(batch, null); }
        @Override public String id() { return "local"; }
        @Override public String label() { return "Workspace fixture"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }

        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    if (request.independent()) {
                        assertTrue(request.search());
                        assertEquals(new Message(ResearchPrompt.prefer(BLIND.instructions(), false), BLIND.input()), request.message());
                        assertNull(request.tools());
                        assertNotNull(control.posts());
                        assertThrows(IOException.class, () -> control.posts().beforeTool(1, 1));
                        return new Result("reviewed", LINKS, 13, 4);
                    }
                    assertNotNull(request.tools());
                    assertNotNull(control.posts());
                    control.posts().beforeTool(15, 5);
                    if (instructions != null) instructions.set(request.message().instructions());
                    batch.run(request.tools());
                    assertNotEquals(request.id(), control.posts().next());
                    control.check();
                    return new Result("checked", request.search() ? LINKS : List.of(), 21, 7);
                }
                @Override public void close() { }
            };
        }
    }

    private StudioChannel channel(ToolBatch batch) throws IOException {
        return new StudioChannel(room, id, profile, 70, 4, new ResearchRoutes(List.of(new Local(batch))));
    }

    private Response proof(ToolBatch batch) throws IOException, InterruptedException {
        try (var channel = channel(batch)) {
            return channel.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true);
        }
    }

    private static String read(ResearchTools tools, String path) throws IOException, InterruptedException {
        return tools.call(UUID.randomUUID().toString(), "read_file",
                JsonNodeFactory.instance.objectNode().put("path", path));
    }

    private static String write(ResearchTools tools, String path, String contents)
            throws IOException, InterruptedException {
        return tools.call(UUID.randomUUID().toString(), "write_file",
                JsonNodeFactory.instance.objectNode().put("path", path).put("content", contents));
    }

    @Test void inventoryCanStartBeforeTheProofAndBeResumedByTheNextDelegation() throws Exception {
        String path = "lean/claims.json";
        var initial = proof(tools -> assertEquals("saved", write(tools, path, "[\n")));
        assertEquals(new ProofSources("", "", "[\n"), initial.sources());
        var completed = proof(tools -> {
            assertEquals("[\n", read(tools, path));
            assertEquals("saved", write(tools, CHALLENGE, STATEMENT));
            assertEquals("saved", write(tools, SOLUTION, PROOF));
            assertEquals("saved", write(tools, path, "[{}]"));
        });
        assertEquals(new ProofSources(STATEMENT, PROOF, "[{}]"), completed.sources());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptionResumesAtTheWorkingFilesEvenWithoutAnUpToDateScratchCopy(boolean saved) throws Exception {
        var store = new ProofScratch(profile, id, revision, owner.toString(), "DIRECT");
        var older = new ProofScratch.Draft(STATEMENT, PROOF, "[]");
        if (saved) store.save(older);
        String solution = PROOF + "theorem next_case : True := by trivial\n";
        String claims = "[{\"target\":\"demo\"}]";
        var oldTools = new AtomicReference<ResearchTools>();
        assertThrows(InterruptedException.class, () -> proof(tools -> {
            oldTools.set(tools);
            assertEquals("saved", write(tools, SOLUTION, solution));
            assertEquals("saved", write(tools, "lean/claims.json", claims));
            throw new InterruptedException();
        }));
        assertThrows(IOException.class, () -> read(oldTools.get(), SOLUTION));
        assertEquals(saved ? older : null, store.load().orElse(null));
        assertEquals(1, BudgetLog.load(profile).receipts().size());

        var instructions = new AtomicReference<String>();
        var local = new Local(tools -> {
            assertEquals(solution, read(tools, SOLUTION));
            assertEquals(claims, read(tools, "lean/claims.json"));
        }, instructions);
        try (var next = new StudioChannel(room, id, profile, 70, 4, new ResearchRoutes(List.of(local)))) {
            var result = next.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true);
            assertEquals(new ProofSources(saved ? STATEMENT : "", solution, claims), result.sources());
        }
        String help = instructions.get();
        assertTrue(help.contains("lean/Solution.lean 匹配 2 行"));
        assertTrue(help.contains("数组有 1 项"));
        assertFalse(help.contains("数组有 0 项") || help.contains("next_case"));
        assertEquals(solution, store.load().orElseThrow().solution());
        assertEquals(3, BudgetLog.load(profile).receipts().size());
        assertTrue(room.notebook.store().readEvidence(id, SOLUTION).isEmpty());
    }

    @Test void newDelegationsRestoreTheModulesAndInvalidateTheFinishedGrant() throws Exception {
        var retained = new AtomicReference<ResearchTools>();
        try (var channel = channel(tools -> {
            retained.set(tools);
            assertEquals(PAPER.input(), read(tools, "request.txt"));
            assertTrue(write(tools, "lean/../request.txt", "replacement").contains("无法访问"));
            assertEquals(PAPER.input(), read(tools, "request.txt"));
            assertEquals("saved", write(tools, "notes.txt", "working notes"));
            assertEquals("saved", write(tools, CHALLENGE, STATEMENT));
        })) {
            assertTrue(channel.workspaces());
            var first = channel.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true);
            assertEquals(new ProofSources(STATEMENT, ""), first.sources());
            assertTrue(channel.valid());
            assertThrows(IOException.class, () -> read(retained.get(), CHALLENGE));
        }
        var second = proof(tools -> {
            assertEquals(STATEMENT, read(tools, CHALLENGE));
            assertEquals("working notes", read(tools, "notes.txt"));
            assertEquals("saved", write(tools, SOLUTION, PROOF));
        });
        assertEquals(new ProofSources(STATEMENT, PROOF), second.sources());
        assertEquals(second.sources(), proof(tools -> {
            assertEquals(STATEMENT, read(tools, CHALLENGE));
            assertEquals(PROOF, read(tools, SOLUTION));
        }).sources());
    }

    @Test void revisionDuringOneDelegationAndNewApprovalsKeepTheSameProofLineage() throws Exception {
        var book = room.notebook;
        var previous = new ProofScratch(profile, id, revision, owner.toString(), "DIRECT");
        var source = new ProofScratch.Draft(STATEMENT, PROOF, "[{}]");
        previous.save(source);
        var opinion = UUID.randomUUID();
        StageHistory.append(profile, id, 4, owner.toString(), "DIRECT", opinion.toString(),
                revision, "opinion", "notes");
        var run = ResearchRun.start(id, 4, book.run(id).orElseThrow().limit()).dispatch(revision, "rules");
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        var report = new StepReport(revision, "done", StepReport.Meaning.COMPLETE, "done", List.of(), checks)
                .withOpinion(4, opinion, "a".repeat(64));
        var review = run.finish(run.pending().id(), report).dispatch(revision, "rules");
        var nextProof = PROOF + "-- version two";
        var routes = new ResearchRoutes(List.of(new Local(tools -> {
            assertEquals(PROOF, read(tools, SOLUTION));
            assertEquals("saved", write(tools, SOLUTION, nextProof));
        })));
        try (var channel = new StudioChannel(room, id, profile, 70, 5, routes)) {
            assertTrue(channel.description().contains("上一版的证明草稿"));
            book.saveDraft(id, 1, "Trees", PAPER.input() + "\nA line changed during review.");
            revision = Stage.revisionOf(book, id);
            var change = new StepReport(revision, "edit", StepReport.Meaning.INCOMPLETE, "edit",
                    List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
            var ready = review.finish(review.pending().id(), revision, change);
            book.saveRun(id, ready.dispatch(revision, "rules"));
            var revised = channel.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true);
            assertEquals(nextProof, revised.sources().solution());
            assertEquals(source, previous.load().orElseThrow());
        }
        try (var renewed = channel(tools -> {
            assertEquals(nextProof, read(tools, SOLUTION));
            assertEquals(PROOF, read(tools, "previous/" + SOLUTION));
        })) {
            assertTrue(renewed.previewPriorProof(home, revision).contains("previous/" + SOLUTION));
            var revised = renewed.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true);
            assertEquals(nextProof, revised.sources().solution());
            previous.save(new ProofScratch.Draft(STATEMENT, PROOF + "-- changed"));
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class,
                    () -> renewed.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true)).delivery());
        }
        assertEquals(4, book.run(id).orElseThrow().step());
        assertTrue(book.store().readEvidence(id, SOLUTION).isEmpty());
    }

    @Test void revisedPaperUsesAnEditableCopyOnlyWhenNoCurrentDraftExists() throws Exception {
        var prior = new ProofScratch.Draft(STATEMENT, PROOF, "[{}]");
        var preview = StudioProofRevision.preview(prior, false);
        assertTrue(preview.contains("lean/Solution.lean\n" + PROOF));
        assertTrue(preview.contains("重新核验和独立复核"));
        assertFalse(preview.contains("previous/"));
        try (var work = PaperWorkspace.open(home, PAPER.input(), "", () -> true)) {
            var help = StudioProofRevision.restore(work, prior, null);
            assertTrue(help.contains("旧版结论和行号可能已变化"));
            assertEquals(prior, work.draft());
            assertEquals("saved", write(work.tools(), SOLUTION, PROOF + "-- revised"));
            assertEquals(PROOF + "-- revised", work.draft().solution());
            assertEquals(PROOF, prior.solution());
        }
        var current = new ProofScratch.Draft("", "-- working copy");
        assertTrue(StudioProofRevision.preview(prior, true).contains("previous/lean/claims.json\n[{}]"));
        try (var work = PaperWorkspace.open(home, PAPER.input(), "", () -> true)) {
            work.restore(current);
            assertTrue(StudioProofRevision.restore(work, prior, current).contains("previous/lean/"));
            assertEquals(PROOF, read(work.tools(), "previous/" + SOLUTION));
            assertEquals("-- working copy", read(work.tools(), SOLUTION));
            assertEquals(current, work.draft());
        }
    }

    @Test void staleEditionAndWrongStepStopBeforeDispatchButTheNewEditionKeepsWorkingFiles() throws Exception {
        proof(tools -> write(tools, CHALLENGE, STATEMENT));
        var before = BudgetLog.load(profile);
        var updated = new Message(PAPER.instructions(), "A two-vertex tree has exactly one edge.");
        room.notebook.saveDraft(id, 1, "Trees", updated.input());
        var current = Stage.revisionOf(room.notebook, id);
        assertNotEquals(revision, current);
        try (var channel = channel(tools -> fail("Unexpected tool grant"))) {
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class,
                    () -> channel.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, true)).delivery());
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class,
                    () -> channel.coordinate(UUID.randomUUID(), PAPER, false, 5, current, true)).delivery());
            assertEquals(before, BudgetLog.load(profile));
        }
        try (var channel = channel(tools -> {
            assertEquals(updated.input(), read(tools, "request.txt"));
            assertEquals(updated.input(), read(tools, "manuscript/main.tex"));
            assertEquals(STATEMENT, read(tools, CHALLENGE));
            assertTrue(read(tools, "previous/" + CHALLENGE).contains("无法访问"));
        })) {
            assertTrue(channel.description().contains("同一账号和通道可参考本篇上一版"));
            var fresh = channel.coordinate(UUID.randomUUID(), updated, false, 4, current, true);
            assertEquals(new ProofSources(STATEMENT, ""), fresh.sources());
            assertTrue(room.notebook.store().readEvidence(id, CHALLENGE).isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eachToolCallRechecksThePaperBindingAndAccountPause(boolean pause) throws Exception {
        var checkpoint = room.notebook.store().open(id).directory().resolve("research/workflow/state.json");
        var stopped = assertThrows(Unavailable.class, () -> proof(tools -> {
            assertEquals(PAPER.input(), read(tools, "request.txt"));
            if (pause) SyntheticAccounts.open(profile).markUsageLimited(owner);
            else Files.move(checkpoint, home.resolve("withdrawn.json"));
            assertThrows(IOException.class, () -> write(tools, SOLUTION, PROOF));
        }));
        assertEquals(Delivery.ACCEPTED, stopped.delivery());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 15, 5), receipts.getFirst().usage());
        if (pause) assertTrue(room.advisor.usageLimited());
        else assertTrue(Files.notExists(checkpoint));
    }

    @Test void switchingRegistrationsRevokesToolsAndSharesOnlyThePaperWorkspace() throws Exception {
        proof(tools -> write(tools, CHALLENGE, STATEMENT));
        var other = room.advisor.addAccount("合成注册乙");
        room.advisor.login(other);
        var before = BudgetLog.load(profile).receipts().size();
        var interrupted = assertThrows(Unavailable.class, () -> proof(tools -> {
            assertEquals(STATEMENT, read(tools, CHALLENGE));
            assertEquals("saved", write(tools, SOLUTION, "unfinished"));
            activate(other);
            assertThrows(IOException.class, () -> read(tools, CHALLENGE));
        }));
        assertEquals(Delivery.ACCEPTED, interrupted.delivery());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(before + 1, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 15, 5), receipts.getLast().usage());
        var original = new ProofScratch(profile, id, revision, owner.toString(), "DIRECT");
        var successor = new ProofScratch(profile, id, revision, other.toString(), "DIRECT");
        assertTrue(successor.load().isEmpty());
        var separate = proof(tools -> {
            assertEquals(STATEMENT, read(tools, CHALLENGE));
            assertEquals("unfinished", read(tools, SOLUTION));
            assertEquals("saved", write(tools, SOLUTION, PROOF));
        });
        assertEquals(new ProofSources(STATEMENT, PROOF), separate.sources());
        assertEquals(new ProofScratch.Draft(STATEMENT, ""), original.load().orElseThrow());
        assertEquals(new ProofScratch.Draft(STATEMENT, PROOF), successor.load().orElseThrow());
        activate(owner);
        var resumed = proof(tools -> assertEquals(STATEMENT, read(tools, CHALLENGE)));
        assertEquals(separate.sources(), resumed.sources());
    }

    @Test void blindReviewHasNoToolsAndEditingWorkingFilesOutsideProofDoesNotSubmitThem() throws Exception {
        proof(tools -> write(tools, SOLUTION, PROOF));
        var expected = new AtomicReference<>(PROOF);
        try (var channel = channel(tools -> {
            assertEquals(expected.get(), read(tools, SOLUTION));
            assertEquals("saved", write(tools, SOLUTION, expected.updateAndGet(value -> value + "-- draft\n")));
        })) {
            var sealed = channel.coordinate(UUID.randomUUID(), PAPER, false, 4, revision, false);
            assertEquals("checked", sealed.text());
            assertNull(sealed.sources());
            var blind = channel.sendObserved(UUID.randomUUID(), BLIND, true, true, 5);
            assertEquals(LINKS, blind.searchSources());
            assertNull(blind.sources());
            var editor = channel.coordinate(UUID.randomUUID(), PAPER, false, 5, revision, false);
            assertEquals("checked", editor.text());
            assertNull(editor.sources());
        }
        var store = new ProofScratch(profile, id, revision, owner.toString(), "DIRECT");
        assertEquals(expected.get(), store.load().orElseThrow().solution());
        assertTrue(room.notebook.store().readEvidence(id, SOLUTION).isEmpty());
        assertEquals(expected.get(), proof(tools -> assertEquals(expected.get(), read(tools, SOLUTION))).sources().solution());
    }

    @Test void invalidProofCharactersCanBeCorrectedBeforeTheSameDelegationEnds() throws Exception {
        proof(tools -> write(tools, SOLUTION, PROOF));
        var corrected = new ProofSources(STATEMENT + "-- x y\r\n", PROOF + "-- checked\n");
        var response = proof(tools -> {
            assertTrue(write(tools, SOLUTION, "bad\0source").contains("未写入"));
            assertEquals(PROOF, read(tools, SOLUTION));
            String rejected = write(tools, CHALLENGE, STATEMENT + "-- x\ty\r\n");
            assertTrue(rejected.contains("第 2 行") && rejected.contains("制表符"), rejected);
            assertTrue(read(tools, CHALLENGE).contains("无法访问"));
            assertEquals("saved", write(tools, CHALLENGE, corrected.challenge()));
            assertEquals("saved", write(tools, SOLUTION, corrected.solution()));
        });
        assertEquals(corrected, response.sources());
        assertEquals(corrected, proof(tools -> {
            assertEquals(corrected.challenge(), read(tools, CHALLENGE));
            assertEquals(corrected.solution(), read(tools, SOLUTION));
        }).sources());
    }

    @Test void rejectedSaveKeepsLastGoodDraftAndBothCompletedReceipts() throws Exception {
        proof(tools -> write(tools, SOLUTION, PROOF));
        int previous = BudgetLog.load(profile).receipts().size();
        Path record;
        try (var records = Files.list(profile.resolve("proof-scratch"))) {
            record = records.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        byte[] before = Files.readAllBytes(record);
        Path link = home.resolve("linked-draft.bin");
        var invalid = assertThrows(Unavailable.class, () -> proof(tools -> {
            assertEquals("saved", write(tools, SOLUTION, PROOF + "-- change\n"));
            // The original was readable on restore but can no longer be replaced safely.
            Files.createLink(link, record);
        }));
        assertEquals(Delivery.ACCEPTED, invalid.delivery());
        assertEquals(Unavailable.Issue.WORKSPACE, invalid.issue());
        assertArrayEquals(before, Files.readAllBytes(record));
        assertTrue(Files.isSameFile(record, link));
        Files.delete(link);
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(previous + 2, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 15, 5), receipts.get(previous).usage());
        assertEquals(new Usage(Outcome.COMPLETED, 21, 7), receipts.getLast().usage());
        String edited = PROOF + "-- change\n";
        assertEquals(edited, proof(tools -> assertEquals(edited, read(tools, SOLUTION))).sources().solution());
    }

    @Test void damagedDraftStopsBeforeDispatchAndIsPreservedForRecovery() throws Exception {
        proof(tools -> write(tools, SOLUTION, PROOF));
        var before = BudgetLog.load(profile);
        Path record;
        try (var records = Files.list(profile.resolve("proof-scratch"))) {
            record = records.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        Files.writeString(record, "broken");
        var damaged = assertThrows(Unavailable.class, () -> proof(tools -> fail("Unexpected tool grant")));
        assertEquals(Delivery.REJECTED, damaged.delivery());
        assertEquals(Unavailable.Issue.WORKSPACE, damaged.issue());
        assertEquals(before, BudgetLog.load(profile));
        assertEquals("broken", Files.readString(record));
    }
}
