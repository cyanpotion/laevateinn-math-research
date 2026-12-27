package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioCareerReviewTest {
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private Career career;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("player");
        book = new Notebook(home, profile);
        career = new Career(profile);
    }

    private String start(int n) throws IOException {
        var card = book.topics().add("Private topic " + n, "Is a path unique in a tree of order " + n + "?");
        return book.start(card.id(), "stable", 1).id();
    }

    // Exercise actual opening archive, hash verification and Git receipts with an offline answer.
    private ResearchRun collide(String id) throws Exception {
        String revision = Stage.revisionOf(book, id);
        var pending = book.saveRun(id, book.run(id).orElseThrow().dispatch(revision, "rules"));
        var context = new Stage.Context(book, home, profile, pending, 0, 70, revision);
        var data = JSON.createObjectNode().put("channels", "期刊网站").put("terms", "tree")
                .put("limits", "仅检索英文");
        data.putArray("prior").addObject().put("reference", "A. Example, Trees (2025)")
                .put("url", "https://example.org/trees").put("locator", "Theorem 1")
                .put("assumptions", "简单树").put("result", "两点间有唯一路径")
                .put("comparison", "覆盖全部有限树").put("relation", "covered");
        var answer = new Stage.Answer(data, "private-request", true, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.COLLISION, List.of("https://example.org/trees"));
        var evidence = new OpeningStage().apply(context, answer, null);
        assertEquals(1, evidence.receipts().size(), evidence.gaps().toString());
        String quote = "前作覆盖全部有限树。";
        var report = new StepReport(revision, quote + "private reply", StepReport.Meaning.COLLISION,
                quote, List.of(), evidence.receipts());
        var run = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(ResearchRun.Status.COLLISION, run.status());
        return run;
    }

    private static void press(ResearchSession session, String... controls) {
        for (String id : controls) {
            assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    @Test void onlyExplicitJointReviewReachesTheNotebookAndSurvivesRestart() throws Exception {
        var first = collide(start(4));
        book.saveRun(first.id(), first.abandon());
        var second = collide(start(5));
        book.saveRun(second.id(), second.abandon());
        assertEquals(0, career.refresh(book).affection());
        try (var session = new ResearchSession(home, profile, false)) {
            press(session, "career", "career_review", "career_review_next", "career_review_prev", "career_review_back");
            assertEquals(0, session.career.affection());
            press(session, "career_review");
            String state = session.state().toString();
            assertTrue(state.contains("career_review_done"));
            for (String text : List.of("private-request", "private reply", "Private topic", "example.org", "Theorem 1"))
                assertFalse(state.contains(text), text);
            press(session, "career_review_done", "career_refresh", "room", "story");
            var story = session.state().path("story");
            assertEquals(0.25, story.path("affection").asDouble());
            assertEquals(0, story.path("papers").asInt());
        }
        String ledger = Files.readString(profile.resolve("career/failure-reviews.json"));
        for (String text : List.of("private-request", "private reply", "Private topic", "example.org", "Theorem 1"))
            assertFalse(ledger.contains(text), text);
        try (var session = new ResearchSession(home, profile, false)) {
            press(session, "career");
            assertEquals(0.25, session.career.affection());
            press(session, "career_review", "career_review_done");
            assertFalse(session.state().path("controls").toString().contains("career_review"));
            assertEquals(0.5, session.career.affection());
        }
        var summary = career.refresh(book);
        assertEquals(2, summary.reviewedTargets().size());
        assertTrue(summary.achievements().isEmpty());
        assertEquals(0, summary.completed());
        assertEquals(0.5, career.refresh(new Notebook(home, profile, home.resolve("other"))).affection());
        var visitor = home.resolve("visitor");
        var other = new Career(visitor).snapshot(new Notebook(home, visitor), InstantSource.system());
        assertTrue(other.pendingReviews().isEmpty());
        assertEquals(0, other.summary().affection());
    }

    @Test void aReplacedComparisonOrAnUncommittedCheckpointCannotBeConfirmed() throws Exception {
        var run = collide(start(6));
        book.saveRun(run.id(), run.abandon());
        var page = new StudioCareer(profile);
        page.refresh(book);
        assertFalse(page.review(book, "career_review"));
        String path = "research/opening/attempt-1-prior.txt";
        byte[] original = book.store().readCommittedEvidence(run.id(), path, 4 << 20).orElseThrow();
        book.store().saveEvidence(run.id(), path, new String(original, UTF_8).replace("Theorem 1", "Theorem 2").getBytes(UTF_8));
        assertThrows(IOException.class, () -> page.review(book, "career_review_done"));
        assertFalse(page.review(book, "career_review"));
        assertThrows(IllegalStateException.class, () -> page.review(book, "career_review_done"));
        book.store().saveEvidence(run.id(), path, original);
        page.refresh(book);
        assertFalse(page.review(book, "career_review"));
        var workflow = book.store().open(run.id()).directory().resolve("research/workflow/state.json");
        Files.writeString(workflow, Files.readString(workflow) + "\n");
        assertThrows(IOException.class, () -> page.review(book, "career_review_done"));
        assertEquals(0, career.refresh(book).affection());
    }

    @Test void ordinaryNotesSkipsAndAbandoningAnUnsuccessfulDerivativeAreNotJointReviews() throws Exception {
        var note = start(7);
        book.saveDraft(note, "Notes", "The prior paper covers this problem. We reviewed it together.");
        var stopped = book.run(note).orElseThrow().stop();
        book.saveRun(note, stopped);
        String id = start(8);
        var first = collide(id);
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        var derived = first.derive().dispatch("opening-" + id, "rules");
        var missing = derived.finish(derived.pending().id(), StepReport.unverified("opening-" + id, "No derivative"));
        book.saveRun(id, missing.abandon());
        var skipped = start(9);
        var run = book.run(skipped).orElseThrow().dispatch("opening-" + skipped, "rules");
        book.saveRun(skipped, run.finish(run.pending().id(), StepReport.unverified("opening-" + skipped, "Skip")).skip());
        var snapshot = career.snapshot(book, InstantSource.system());
        assertTrue(snapshot.pendingReviews().isEmpty());
        assertEquals(0, snapshot.summary().affection());
    }

    @Test void twoOpenPagesCannotDuplicateTheSameReview() throws Exception {
        var run = collide(start(10));
        book.saveRun(run.id(), run.abandon());
        var pages = List.of(new StudioCareer(profile), new StudioCareer(profile));
        for (var page : pages) {
            page.refresh(book);
            assertFalse(page.review(book, "career_review"));
        }
        for (var page : pages) assertTrue(page.review(book, "career_review_done"));
        assertEquals(0.25, career.refresh(book).affection());
        assertEquals(1, career.refresh(book).reviewedTargets().size());
    }
}
