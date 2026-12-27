package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ManuscriptJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** All seven production stages, one local paper and no online transport, proof approval or synthetic receipts. */
@Timeout(480)
final class FullJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String TARGET = "Paths.degreeSum";
    @TempDir Path home;
    private Notebook book;
    private String id;
    private final Set<UUID> proofRequests = new HashSet<>();

    private final class ThroughProof implements ResearchPilot.Channel {
        private final ManuscriptJourneyTest.Script author = new ManuscriptJourneyTest.Script(book, id, home);

        @Override public boolean valid() { return author.valid(); }
        @Override public void close() { author.close(); }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            if (step < 4) return author.send(request, message, search, independent, step);
            assertEquals(4, step);
            assertFalse(search || independent);
            assertTrue(proofRequests.add(request));
            var run = book.run(id).orElseThrow();
            assertEquals(Status.PENDING, run.status());
            assertEquals(proofRequests.size(), run.pending().number());
            assertTrue(message.input().contains(CLAIM));
            var lines = book.draft(id).orElseThrow().body().lines().toList();
            int theorem = lines.indexOf("Theorem 1. " + CLAIM) + 1;
            int proof = lines.indexOf(lines.stream().filter(line -> line.startsWith("Proof. ")).findFirst()
                    .orElseThrow()) + 1;
            assertTrue(theorem > 0 && proof > theorem);
            var reply = JSON.createObjectNode().put("status", "INCOMPLETE")
                    .put("summary", "已清点主定理。尚未核定声明或重放证明。").put("quote", "尚未核定声明或重放证明。");
            reply.putArray("gaps").add("需要核对声明及本机验证。");
            reply.putObject("data").putArray("claims").addObject()
                    .put("line", theorem).put("statement", CLAIM).put("target", TARGET)
                    .put("premises", "有限且非空的路径").put("evidenceLine", proof);
            return reply.toString();
        }
    }

    private ResearchRun send(ResearchPilot pilot, ResearchPilot.Channel channel) throws Exception {
        var ready = book.run(id).orElseThrow();
        assertEquals(Status.READY, ready.status());
        var settled = pilot.start(ready, 35, Stage.revisionOf(book, id), channel)
                .toCompletableFuture().get(240, TimeUnit.SECONDS);
        assertFalse(pilot.busy());
        assertFalse(channel.valid());
        assertEquals(settled, book.run(id).orElseThrow());
        return settled;
    }

    @Test void fromTopicToReopenedSecondEditionWithAnExplicitUnverifiedProofSkip() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires local MiKTeX or TeX Live");
        AuditJourneyTest.copyRules(home, 1);
        Path profile = home.resolve("profile");
        book = new Notebook(home, profile);
        var card = book.topics().add(TITLE, QUESTION);
        assertTrue(book.store().list().isEmpty());
        id = book.start(card.id(), "stable").id();
        assertEquals(card.id(), book.origin(id).orElseThrow().id());
        assertTrue(ProofEnvironment.load(profile).isEmpty());
        var stages = Map.<Integer, Stage>of(1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(),
                4, new ProofStage(), 5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun finished;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
            var first = new ThroughProof();
            var result = send(pilot, first);
            assertEquals(List.of(1, 2, 3, 3), first.author.steps);
            assertEquals(REVISED, book.draft(id, 2).orElseThrow().body());
            assertEquals(4, result.step(), result.gaps()::toString);
            assertEquals(10, result.limit());
            for (int attempt = 1; attempt <= result.limit(); attempt++) {
                assertEquals(attempt, result.used());
                assertEquals(attempt, proofRequests.size());
                var report = result.history().getLast().report();
                assertNotNull(report);
                assertTrue(report.localGaps().stream().anyMatch(g -> g.contains("全文核定")), result.gaps()::toString);
                assertTrue(report.receipts().isEmpty());
                if (attempt == result.limit()) break;
                assertEquals(Status.BLOCKED, result.status());
                // A fresh player decision is needed for every further attempt at this prerequisite.
                pilot.change(id, ResearchRun::recover);
                result = send(pilot, new ThroughProof());
            }
            assertEquals(Status.LIMIT, result.status());
            assertTrue(ClaimDesk.template(book, id, 2, home, profile).contains(TARGET));
            assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
            assertEquals(Notebook.Kind.NOTES, book.kind(id));
            var skipped = pilot.change(id, ResearchRun::skip);
            assertEquals(5, skipped.step());
            assertEquals(Set.of(4), skipped.skipped());
            AuditJourneyTest.registerSource(book, id, 2, home, profile);
            var audit = new AuditJourneyTest.Script(book, id, 2, home, profile);
            finished = send(pilot, audit);
            assertEquals(List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main",
                    "6.1.main", "6.2.independent", "6.2.main", "7.1.main"), audit.calls);
        }
        assertEquals(Status.SHELVED, finished.status(), finished.gaps()::toString);
        assertEquals(19, finished.total());
        assertEquals(Set.of(4), finished.skipped());
        var passed = finished.history().stream().filter(e -> e.action() == Action.PASS).toList();
        assertEquals(List.of(1, 2, 3, 5, 6, 7), passed.stream().map(ResearchRun.Event::step).toList());
        assertTrue(finished.history().stream().filter(e -> e.report() != null)
                .flatMap(e -> e.report().receipts().stream()).noneMatch(r -> r.check() == Check.LOCAL_PROOFS));
        var reopened = new Notebook(home, profile);
        assertEquals(finished, reopened.run(id).orElseThrow());
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        assertEquals(card.id(), reopened.origin(id).orElseThrow().id());
        assertEquals(List.of(id), reopened.store().readShelf(10).stream().map(row -> row.id()).toList());
        assertEquals(REVISED, reopened.draft(id).orElseThrow().body());
        for (int edition : List.of(1, 2)) assertTrue(reopened.articleBuildVerified(id, edition));
        for (var event : passed) {
            int edition = event.step() < 3 ? 1 : 2;
            assertEquals(LessonBook.archivedRevision(reopened.store(), id, edition), event.report().revision());
            assertTrue(event.report().receipts().stream().map(StepReport.Receipt::check).toList()
                    .containsAll(StepReport.required(event.step())));
        }
        ReferenceStage.verifyPublication(reopened, id, passed.stream().filter(e -> e.step() == 6).findFirst().orElseThrow());
        var lessons = new LessonBook(home).inspect(reopened.store(), id, 2);
        assertTrue(lessons.indexed() && lessons.checklistReady());
        assertEquals(1, lessons.lessons().size());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        var root = reopened.store().open(id).directory();
        assertEquals("", git(root, "remote"));
        assertEquals("", git(root, "status", "--porcelain"));
        try (var room = new ResearchSession(home, profile, false)) {
            for (String control : List.of("library", "book_0")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", control)).path("ok").asBoolean());
            }
            var state = room.state();
            assertEquals("DESK", state.path("screen").textValue());
            assertEquals("COMPLETED", state.path("kind").textValue());
            assertEquals(2, state.path("edition").intValue());
            assertTrue(state.path("pages").intValue() > 0);
        }
    }
}
