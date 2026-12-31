package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewJourneyProgress.Round;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.automaticReviewer;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
class ReviewAdjudicationFlowTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIRST = "A tree is connected by definition.";
    private static final String SECOND = "A singleton tree has no edges.";
    private static final String BODY = FIRST + "\n" + SECOND;
    private static final String CORRECTNESS = "基础·数学正确性";
    private static final String BOUNDARY = "基础·反例与边界分析";
    private static final String ADJUDICATED = "原分不同，主笔已逐项复核";
    @TempDir Path home;
    private Path profile;
    private String id;

    private Notebook open() throws IOException {
        return new Notebook(home, profile);
    }

    private ResearchRun start(boolean compile) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        profile = home.resolve("profile");
        var book = open();
        id = book.start(book.topics().add("Trees", "How many edges has a singleton tree?").id(), "", 2).id();
        if (compile) book.saveArticle(id, 0, "Trees", BODY);
        else book.saveDraft(id, "Trees", BODY);
        // An old step-four skip keeps this review independent of any Lean installation.
        var run = ResearchRun.start(id, 4, 2);
        for (int i = 0; i < 2; i++) {
            run = run.dispatch("earlier", "previous");
            run = run.finish(run.pending().id(), StepReport.unverified("earlier", "无本机证明记录"));
        }
        return book.saveRun(id, LegacySkip.skip(run));
    }

    private ObjectNode review(Notebook book, boolean second) throws IOException {
        var data = AuditJourneyTest.review(book, id, book.store().open(id).versions().size(), home, profile,
                second ? SECOND : FIRST, false);
        data.put("review", second ? "复查单顶点的边数，未发现额外的边界情况。" : "核对了连通性定义和单顶点的适用范围。");
        var scores = data.required("scores");
        ((ObjectNode) scores.required(CORRECTNESS)).put("score", second ? 3 : 2);
        ((ObjectNode) scores.required(BOUNDARY)).put("score", second ? 2 : 4);
        return data;
    }

    private static ObjectNode coordination(String previous) {
        var data = AuditJourneyTest.respond(SECOND, false);
        if (previous != null) {
            var changes = data.putObject("adjudication").put("previous", previous).putObject("differences");
            changes.putObject(CORRECTNESS).put("previous", 2).put("current", 3).put("excerpt", FIRST)
                    .put("reason", "两轮均确认连通性成立，后轮对边界论证的评价更高。");
            changes.putObject(BOUNDARY).put("previous", 3).put("current", 3).put("excerpt", SECOND)
                    .put("reason", "两轮都仅覆盖单顶点边界，对零条边的判断相同。");
        }
        return data;
    }

    private static String complete(ObjectNode data) {
        return """
                {"status":"COMPLETE","summary":"本轮核对已完成。","quote":"核对已完成","gaps":[],"data":%s}
                """.formatted(data).strip();
    }

    private static Answer answer(ObjectNode data, UUID request, boolean blind, boolean digest) throws IOException {
        var raw = complete(data);
        var reply = StageReply.parse(raw);
        var time = Instant.EPOCH.plusSeconds(blind ? 0 : 2);
        return new Answer(reply.data(), request.toString(), blind, time, time.plusSeconds(1), blind,
                reply.meaning(), List.of(), null, digest ? hash(raw.getBytes(UTF_8)) : null);
    }

    private Context reserve(ResearchRun ready) throws IOException {
        var book = open();
        String revision = Stage.revisionOf(book, id);
        String rules = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ready.dispatch(revision, rules, ResearchRun.CallIds.random()));
        return new Context(book, home, profile, run, 1, 70, revision);
    }

    private enum Case { SAME, DIFFERENT, OPEN_ISSUE, COORDINATOR_DISAGREES, LEGACY_PREVIOUS }

    private enum Defect {
        NO_DECISION, MISSING_DIMENSION, EXTRA_DIMENSION, MISSING_REASON, WRONG_EXCERPT, WRONG_REVIEWER,
        LEGACY_CURRENT, MISSING_READER_DIGEST, MISSING_COORDINATOR_DIGEST
    }

    private static void reject(Context second, ObjectNode reader, ObjectNode main, Defect defect) throws Exception {
        var calls = second.run().pending().calls();
        var decision = (ObjectNode) main.required("adjudication");
        var changes = (ObjectNode) decision.required("differences");
        var row = (ObjectNode) changes.required(CORRECTNESS);
        switch (defect) {
            case NO_DECISION -> main.remove("adjudication");
            case MISSING_DIMENSION -> changes.remove(BOUNDARY);
            case EXTRA_DIMENSION -> changes.set("基础·研究新颖性", row.deepCopy());
            case MISSING_REASON -> row.remove("reason");
            case WRONG_EXCERPT -> row.put("excerpt", "The manuscript assumes a nonempty path.");
            case WRONG_REVIEWER -> decision.put("previous", automaticReviewer(calls.independent().toString()));
            default -> { }
        }
        var invalid = new ReviewStage().apply(second,
                answer(main, calls.coordinator(), false,
                        defect != Defect.LEGACY_CURRENT && defect != Defect.MISSING_COORDINATOR_DIGEST),
                answer(reader, calls.independent(), true,
                        defect != Defect.LEGACY_CURRENT && defect != Defect.MISSING_READER_DIGEST));
        assertFalse(invalid.gaps().isEmpty(), defect.name());
        assertTrue(invalid.receipts().isEmpty(), defect.name());
    }

    @ParameterizedTest @EnumSource(Case.class)
    void theRulingMustCoverEveryChangedMarkButMayKeepDifferentValues(Case scenario) throws Exception {
        var stage = new ReviewStage();
        var first = reserve(start(false));
        var calls = first.run().pending().calls();
        boolean bound = scenario != Case.LEGACY_PREVIOUS;
        var priorReview = review(first.notebook(), false);
        if (scenario == Case.OPEN_ISSUE) {
            priorReview.put("noAdvice", false).put("exhausted", false).withArray("issues")
                    .add("首段请说明树是有限的，以明确论证适用范围。");
        }
        var priorMain = coordination(null).put("clear", scenario != Case.OPEN_ISSUE);
        var initial = stage.apply(first, answer(priorMain, calls.coordinator(), false, bound),
                answer(priorReview, calls.independent(), true, bound));
        var prior = automaticReviewer(calls.independent().toString());
        assertTrue(initial.receipts().stream().anyMatch(r -> r.check() == Check.REVIEW && prior.equals(r.source())),
                initial.gaps()::toString);
        assertFalse(initial.receipts().stream().anyMatch(r -> r.check() == Check.EQUAL_REVIEWS));
        var report = new StepReport(first.revision(), "核对已完成", StepReport.Meaning.COMPLETE, "核对已完成",
                initial.gaps(), initial.receipts(), initial.gaps().size());
        var second = reserve(first.run().finish(first.run().pending().id(), first.currentRevision(), report));
        assertEquals(first.revision(), second.revision());
        var reader = review(second.notebook(), true);
        var main = coordination(prior);
        var next = second.run().pending().calls();
        if (scenario == Case.SAME) {
            ((ObjectNode) main.at("/adjudication/differences/" + CORRECTNESS)).put("current", 2)
                    .put("reason", "两轮都依据同一定义核对连通性，未增加可提高分档的证明。");
            // Failed attempts to fill this sheet must not displace the prior review or consume the pending one.
            for (var defect : Defect.values()) reject(second, reader, main.deepCopy(), defect);
            second.ensureCurrent();
            String location = "research/reviews/" + automaticReviewer(next.independent().toString()) + ".json";
            assertTrue(second.notebook().store().readCommittedEvidence(id, location).isEmpty());
        } else if (scenario == Case.COORDINATOR_DISAGREES) {
            main.put("clear", false).put("impact", "单点边界是否覆盖全部前提仍需核查。");
        }
        var result = stage.apply(second, answer(main, next.coordinator(), false, true),
                answer(reader, next.independent(), true, true));
        var pair = result.receipts().stream().filter(r -> r.check() == Check.EQUAL_REVIEWS).toList();
        if (scenario == Case.SAME || scenario == Case.DIFFERENT) {
            assertEquals(1, pair.size(), result.gaps()::toString);
            assertEquals(StepReport.ADJUDICATION, pair.getFirst().source());
            assertTrue(result.receipts().stream().anyMatch(r -> r.check() == Check.NO_IMPROVEMENTS));
            var latest = automaticReviewer(next.independent().toString());
            assertTrue(ReviewStageArchive.current(open(), id, 1, home, profile, latest, prior, null, null));
            if (scenario == Case.DIFFERENT) {
                var desk = ReviewDesk.report(open(), id, 1, home, profile);
                assertTrue(desk.contains(ADJUDICATED) && desk.contains(CORRECTNESS + "　裁定 2 → 3"), desk);
                assertFalse(desk.contains("裁定后同分") || desk.contains("待补同稿两轮"), desk);
            }
        } else if (scenario == Case.LEGACY_PREVIOUS) {
            assertTrue(pair.isEmpty(), result.receipts()::toString);
        } else {
            assertTrue(result.receipts().stream().anyMatch(r -> r.check() == Check.REVIEW), result.gaps()::toString);
            if (scenario == Case.OPEN_ISSUE) {
                assertTrue(ReviewStageArchive.outstanding(open(), id, profile).containsKey("1.1"));
                assertFalse(ReviewStageArchive.current(open(), id, 1, home, profile,
                        automaticReviewer(next.independent().toString()), prior, null, null));
            }
            assertFalse(result.receipts().stream().anyMatch(r -> r.check() == Check.NO_IMPROVEMENTS));
            assertFalse(result.requiresPlayer());
        }
        // Even a reviewed pair cannot substitute for the missing compilation of this draft.
        assertFalse(result.gaps().isEmpty());
        assertFalse(result.receipts().stream().anyMatch(r -> r.check() == Check.RECHECKED));
    }

    private enum Requests { DISTINCT, REUSED_COORDINATOR, CHANGED_ROLE, LEGACY_FIRST, LEGACY_SECOND }

    @ParameterizedTest @EnumSource(Requests.class)
    void identicalEvidenceNeedsTwoIndependentPairsOfBoundRequests(Requests requests) throws Exception {
        var stage = new ReviewStage();
        var first = reserve(start(false));
        var calls = first.run().pending().calls();
        var review = review(first.notebook(), false);
        var response = coordination(null);
        boolean bound = requests != Requests.LEGACY_FIRST;
        var initial = stage.apply(first, answer(response, calls.coordinator(), false, bound),
                answer(review, calls.independent(), true, bound));
        assertTrue(initial.receipts().stream().anyMatch(r -> r.check() == Check.REVIEW), initial.gaps()::toString);
        var report = new StepReport(first.revision(), "核对已完成", StepReport.Meaning.COMPLETE, "核对已完成",
                initial.gaps(), initial.receipts(), initial.gaps().size());
        var second = reserve(first.run().finish(first.run().pending().id(), first.currentRevision(), report));
        var next = second.run().pending().calls();
        var writer = switch (requests) {
            case REUSED_COORDINATOR -> calls.coordinator();
            case CHANGED_ROLE -> calls.independent();
            default -> next.coordinator();
        };
        boolean current = requests != Requests.LEGACY_SECOND;
        var result = stage.apply(second, answer(response, writer, false, current),
                answer(review, next.independent(), true, current));
        var sources = result.receipts().stream().filter(r -> r.check() == Check.EQUAL_REVIEWS)
                .map(StepReport.Receipt::source).toList();
        var expected = requests == Requests.DISTINCT ? List.of("ReviewScorer") : List.of();
        assertEquals(expected, sources, result.gaps()::toString);
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void independentRequestsCanAgreeVerbatimAndFinishWithoutAdjudication() throws Exception {
        reviewPair(start(true), 1, false);
    }

    @Test @Timeout(240)
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void anEditAfterTheFifthStepRequiresANewPairWithinTheSixthStep() throws Exception {
        var passed = reviewPair(start(true), 1, true);
        var book = open();
        book.saveArticle(id, 1, "Trees", BODY + "\nThere is no pair of distinct vertices.");
        var resumed = book.saveRun(id, passed.resume());
        var edited = new Context(book, home, profile, resumed, 2, 70, Stage.revisionOf(book, id));
        assertTrue(ReferenceStage.reviewDue(edited));
        // Two fresh reviews fill this group. They cannot also count as a citation audit.
        var checked = reviewPair(resumed, 2, true);
        assertEquals(ResearchRun.Status.LIMIT, checked.status());
        assertEquals(6, checked.step());
    }

    private ResearchRun reviewPair(ResearchRun ready, int edition, boolean changedScores) throws Exception {
        var book = open();
        var revision = Stage.revisionOf(book, id);
        boolean supplementary = ready.step() == 6;
        var requests = new ArrayList<UUID>();
        var reviewers = new ArrayList<String>();
        var replies = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(ready.step(), step);
                assertTrue(replies.size() < 4);
                assertEquals(replies.size() % 2 == 0, independent);
                requests.add(request);
                ObjectNode data;
                if (replies.size() >= 2) {
                    var prompt = message.instructions() + "\n" + message.input();
                    assertEquals(changedScores && !independent, prompt.contains(reviewers.getFirst()),
                            "Only the second coordinator should receive the prior review ID");
                }
                if (independent) {
                    reviewers.add(automaticReviewer(request.toString()));
                    data = review(book, changedScores && reviewers.size() == 2);
                } else {
                    data = coordination(changedScores && reviewers.size() == 2 ? reviewers.getFirst() : null);
                }
                if (supplementary) {
                    var role = independent ? RuleLoader.Role.INDEPENDENT : RuleLoader.Role.COORDINATOR;
                    data.put("reviewRules", RuleLoader.selected(home, profile).scoringSnapshot(5, role).digest());
                }
                String reply = complete(data);
                replies.add(reply);
                return reply;
            }
        };
        var boundary = new Stage() {
            ResearchPilot pilot;
            @Override public String format(boolean independent) { return ""; }
            @Override public String context(Context c) throws IOException {
                pilot.change(id, ResearchRun::pause);
                return "";
            }
            @Override public Evidence apply(Context c, Answer coordinator, Answer independent) {
                throw new AssertionError("Unexpected step-six request");
            }
        };
        ResearchRun done;
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, supplementary ? new ReferenceStage() : boundary);
        var progress = new ReviewJourneyProgress();
        var expectedRounds = supplementary ? List.of(new Round(6, 1, 1), new Round(6, 1, 2))
                : List.of(new Round(5, 1, 1), new Round(5, 1, 2), new Round(6, 1, 1));
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, progress::accept)) {
            boundary.pilot = pilot;
            done = progress.await(pilot.start(ready, 70, revision, channel), Duration.ofSeconds(90), expectedRounds);
        }
        assertEquals(6, done.step(), done.gaps()::toString);
        if (!supplementary) assertEquals(ResearchRun.Status.PAUSED, done.status(), done.gaps()::toString);
        assertEquals(4, replies.size());
        assertEquals(4, requests.stream().distinct().count());
        if (!changedScores) {
            assertEquals(replies.subList(0, 2), replies.subList(2, 4));
            assertNotEquals(replies.getFirst(), replies.get(1));
        }
        var reopened = open();
        assertEquals(done, reopened.run(id).orElseThrow());
        var rounds = done.history().stream().filter(e -> e.step() == ready.step() && e.report() != null).toList();
        var expected = supplementary ? ResearchRun.Action.RETRY : ResearchRun.Action.PASS;
        assertEquals(List.of(ResearchRun.Action.RETRY, expected), rounds.stream().map(ResearchRun.Event::action).toList());
        var last = rounds.getLast().report();
        assertTrue(last.gaps(5).isEmpty(), last.gaps(5)::toString);
        assertFalse(last.gaps(6).isEmpty());
        assertEquals(List.of(changedScores ? "ReviewAdjudication" : "ReviewScorer"), last.receipts().stream()
                .filter(r -> r.check() == Check.EQUAL_REVIEWS).map(StepReport.Receipt::source).toList());
        var ruling = changedScores ? ReviewAdjudication.parse(coordination(reviewers.getFirst()).required("adjudication"))
                : null;
        for (int i = 0; i < 2; i++) {
            var calls = rounds.get(i).attempt().calls();
            assertEquals(requests.subList(2 * i, 2 * i + 2), List.of(calls.independent(), calls.coordinator()));
            assertEquals(automaticReviewer(calls.independent().toString()), reviewers.get(i));
            var location = "research/reviews/" + reviewers.get(i) + ".json";
            var git = JSON.readTree(reopened.store().readCommittedEvidence(id, location).orElseThrow());
            assertEquals(edition, git.required("edition").asInt());
            assertEquals(reviewers.get(i), git.required("reviewer").asText());
            var scores = git.required("scores").asText().lines().toList();
            assertTrue(scores.contains(CORRECTNESS + (changedScores && i == 1 ? "=3" : "=2")));
            assertTrue(scores.contains(BOUNDARY + (changedScores && i == 1 ? "=2" : "=4")));
            var binding = git.required("issues").asText();
            var pair = String.join(" ", "# @review-decision/1 COMPLETE", reviewers.get(i),
                    automaticReviewer(calls.coordinator().toString()), hash(replies.get(2 * i).getBytes(UTF_8)),
                    hash(replies.get(2 * i + 1).getBytes(UTF_8)));
            assertEquals(pair, binding.lines().findFirst().orElseThrow());
            assertEquals(i == 0 ? null : ruling, ReviewAdjudication.read(binding));
        }
        var context = new Context(reopened, home, profile, done, edition, 70, revision);
        assertTrue(ReviewStage.current(context));
        var desk = ReviewDesk.report(reopened, id, edition, home, profile);
        assertEquals(changedScores, desk.contains(ADJUDICATED), desk);
        assertFalse(desk.contains("原分差异尚未逐项复核") || desk.contains("待补同稿两轮"), desk);
        if (ruling == null) {
            assertTrue(desk.contains("满足初筛"), desk);
            assertFalse(desk.contains("同版评分依据重复"), desk);
            assertFalse(ReviewDesk.excerpt(reopened, id, edition, home, profile).contains("同版评分依据重复"));
        } else {
            ruling.differences().forEach((label, item) -> {
                assertTrue(desk.contains(label + "　裁定 " + item.previous() + " → " + item.current()), desk);
                assertTrue(desk.contains(item.excerpt()) && desk.contains(item.reason()), desk);
            });
        }
        if (supplementary || !changedScores) {
            reopened.store().saveEvidence(id, "research/reviews/" + reviewers.getFirst() + ".json", new byte[]{0});
            assertFalse(ReviewStage.current(context));
            var damaged = ReviewDesk.report(reopened, id, edition, home, profile);
            assertFalse(damaged.contains(ADJUDICATED) || damaged.contains("满足初筛"), damaged);
        }
        return done;
    }
}
