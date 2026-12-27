package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning.INCOMPLETE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
class OpeningDraftTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIRST = "research/opening/attempt-1-partial.txt";
    private static final String BODY = "# Abstract\nA private incidence argument is still missing its last lemma.";
    private static final String TITLE = "Unpublished incidence counts";
    private final OpeningStage stage = new OpeningStage();
    @TempDir Path home;

    private Stage.Context reserve(Notebook book, ResearchRun run) throws IOException {
        String revision = Stage.revisionOf(book, run.id());
        var pending = book.saveRun(run.id(), run.dispatch(revision, "rules"));
        return new Stage.Context(book, home, home.resolve("profile"), pending,
                book.store().open(run.id()).versions().size(), 70, revision);
    }

    private Stage.Context start() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        return reserve(book, book.run(id).orElseThrow());
    }

    private static Stage.Answer answer(ObjectNode data) {
        return new Stage.Answer(data, "request", true, Instant.now(), Instant.now(), false, INCOMPLETE);
    }

    private static ResearchRun settle(Stage.Context context, Stage.Evidence evidence) throws IOException {
        assertTrue(evidence.receipts().isEmpty());
        var report = new StepReport(evidence.revision(), "仍需论证。", INCOMPLETE, "仍需论证。",
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        var run = context.run();
        return context.notebook().saveRun(run.id(), run.finish(run.pending().id(), report));
    }

    @Test void reopeningRetainsEachResultButNoTitleBodyOrLocalDigestEntersTheNextRequest() throws Exception {
        Path game = Path.of(".");
        Path profile = home.resolve("profile");
        Path collection = home.resolve("shelf");
        var book = new Notebook(game, profile, collection);
        String id = book.start(book.topics().add("Paths", "How many edges?").id(), "stable", 2).id();
        book.saveDraft(id, 0, "Original note", "An approved remark.");
        String revision = Stage.revisionOf(book, id);
        var requests = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                requests.add(message);
                var data = JSON.createObjectNode();
                if (requests.size() == 1) data.put("title", TITLE).put("body", BODY);
                else data.put("body", "A second private argument.");
                var reply = JSON.createObjectNode().put("status", "INCOMPLETE")
                        .put("summary", "仍需论证。").put("quote", "仍需论证。");
                reply.putArray("gaps");
                reply.set("data", data);
                return JSON.writeValueAsString(reply);
            }
        };
        ResearchRun run;
        try (var pilot = new ResearchPilot(book, game, profile, 1, Map.of(1, stage), ignored -> { })) {
            run = pilot.start(book.run(id).orElseThrow(), 70, revision, channel).toCompletableFuture()
                    .get(90, TimeUnit.SECONDS);
        }
        assertEquals(2, requests.size());
        assertEquals(ResearchRun.Status.LIMIT, run.status());
        assertEquals(1, run.step());
        assertEquals(2, run.used());
        var reopened = new Notebook(game, profile, collection);
        assertEquals(run, reopened.run(id).orElseThrow());
        assertEquals(revision, Stage.revisionOf(reopened, id));
        assertEquals(1, reopened.store().open(id).versions().size());
        assertEquals("An approved remark.", reopened.draft(id).orElseThrow().body());
        assertEquals(3, OpeningDraft.latestIndex(run));
        var first = OpeningDraft.read(reopened, run, 1).orElseThrow();
        assertEquals(TITLE, first.title());
        assertEquals(BODY, first.body());
        assertEquals(new OpeningDraft("", "A second private argument."), OpeningDraft.read(reopened, run, 3).orElseThrow());
        var report = run.history().get(1).report();
        assertTrue(report.receipts().isEmpty());
        String note = report.localGaps().getFirst();
        String sent = requests.getLast().input() + requests.getLast().instructions();
        for (String hidden : List.of(TITLE, "private incidence argument", FIRST, note, note.substring(note.length() - 64))) {
            assertFalse(sent.contains(hidden));
            assertFalse(first.toString().contains(hidden));
        }
        String state = new String(reopened.store().readCommittedEvidence(id, "research/workflow/state.json",
                1 << 20).orElseThrow(), UTF_8);
        assertFalse(state.contains(TITLE) || state.contains("private incidence argument"));
        byte[] later = reopened.store().readCommittedEvidence(id, "research/opening/attempt-3-partial.txt",
                4 << 20).orElseThrow();
        reopened.store().saveEvidence(id, FIRST, later);
        assertThrows(IOException.class, () -> OpeningDraft.read(reopened, run, 1));
        assertEquals("A second private argument.", OpeningDraft.read(reopened, run, 3).orElseThrow().body());
    }

    @Test void aCrashBeforeSettlementCannotAdoptOrOverwriteAnEarlierCopy() throws Exception {
        var context = start();
        var store = context.notebook().store();
        var answer = answer(JSON.createObjectNode().put("body", BODY));
        var saved = stage.apply(context, answer, null);
        assertTrue(saved.receipts().isEmpty());
        byte[] original = store.readCommittedEvidence(context.id(), FIRST, 4 << 20).orElseThrow();
        assertEquals(-1, OpeningDraft.latestIndex(context.run()));
        var failed = stage.apply(context, answer(JSON.createObjectNode().put("body", "A different reply.")), null);
        var retry = settle(context, failed);
        assertEquals(-1, OpeningDraft.latestIndex(retry));
        assertTrue(OpeningDraft.read(context.notebook(), retry, 1).isEmpty());
        assertArrayEquals(original, store.readCommittedEvidence(context.id(), FIRST, 4 << 20).orElseThrow());
        var next = reserve(context.notebook(), retry);
        var result = settle(next, stage.apply(next, answer, null));
        assertEquals(3, OpeningDraft.latestIndex(result));
        assertEquals(BODY, OpeningDraft.read(context.notebook(), result, 3).orElseThrow().body());
        assertTrue(store.open(context.id()).versions().isEmpty());
        assertThrows(IOException.class, () -> stage.apply(context, answer, null));
    }

    @Test void anOldOrModelSuppliedGapCannotBindEvenAnExistingCopy() throws Exception {
        var context = start();
        var saved = stage.apply(context, answer(JSON.createObjectNode().put("body", BODY)), null);
        var old = new StepReport(context.revision(), "尚未完成。", INCOMPLETE, "尚未完成。", saved.gaps(), List.of());
        var run = context.run();
        var settled = context.notebook().saveRun(run.id(), run.finish(run.pending().id(), old));
        assertEquals(-1, OpeningDraft.latestIndex(settled));
        assertTrue(OpeningDraft.read(context.notebook(), settled, 1).isEmpty());
    }

    @Test void theLargestPlainBodyStaysOutsideTheCheckpointAndDoesNotFollowANewTarget() throws Exception {
        var context = start();
        String body = "Each edge ".repeat(100_000);
        assertEquals(1_000_000, body.length());
        var evidence = stage.apply(context, answer(JSON.createObjectNode().put("body", body)), null);
        var first = settle(context, evidence);
        var book = context.notebook();
        assertEquals(body, OpeningDraft.read(book, first, 1).orElseThrow().body());
        assertTrue(book.store().readCommittedEvidence(first.id(), "research/workflow/state.json", 64 << 10).isPresent());

        var pending = reserve(book, first).run();
        assertThrows(IOException.class, () -> OpeningDraft.read(book, first, 1));
        String quote = "前作覆盖核心问题。";
        var prior = new StepReport.Receipt(StepReport.Check.OVERLAP, context.revision(), "session", "prior.txt");
        var collision = new StepReport(context.revision(), quote, StepReport.Meaning.COLLISION, quote,
                List.of(), List.of(prior));
        var derived = book.saveRun(first.id(), pending.finish(pending.pending().id(), collision).derive());
        assertEquals(-1, OpeningDraft.latestIndex(derived));
    }

    @Test void interruptionUnsafeOrMissingTextAndAnUnapprovedTargetLeaveNothingOnDisk() throws Exception {
        var context = start();
        var valid = answer(JSON.createObjectNode().put("body", BODY));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> stage.apply(context, valid, null));
        } finally {
            Thread.interrupted();
        }
        for (String text : List.of("", "只有中文", "Email local@synthetic.invalid", "See F:\\private\\work",
                "By Alice Example\nA theorem.", "See \\input{external}", "a".repeat(1_000_001))) {
            var result = stage.apply(context, answer(JSON.createObjectNode().put("body", text)), null);
            assertTrue(result.receipts().isEmpty());
        }
        var alternate = JSON.createObjectNode().put("derivative", "A new question").put("body", BODY);
        stage.apply(context, answer(alternate), null);
        var covered = JSON.createObjectNode().put("body", BODY);
        covered.putArray("prior").addObject().put("relation", "covered");
        stage.apply(context, answer(covered), null);
        assertTrue(context.notebook().store().readEvidence(context.id(), FIRST).isEmpty());
        assertTrue(context.notebook().store().open(context.id()).versions().isEmpty());
    }
}
