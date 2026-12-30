package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.ideas.IdeaDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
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
import java.util.Set;
import java.util.UUID;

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

    private record Example(String paper, UUID page, UUID evidence) {}

    private Example tree() throws IOException {
        var card = book.topics().add("Longest paths", "Must two longest paths in a tree share an edge?");
        String id = book.start(card.id(), "stable", 1).id();
        book.saveDraft(id, "Longest paths", "Compare two longest paths in a tree.");
        var ideas = new ConjectureBook(profile, book.store());
        String statement = IdeaDesk.template(book, id, 1, home, profile)
                .replace("陈述=", "陈述=任意两条最长路径都有公共边").replace("条件=", "条件=有边的有限树");
        assertTrue(IdeaDesk.save(book, id, 1, home, profile, statement).contains("手录猜想已保存"));
        var page = ideas.pages().getLast().id();
        String example = IdeaDesk.template(book, id, 1, home, profile)
                .replace("操作=猜想", "操作=反例").replace("猜想号=", "猜想号=" + page)
                .replace("对象=", "对象=四叶星形树").replace("假设核对=", "假设核对=连通无圈且有四条边")
                .replace("违反结论=", "违反结论=两条直径没有公共边").replace("复验=", "复验=AOB 与 COD 均长 2");
        assertTrue(IdeaDesk.save(book, id, 1, home, profile, example).contains("手录证据已保存"));
        return new Example(id, page, ideas.inspect(page).page().history().getLast().id());
    }

    private void decide(Example example, String decision) throws IOException {
        String form = IdeaDesk.template(book, example.paper(), 1, home, profile)
                .replace("操作=猜想", "操作=复核").replace("猜想号=", "猜想号=" + example.page())
                .replace("证据号=", "证据号=" + example.evidence()).replace("决定=", "决定=" + decision)
                .replace("理由=", "理由=已逐边核对两条路径的交集");
        String result = IdeaDesk.save(book, example.paper(), 1, home, profile, form);
        assertTrue(result.contains("人工复核已记录"), result);
    }

    @Test void aReviewedCounterexampleNeedsAnExplicitGoalDecisionAndCompletionOnlyAddsTheBalance() throws Exception {
        var example = tree();
        String id = example.paper();
        decide(example, "采纳");
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        var paused = book.saveRun(id, book.run(id).orElseThrow().pause());
        var ideas = new ConjectureBook(profile, book.store());
        var history = ideas.pages();
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "career", "career_review", "career_review_back");
            assertEquals(0, room.career.affection());
            press(room, "career_review");
            assertTrue(room.state().toString().contains("career_review_done"));
            assertFalse(room.state().toString().contains("四叶星形树"));
            press(room, "career_review_done", "room", "story");
            assertEquals(0.25, room.state().path("story").path("affection").asDouble());
            assertEquals(0, room.state().path("story").path("papers").asInt());
        }
        assertEquals(history, ideas.pages());
        assertEquals(paused, book.run(id).orElseThrow());
        String receipt = Files.readString(profile.resolve("career/failure-reviews.json"));
        for (String text : List.of("四叶星形树", "最长路径", "AOB", "Longest paths", example.evidence().toString()))
            assertFalse(receipt.contains(text));
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "career");
            assertEquals(0.25, room.career.affection());
            assertFalse(room.state().toString().contains("career_review"));
        }
        var run = paused.resume();
        for (int step = 1; step <= 7; step++) {
            run = run.dispatch("opening", "offline");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified("opening", "Unverified")));
        }
        book.saveRun(id, run);
        var finished = career.refresh(book);
        assertEquals(1, finished.completed());
        assertEquals(1, finished.affection());
    }

    @Test void pendingReopenedRejectedAndConflictingFindingsCannotConfirmAnOldReview() throws Exception {
        var example = tree();
        String id = example.paper();
        book.saveRun(id, book.run(id).orElseThrow().stop());
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        decide(example, "采纳");
        var page = new StudioCareer(profile);
        page.refresh(book);
        assertFalse(page.review(book, "career_review"));
        decide(example, "重查");
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        decide(example, "采纳");
        assertThrows(IOException.class, () -> page.review(book, "career_review_done"));
        decide(example, "否决");
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        decide(example, "采纳");
        var ideas = new ConjectureBook(profile, book.store());
        var source = ideas.source(id, 1, "猜想簿手录", "");
        var proof = ideas.append(example.page(), new ConjectureBook.PaperProof(source, "待查", "条件", "依据"));
        ideas.append(example.page(), new ConjectureBook.Review(proof.id(), ConjectureBook.Decision.ACCEPT, "玩家", "冲突"));
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        assertEquals(0, career.refresh(book).affection());
    }

    @Test void resumedOrRevisedResearchCannotUseAnOldCounterexampleReceipt() throws Exception {
        var example = tree();
        decide(example, "采纳");
        String id = example.paper();
        var paused = book.saveRun(id, book.run(id).orElseThrow().pause());
        var choice = career.snapshot(book, InstantSource.system()).pendingReviews().getFirst();
        book.saveRun(id, paused.resume());
        assertThrows(IOException.class, () -> career.confirmReview(book, choice));
        book.saveDraft(id, "Another version", "Two paths can have disjoint edge sets.");
        book.saveRun(id, book.run(id).orElseThrow().pause());
        assertThrows(IOException.class, () -> career.confirmReview(book, choice));
        assertTrue(career.snapshot(book, InstantSource.system()).pendingReviews().isEmpty());
        assertEquals(0, career.refresh(book).affection());
    }

    @Test void onlyExplicitJointReviewReachesTheNotebookAndSurvivesRestart() throws Exception {
        var first = collide(start(4));
        book.saveRun(first.id(), first.abandon());
        var second = collide(start(5));
        book.saveRun(second.id(), second.abandon());
        var before = career.refresh(book);
        assertEquals(0, before.affection());
        assertEquals(Set.of(Career.Achievement.MANUAL_TOPIC, Career.Achievement.FIRST_PROJECT), before.achievements());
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
        assertEquals(before.unlockedAt(), summary.unlockedAt());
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
