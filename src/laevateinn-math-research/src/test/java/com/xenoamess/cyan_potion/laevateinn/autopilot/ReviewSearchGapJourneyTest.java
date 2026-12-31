package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.automaticReviewer;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(150)
class ReviewSearchGapJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String FIRST = "A tree is connected by definition.";
    private static final String SECOND = "A singleton tree has no edges.";
    private static final String FIELD = "基础·数学正确性";
    private static final String OLD_REASON = "首轮只核对了图的连通定义。";
    private static final String DIFFERENCE = FIELD + "　上轮原分 2，本轮原分 3。";
    private static final String INSTRUCTION = "另核对孤立顶点的适用范围。";
    @TempDir Path home;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyANewInstructionBetweenGroupsBreaksThePairAfterASearchGap(boolean instructed) throws Exception {
        review(false, instructed);
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void consecutiveSearchGapsLeaveOnlyTwoAdoptedSheetsAndAdvanceToCitationReview() throws Exception {
        review(true, false);
    }

    private void review(boolean compile, boolean instructed) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        int limit = compile ? 4 : 2;
        int expectedReaders = compile ? 4 : 3;
        var id = book.start(book.topics().add("Trees", "How many edges has a singleton tree?").id(), "", limit).id();
        if (compile) book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND);
        else book.saveDraft(id, "Trees", FIRST + "\n" + SECOND);
        // An imported step-four skip keeps this review independent of any Lean installation.
        var run = ResearchRun.start(id, 4, limit);
        for (int i = 0; i < limit; i++) {
            run = run.dispatch("earlier", "previous");
            run = run.finish(run.pending().id(), StepReport.unverified("earlier", "无本机证明记录"));
        }
        var ready = book.saveRun(id, LegacySkip.skip(run));
        var revision = Stage.revisionOf(book, id);
        var readers = new ArrayList<UUID>();
        var writers = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(5, step);
                var prompt = message.instructions() + "\n" + message.input();
                ObjectNode data;
                if (independent) {
                    assertTrue(search);
                    assertFalse(prompt.contains(OLD_REASON) || prompt.contains(DIFFERENCE));
                    for (var earlier : readers) assertFalse(prompt.contains(automaticReviewer(earlier.toString())));
                    readers.add(request);
                    assertTrue(readers.size() <= expectedReaders);
                    if (readers.size() > 1 && readers.size() < expectedReaders) {
                        assertEquals(1, writers.size());
                        var issue = readers.size() == 2 ? ResearchPilot.Unavailable.Issue.NO_SOURCE
                                : ResearchPilot.Unavailable.Issue.SEARCH_PAGES_ONLY;
                        throw ResearchPilot.Unavailable.withheld(12, 7, issue);
                    }
                    boolean first = readers.size() == 1;
                    data = AuditJourneyTest.review(book, id, 1, home, profile, first ? FIRST : SECOND, false);
                    ((ObjectNode) data.required("scores").required(FIELD)).put("score", first ? 2 : 3)
                            .put("reason", first ? OLD_REASON : "复核了单顶点的边数。");
                } else {
                    writers.add(request);
                    assertEquals(writers.size() == 1 ? 1 : expectedReaders, readers.size());
                    assertTrue(writers.size() <= 2);
                    data = AuditJourneyTest.respond(SECOND, false);
                    if (writers.size() == 2 && instructed) {
                        assertTrue(prompt.contains(INSTRUCTION));
                        assertFalse(prompt.contains(DIFFERENCE) || prompt.contains(OLD_REASON));
                        assertFalse(prompt.contains("previous=" + automaticReviewer(readers.getFirst().toString())));
                    } else if (writers.size() == 2) {
                        String previous = automaticReviewer(readers.getFirst().toString());
                        assertTrue(prompt.contains("previous=" + previous),
                                "The next coordinator must receive the previous accepted review ID");
                        assertTrue(prompt.contains(DIFFERENCE) && prompt.contains(OLD_REASON));
                        data.putObject("adjudication").put("previous", previous).putObject("differences")
                                .putObject(FIELD).put("previous", 2).put("current", 2).put("excerpt", FIRST)
                                .put("reason", "两轮核对同一定义，现有论证均未达到更高分档。");
                    }
                }
                return """
                        {"status":"COMPLETE","summary":"本轮核对已完成。","quote":"核对已完成","gaps":[],"data":%s}
                        """.formatted(data).strip();
            }
        };
        var boundary = new Stage() {
            ResearchPilot pilot;
            @Override public String format(boolean independent) { return ""; }
            @Override public String context(Context context) throws IOException {
                pilot.change(id, ResearchRun::pause);
                return "";
            }
            @Override public Evidence apply(Context context, Answer author, Answer blind) {
                throw new AssertionError("Unexpected step-six request");
            }
        };
        ResearchRun done;
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(5, new ReviewStage(), 6, boundary), ignored -> {})) {
            boundary.pilot = pilot;
            done = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
            if (!compile) {
                assertEquals(ResearchRun.Status.LIMIT, done.status());
                assertTrue(ResearchPilot.missingSourceRetry(done.history().getLast()));
                if (instructed) pilot.instruct(id, INSTRUCTION);
                var next = pilot.change(id, r -> r.extend(1));
                done = pilot.start(next, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
            }
        }
        assertEquals(expectedReaders, readers.size());
        assertEquals(2, writers.size());
        var reopened = new Notebook(home, profile);
        assertEquals(done, reopened.run(id).orElseThrow());
        var attempts = done.history().stream().filter(e -> e.step() == 5 && e.report() != null).toList();
        assertEquals(expectedReaders, attempts.size());
        for (int i = 0; i < attempts.size(); i++) {
            var event = attempts.get(i);
            var calls = event.attempt().calls();
            assertEquals(readers.get(i), calls.independent());
            String reviewer = automaticReviewer(calls.independent().toString());
            var archived = reopened.store().readCommittedEvidence(id, "research/reviews/" + reviewer + ".json");
            if (i > 0 && i < attempts.size() - 1) {
                assertTrue(ResearchPilot.missingSourceRetry(event));
                assertTrue(event.report().receipts().isEmpty());
                assertFalse(writers.contains(calls.coordinator()));
                assertTrue(archived.isEmpty());
                continue;
            }
            assertEquals(i == 0 ? writers.getFirst() : writers.getLast(), calls.coordinator());
            assertEquals(List.of(reviewer), event.report().receipts().stream().filter(r -> r.check() == Check.REVIEW)
                    .map(StepReport.Receipt::source).toList());
            var row = JSON.readTree(archived.orElseThrow());
            assertEquals(reviewer, row.required("reviewer").asText());
            assertTrue(row.required("scores").asText().lines().anyMatch((FIELD + (i == 0 ? "=2" : "=3"))::equals));
            var decision = ReviewAdjudication.read(row.required("issues").asText());
            if (i == 0 || instructed) assertNull(decision);
            else assertEquals(automaticReviewer(readers.getFirst().toString()), decision.previous());
        }
        var last = attempts.getLast().report();
        assertEquals(instructed ? List.of() : List.of(StepReport.ADJUDICATION), last.receipts().stream()
                .filter(r -> r.check() == Check.EQUAL_REVIEWS).map(StepReport.Receipt::source).toList());
        assertEquals(!instructed, ReviewDesk.report(reopened, id, 1, home, profile).contains("原分不同，主笔已逐项复核"));
        if (compile) {
            assertEquals(6, done.step(), done.gaps()::toString);
            assertEquals(ResearchRun.Status.PAUSED, done.status());
            assertTrue(ReviewStage.current(new Stage.Context(reopened, home, profile, done, 1, 70, revision)));
        } else if (!instructed) {
            assertEquals(5, done.step());
            assertTrue(last.localGaps().contains("缺少本版正式编译记录，请先核对并重编。"));
            assertFalse(done.gaps().contains("须在两次独立轮次分别提交审稿记录"));
        }
    }
}
