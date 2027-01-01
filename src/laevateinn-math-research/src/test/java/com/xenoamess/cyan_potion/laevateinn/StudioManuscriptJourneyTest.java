package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ManuscriptScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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

import static org.junit.jupiter.api.Assertions.*;

/** Local file edits across fresh coordinator delegations. No model, shell or compiler is invoked. */
@Timeout(60)
class StudioManuscriptJourneyTest {
    private static final String FILE = "manuscript/main.tex";
    private static final String LEAN = "lean/Solution.lean";
    private static final String ORIGINAL = "# Abstract\r\nA singleton tree has no edges.\r\n";
    private static final String DRAFT = "# Abstract\r\nA tree on n vertices has n-1 edges.\r\n";
    private static final String PROOF = "theorem demo (n : Nat) : n = n := by rfl\n";
    private static final Message MESSAGE = new Message("Check the current manuscript.", "Count edges.");
    private static final Message REVIEW = new Message("Review independently.", ORIGINAL);
    private static final List<String> LINKS = List.of("https://example.test/trees");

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
        select(owner);
        var card = room.notebook.topics().add("Trees", "Count the edges of a tree.");
        id = room.notebook.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        revision = Stage.revisionOf(room.notebook, id);
    }

    private void select(UUID registration) throws IOException {
        var advisor = room.advisor;
        advisor.moveAccount(registration, 0);
        assertTrue(advisor.followPriority());
        var selected = advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow();
        assertEquals(registration, selected.id());
        advisor.seedModels(selected, List.of(new Model("fixture-math", "Fixture", List.of("high"))));
        advisor.select("fixture-math", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void publish(String body) throws IOException {
        room.notebook.saveDraft(id, "Trees", body);
        revision = Stage.revisionOf(room.notebook, id);
    }

    @FunctionalInterface private interface Batch {
        void edit(ResearchTools tools) throws IOException, InterruptedException;
    }

    private record Local(int step, Batch batch, boolean disconnect, String expectedInput) implements ResearchProvider {
        @Override public String id() { return "local"; }
        @Override public String label() { return "Local editor"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }

        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    if (request.independent()) {
                        assertEquals(new Message(ResearchPrompt.prefer(REVIEW.instructions(), false), REVIEW.input()), request.message());
                        assertNull(request.tools());
                        assertNotNull(control.posts());
                        assertThrows(IOException.class, () -> control.posts().beforeTool(1, 1));
                        return new Result("review", LINKS, 13, 7);
                    }
                    assertTrue(request.message().instructions().contains(FILE));
                    assertEquals(step == 4, request.tools().proofSubmission());
                    var names = request.tools().definitions().stream().map(ResearchTools.Definition::name).toList();
                    assertTrue(names.containsAll(List.of("run_experiment", "apply_patch_and_check")));
                    assertEquals(expectedInput, request.message().input());
                    assertFalse(request.message().instructions().contains(DRAFT));
                    control.posts().beforeTool(10, 3);
                    batch.edit(request.tools());
                    control.posts().next();
                    control.check();
                    if (disconnect) throw Unavailable.unconfirmed(Unavailable.Issue.DISCONNECTED);
                    return new Result("checked", request.search() ? LINKS : List.of(), 15, 4);
                }

                @Override public void close() {}
            };
        }
    }

    private StudioChannel channel(int step, Batch batch, boolean disconnect) throws IOException {
        var routes = new ResearchRoutes(List.of(new Local(step, batch, disconnect, MESSAGE.input())));
        return new StudioChannel(room, id, profile, 70, step, routes);
    }

    private Response turn(int step, Batch batch) throws IOException, InterruptedException {
        try (var channel = channel(step, batch, false)) {
            return channel.coordinate(UUID.randomUUID(), MESSAGE, step <= 3 || step == 6, step, revision, step == 4);
        }
    }

    private static String read(ResearchTools tools, String path) throws IOException, InterruptedException {
        return tools.call(UUID.randomUUID().toString(), "read_file",
                JsonNodeFactory.instance.objectNode().put("path", path).putNull("offset").putNull("length"));
    }

    private static void write(ResearchTools tools, String path, String text) throws IOException, InterruptedException {
        assertEquals("saved", tools.call(UUID.randomUUID().toString(), "write_file",
                JsonNodeFactory.instance.objectNode().put("path", path).put("content", text)));
    }

    @Test void openingCanCreateAndResumeAnUnpublishedBodyAndApplyAPartialEdit() throws Exception {
        var staged = turn(1, tools -> {
            assertTrue(read(tools, FILE).contains("无法访问"));
            write(tools, FILE, ORIGINAL);
        });
        assertEquals(ORIGINAL, staged.manuscript());
        assertEquals(LINKS, staged.searchSources());
        assertNull(staged.sources());
        var edited = turn(1, tools -> {
            assertEquals(ORIGINAL, read(tools, FILE));
            var patch = """
                    *** Begin Patch
                    *** Update File: manuscript/main.tex
                    @@
                    -A singleton tree has no edges.
                    +A tree on n vertices has n-1 edges.
                    *** End Patch
                    """;
            assertEquals("patched", tools.call("patch", "apply_patch", JsonNodeFactory.instance.objectNode()
                    .put("patch", patch)));
        });
        assertEquals(DRAFT, edited.manuscript());
        assertEquals(DRAFT, turn(1, tools -> assertEquals(DRAFT, read(tools, FILE))).manuscript());
        assertTrue(room.notebook.draft(id).isEmpty());
        assertEquals(revision, Stage.revisionOf(room.notebook, id));
    }

    @ParameterizedTest @ValueSource(ints = {1, 3, 5, 6})
    void unchangedPublishedBodyIsNeverProposedAndRevertingAlsoResetsTheScratch(int step) throws Exception {
        publish(ORIGINAL);
        assertNull(turn(step, tools -> assertEquals(ORIGINAL, read(tools, FILE))).manuscript());
        assertEquals(DRAFT, turn(step, tools -> write(tools, FILE, DRAFT)).manuscript());
        var reverted = turn(step, tools -> {
            assertEquals(DRAFT, read(tools, FILE));
            write(tools, FILE, ORIGINAL);
        });
        assertNull(reverted.manuscript());
        assertNull(turn(step, tools -> assertEquals(ORIGINAL, read(tools, FILE))).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @ParameterizedTest @ValueSource(ints = {1, 3, 5, 6})
    void longRequestsPutPlayerDirectionsOnTheFirstPageAndKeepTheTailReadable(int step) throws Exception {
        String tail = "End of manuscript.";
        String body = "A singleton tree has no edges.\n".repeat(500) + tail;
        publish(body);
        String direction = "核对最后一行的边界情形。";
        var planner = new ResearchInstructions(new RuleLoader(Path.of("math_research_public")));
        var paper = new ResearchInstructions.Paper(id, revision, "Trees", "Count edges.",
                step <= 3 ? body : "Coordinator context.", step <= 3 ? "" : body);
        var round = planner.prepare(ResearchRun.start(id, step).instruct("edge", direction), paper);
        if (step >= 5) assertEquals(body, round.independent().orElseThrow().input());
        String input = round.coordinator().input();
        String preview = PaperWorkspace.preview(input);
        assertTrue(preview.contains(direction));
        assertFalse(preview.contains(tail));
        var reader = new Local(step, tools -> {
            int start = input.indexOf(tail);
            var args = JsonNodeFactory.instance.objectNode().put("path", "request.txt")
                    .put("offset", input.codePointCount(0, start)).putNull("length");
            assertEquals(input.substring(start), tools.call("tail", "read_file", args));
        }, false, preview);
        try (var channel = new StudioChannel(room, id, profile, 70, step, new ResearchRoutes(List.of(reader)))) {
            var response = channel.coordinate(UUID.randomUUID(), round.coordinator(), step != 5, step, revision, false);
            assertNull(response.manuscript());
        }
    }

    @Test void blindReviewHasNoToolsAndOtherStepsCannotSubmitTheirLocalEdits() throws Exception {
        publish(ORIGINAL);
        turn(5, tools -> write(tools, FILE, DRAFT));
        try (var channel = channel(5, tools -> fail("Blind reviewer received tools"), false)) {
            var reply = channel.sendObserved(UUID.randomUUID(), REVIEW, true, true, 5);
            assertNull(reply.manuscript());
            assertEquals(LINKS, reply.searchSources());
        }
        String current = DRAFT;
        for (int step : List.of(2, 4, 7)) {
            String previous = current;
            String edited = previous + "Notes from step " + step + ".\r\n";
            var ignored = turn(step, tools -> {
                assertEquals(previous, read(tools, FILE));
                write(tools, FILE, edited);
            });
            assertNull(ignored.manuscript());
            assertEquals(edited, new ManuscriptScratch(profile, id, revision, owner.toString(), "DIRECT", step)
                    .load().orElseThrow());
            current = edited;
        }
        String latest = current;
        assertEquals(latest, turn(6, tools -> assertEquals(latest, read(tools, FILE))).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @Test void aNewEditionReplacesTheSharedDraftButAnOlderStepCheckpointDoesNot() throws Exception {
        publish(ORIGINAL);
        turn(5, tools -> write(tools, FILE, DRAFT));
        String latest = DRAFT + "A leaf has degree one.\r\n";
        turn(6, tools -> {
            assertEquals(DRAFT, read(tools, FILE));
            write(tools, FILE, latest);
        });
        assertEquals(latest, turn(5, tools -> assertEquals(latest, read(tools, FILE))).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
        publish("New edition.");
        assertNull(turn(5, tools -> assertEquals("New edition.", read(tools, FILE))).manuscript());
    }

    @ParameterizedTest @ValueSource(ints = {3, 4})
    void lostContinuationPreservesEditsAndTheOriginalUnconfirmedReceipt(int step) throws Exception {
        publish(ORIGINAL);
        String path = step == 4 ? LEAN : FILE;
        String content = step == 4 ? PROOF : DRAFT;
        try (var channel = channel(step, tools -> write(tools, path, content), true)) {
            var lost = assertThrows(Unavailable.class, () -> channel.coordinate(UUID.randomUUID(), MESSAGE,
                    step == 3, step, revision, step == 4));
            assertEquals(Delivery.UNKNOWN, lost.delivery());
            assertEquals(Unavailable.Issue.DISCONNECTED, lost.issue());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(2, receipts.size());
        assertEquals(Outcome.COMPLETED, receipts.getFirst().usage().outcome());
        assertEquals(Outcome.UNKNOWN, receipts.getLast().usage().outcome());
        var resumed = turn(step, tools -> assertEquals(content, read(tools, path)));
        assertEquals(content, step == 4 ? resumed.sources().solution() : resumed.manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @Test void budgetStopCanRetainLocalWorkButInvalidTextCannotReplaceIt() throws Exception {
        publish(ORIGINAL);
        var stopped = assertThrows(Unavailable.class, () -> turn(3, tools -> {
            write(tools, FILE, DRAFT);
            throw Unavailable.budget();
        }));
        assertTrue(stopped.budgetLimited());
        assertEquals(Delivery.ACCEPTED, stopped.delivery());
        assertEquals(1, BudgetLog.load(profile).receipts().size());
        String revised = DRAFT + "\tFor 𝑛 ∈ ℕ, $\\lvert E \\rvert = n-1$.\r\n";
        var corrected = turn(3, tools -> {
            for (String invalid : List.of("bad\0text", " \t\r\n", "a\u200Bb", "\\author{Private}")) {
                var answer = tools.call(UUID.randomUUID().toString(), "write_file",
                        JsonNodeFactory.instance.objectNode().put("path", FILE).put("content", invalid));
                assertTrue(answer.contains("未写入"), answer);
                assertFalse(answer.contains("Private"));
                assertEquals(DRAFT, read(tools, FILE));
            }
            String patch = "*** Begin Patch\n*** Add File: other.txt\n+unused\n*** Update File: " + FILE
                    + "\n@@\n-# Abstract\n+\\author{Private}\n*** End Patch";
            var answer = tools.call("patch", "apply_patch", JsonNodeFactory.instance.objectNode().put("patch", patch));
            assertTrue(answer.contains("未写入"), answer);
            assertFalse(answer.contains("Private"));
            assertTrue(read(tools, "other.txt").contains("无法访问"));
            assertEquals(DRAFT, read(tools, FILE));
            write(tools, FILE, revised);
        });
        assertEquals(revised, corrected.manuscript());
        assertEquals(revised, turn(3, tools -> assertEquals(revised, read(tools, FILE))).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @Test void externalCorruptionFailsCollectionWithoutReplacingTheLastCheckpoint() throws Exception {
        publish(ORIGINAL);
        turn(3, tools -> write(tools, FILE, DRAFT));
        Path disk = room.notebook.store().open(id).directory().resolve("private/workspace").resolve(FILE);
        assertTrue(Files.notExists(home.resolve("research-workspaces")));
        var unsafe = assertThrows(Unavailable.class, () -> turn(3, tools -> Files.writeString(disk, "bad\0text")));
        assertEquals(Delivery.ACCEPTED, unsafe.delivery());
        assertEquals(Unavailable.Issue.WORKSPACE, unsafe.issue());
        assertEquals(DRAFT, new ManuscriptScratch(profile, id, revision, owner.toString(), "DIRECT", 3)
                .load().orElseThrow());
        assertEquals("bad\0text", Files.readString(disk));
        assertEquals(DRAFT, turn(3, tools -> write(tools, FILE, DRAFT)).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @Test void damagedOptionalCheckpointsDoNotBlockAnUnrelatedReplyOrGetOverwritten() throws Exception {
        publish(ORIGINAL);
        turn(2, tools -> {
            write(tools, FILE, DRAFT);
            write(tools, LEAN, PROOF);
        });
        var damaged = new java.util.ArrayList<Path>();
        for (String category : List.of("manuscript-scratch", "proof-scratch")) {
            try (var records = Files.list(profile.resolve(category))) {
                var record = records.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
                damaged.add(Files.writeString(record, "damaged"));
            }
        }
        var reply = turn(2, tools -> {
            assertEquals(DRAFT, read(tools, FILE));
            assertEquals(PROOF, read(tools, LEAN));
            write(tools, FILE, DRAFT + "More notes.\n");
            write(tools, LEAN, PROOF + "-- pending\n");
        });
        assertEquals("checked", reply.text());
        assertNull(reply.sources());
        assertNull(reply.manuscript());
        for (var record : damaged) assertEquals("damaged", Files.readString(record));
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }

    @Test void accountSwitchRevokesAccessAndCannotCheckpointInFlightEdits() throws Exception {
        publish(ORIGINAL);
        turn(6, tools -> write(tools, FILE, DRAFT));
        UUID next = room.advisor.addAccount("合成注册乙");
        room.advisor.login(next);
        String unfinished = DRAFT + "Unfinished paragraph.\r\n";
        var revoked = assertThrows(Unavailable.class, () -> turn(6, tools -> {
            write(tools, FILE, unfinished);
            select(next);
            assertThrows(IOException.class, () -> read(tools, FILE));
            assertThrows(IOException.class, () -> write(tools, FILE, "not authorized after switching"));
        }));
        assertEquals(Delivery.ACCEPTED, revoked.delivery());
        var original = new ManuscriptScratch(profile, id, revision, owner.toString(), "DIRECT", 6);
        var successor = new ManuscriptScratch(profile, id, revision, next.toString(), "DIRECT", 6);
        assertEquals(DRAFT, original.load().orElseThrow());
        assertTrue(successor.load().isEmpty());
        String completed = DRAFT + "A leaf has degree one.\r\n";
        assertEquals(completed, turn(6, tools -> {
            assertEquals(unfinished, read(tools, FILE));
            write(tools, FILE, completed);
        }).manuscript());
        assertEquals(DRAFT, original.load().orElseThrow());
        assertEquals(completed, successor.load().orElseThrow());
        select(owner);
        assertEquals(completed, turn(6, tools -> assertEquals(completed, read(tools, FILE))).manuscript());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow().body());
    }
}
