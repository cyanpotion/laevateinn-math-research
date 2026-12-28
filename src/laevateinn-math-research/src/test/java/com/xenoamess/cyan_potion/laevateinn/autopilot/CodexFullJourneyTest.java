package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.CodexJourney;
import com.xenoamess.cyan_potion.laevateinn.CodexJourney.Reply;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ManuscriptJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** One synthetic Codex single draw and fifteen stdio turns. Git, TeX, the scorers and both proof tools run locally. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(480)
final class CodexFullJourneyTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String TOTAL = "For each natural edge count $m$, $(1 + 1)m = m + m$.";
    private static final String BASE = "Tallies.sum";
    private static final String ZERO = "Tallies.zero";
    private static final String FIRST = "theorem " + BASE + " (m : Nat) : (1 + 1) * m = m + m := by";
    private static final String SECOND = "theorem " + ZERO + " : (1 + 1) * (0 : Nat) = 0 ∧ (0 : Nat) + 0 = 0 := by";
    private static final ProofSources FILES = new ProofSources(
            FIRST + " sorry\n" + SECOND + " sorry\n",
            FIRST + "\n  rw [Nat.add_mul, Nat.one_mul]\n" + SECOND + "\n  constructor\n  rfl\n  rfl\n");

    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private ManuscriptJourneyTest.Script author;
    private AuditJourneyTest.Script audit;
    private FullJourneyTest.ProofRound proofRound;
    private final FullJourneyTest.Opinions opinions = new FullJourneyTest.Opinions();

    private static Article article() {
        String title = "Two Tallies of the Same Edge Set";
        String before = "Apply distributivity.";
        String support = "Distribute the product and replace each product with one by the original count.";
        String after = support + "\n\nTheorem 2. " + AuditJourneyTest.ZERO + "\n\nProof. Substitute zero in both expressions.";
        String body = """
                # Abstract
                We express a pair of equal edge counts as a product.

                # Introduction
                %s
                Let $m$ count the edges of a finite tree. The arithmetic comparison holds for all natural numbers.

                # Counting
                Theorem 1. %s

                Proof. %s
                """.formatted(AuditJourneyTest.FIRST, TOTAL, before).strip();
        var first = opening().put("title", title).put("body", body).put("terms", "tree edge counts");
        ((ObjectNode) first.at("/prior/0")).put("comparison", "树的定义只作背景，本稿比较两份边计数的算术表达式");
        var second = optimization().put("title", title).put("body", withReference(body.replace(before, after)))
                .put("question", "两份边计数如何相加").put("claim", TOTAL).put("support", support)
                .put("deferred", "暂缓推广至多份计数").put("weakness", "省略单位元和零值情形")
                .put("before", before).put("after", after).put("impact", "补足单位元与零值的论证")
                .put("assessment", "两份边计数的等式和零值已逐项核对");
        return new Article("How do two tallies of the same edges add up?", first, second);
    }

    // The existing manuscript and audit scenarios supply only the simulated app-server's final text.
    private Reply answer(Request request, int step) throws IOException {
        if (request.independent() && !request.search()) {
            assertNull(request.tools());
            opinions.observe(step, request.id(), request.message());
        }
        if (step < 4) return new Reply(author.send(request.id(), request.message(), request.search(), request.independent(), step));
        if (step > 4) return new Reply(audit.send(request.id(), request.message(), request.search(), request.independent(), step));
        assertFalse(request.search());
        var text = proofRound.send(request.id(), request.message(), request.independent(), true);
        return new Reply(text, request.independent() ? null : FILES);
    }

    private ResearchRun run(ResearchPilot pilot, CodexJourney server) throws Exception {
        var ready = book.run(id).orElseThrow();
        var channel = server.channel(id, 35, ready.step(), this::answer);
        var result = pilot.start(ready, 35, Stage.revisionOf(book, id), channel)
                .toCompletableFuture().get(240, TimeUnit.SECONDS);
        assertFalse(channel.valid());
        assertEquals(result, book.run(id).orElseThrow());
        return result;
    }

    @Test void defaultCodexFromSingleDrawThroughNativeProofAndReopenedShelf() throws Exception {
        assertTrue(TexCompiler.available());
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        assertTrue(tools.isAbsolute() && Files.isDirectory(tools.resolve("bin")));
        var plan = article();
        AuditJourneyTest.copyRules(home, 0);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        Preference.LEAN.save(profile, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var stages = Map.<Integer, Stage>of(1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(),
                4, new ProofStage(), 5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        String previous = System.setProperty(NATIVE_ROOT, tools.toString());
        try (var room = CodexJourney.open(home, profile);
             var pilot = new ResearchPilot(book, home, profile, 1, stages,
                     FullJourneyTest.citationFixture(book, home, profile))) {
            var server = new CodexJourney(room, AuditJourneyTest.ORIGIN);
            id = server.drawAndStart(plan.title(), plan.question());
            var draw = book.topics().latestReveal().orElseThrow();
            assertEquals(List.of(draw), book.topics().batches());
            assertEquals(1, draw.target());
            assertEquals(1, draw.registered());
            assertEquals(1, draw.cards().size(), draw.issues()::toString);
            var card = draw.cards().getFirst();
            assertEquals(draw.id(), card.batchId());
            assertFalse(card.manual());
            assertEquals("B", card.grade());
            assertEquals(AuditJourneyTest.ORIGIN, card.source());
            assertEquals(card, book.origin(id).orElseThrow());
            assertEquals(Notebook.Harness.CODEX, book.harness(id).orElseThrow());
            author = new ManuscriptJourneyTest.Script(book, id, home, plan);
            audit = new AuditJourneyTest.Script(book, id, 2, home, profile);
            proofRound = new FullJourneyTest.ProofRound(book, id, home, profile, TOTAL, List.of(BASE, ZERO), FILES);
            var finished = run(pilot, server);
            assertEquals(ResearchRun.Status.SHELVED, finished.status(), () -> finished.step() + " " + finished.gaps());
            assertEquals(10, finished.total());
            opinions.verify(finished, audit);
            assertEquals(List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main",
                    "6.1.main", "6.2.independent", "6.2.main", "7.1.main"), audit.calls);
            server.verifyTurns(id);
            verifyReopened(plan, finished);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private void verifyReopened(Article plan, ResearchRun finished) throws IOException {
        var reopened = new Notebook(home, profile);
        assertEquals(finished, reopened.run(id).orElseThrow());
        assertEquals(Notebook.Harness.CODEX, reopened.harness(id).orElseThrow());
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        assertEquals(List.of(id), reopened.store().readShelf(10).stream().map(row -> row.id()).toList());
        assertEquals(plan.revised(), reopened.draft(id).orElseThrow().body());
        for (int edition : List.of(1, 2)) assertTrue(reopened.articleBuildVerified(id, edition));
        assertTrue(finished.skipped().isEmpty());
        var passed = finished.history().stream().filter(e -> e.action() == ResearchRun.Action.PASS).toList();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), passed.stream().map(ResearchRun.Event::step).toList());
        for (var event : passed) {
            int edition = event.step() < 3 ? 1 : 2;
            assertEquals(LessonBook.archivedRevision(reopened.store(), id, edition), event.report().revision());
            assertTrue(event.report().receipts().stream().map(StepReport.Receipt::check).toList()
                    .containsAll(StepReport.required(event.step())));
        }
        var root = reopened.store().open(id).directory();
        assertTrue(Files.readString(root.resolve(JournalSearchReport.FILE)).contains("另有 0 栏需补核"));
        var context = new Stage.Context(reopened, home, profile, finished, 2, 35, Stage.revisionOf(reopened, id));
        proofRound.verifyReopened(context);
        assertTrue(ReviewStage.current(context));
        ReferenceStage.verifyPublication(reopened, id, passed.get(5));
        assertTrue(LessonsStage.matchesAudit(context));
        assertTrue(new LessonBook(home).inspect(reopened.store(), id, 2).indexed());
    }
}
