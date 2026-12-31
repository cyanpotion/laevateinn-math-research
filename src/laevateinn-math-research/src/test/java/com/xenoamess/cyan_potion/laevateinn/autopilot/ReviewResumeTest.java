package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint.Sheet;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.automaticReviewer;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Each approval opens a new pilot, channel and notebook. The channel uses synthetic model replies. */
@Timeout(120)
final class ReviewResumeTest {
    private enum Scenario { SAME, RESUMED, REJECTED, RATE_LIMIT, SECOND_BUDGET_STOP, NOT_SENT, EDITION, INSTRUCTION, RULES, ACCOUNT, MODEL, OTHER_FAILURE }
    private static final String EXPLANATION = "There is no pair of distinct vertices.";
    private static final String BODY = AuditJourneyTest.SECOND + "\n" + EXPLANATION;
    private static final String FIRST = "首审核对唯一顶点没有邻边。";
    private static final String FRESH = "新审核对没有两个不同顶点可形成边。";
    private static final List<String> SOURCES = List.of("https://example.test/trees");
    @TempDir Path home;
    private Path profile;
    private String id;
    private String model = "reader";
    private final List<UUID> readers = new ArrayList<>();
    private final List<UUID> writers = new ArrayList<>();
    private final List<UUID> cleared = new ArrayList<>();
    private final List<String> inputs = new ArrayList<>();
    private final List<String> opinions = new ArrayList<>();
    private final String response = complete(AuditJourneyTest.respond(EXPLANATION, false));

    private static String complete(ObjectNode data) {
        var reply = JsonNodeFactory.instance.objectNode().put("status", "COMPLETE")
                .put("summary", "本轮核对已完成。").put("quote", "核对已完成");
        reply.putArray("gaps");
        reply.set("data", data);
        return reply.toString();
    }

    private ResearchRun delegate(String owner, Unavailable stop) throws Exception {
        return delegate(owner, stop, SOURCES);
    }

    private ResearchRun delegate(String owner, Unavailable stop, List<String> sources) throws Exception {
        var book = new Notebook(home, profile);
        var ready = book.run(id).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String reviewModel() { return model; }

            @Override public Optional<Sheet> loadReview(String basis, UUID request) throws IOException {
                var loaded = ReviewCheckpoint.load(profile, id, owner, "DIRECT", basis, request);
                loaded.ifPresent(sheet -> assertEquals(sources, sheet.sources()));
                return loaded;
            }

            @Override public void saveReview(String basis, Sheet sheet) throws IOException {
                assertEquals(sources, sheet.sources());
                ReviewCheckpoint.save(profile, id, owner, "DIRECT", basis, sheet);
            }

            @Override public void clearReview(String basis, UUID request) throws IOException {
                assertTrue(ReviewCheckpoint.clear(profile, id, owner, "DIRECT", basis, request));
                assertTrue(loadReview(basis, request).isEmpty());
                cleared.add(request);
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Unexpected request outside the two review roles");
            }

            @Override public Response reviewObserved(UUID request, Message message, int step, ReviewMaterials review)
                    throws IOException {
                assertEquals(5, step);
                assertEquals(revision, review.revision());
                assertEquals(book.run(id).orElseThrow().pending().calls().independent(), request);
                assertFalse(message.input().contains(FIRST));
                assertFalse(message.instructions().contains("本次独立报告已有网页检索记录"));
                readers.add(request);
                int edition = book.store().open(id).versions().size();
                var data = AuditJourneyTest.review(book, id, edition, home, profile, AuditJourneyTest.SECOND, false)
                        .put("review", readers.size() == 1 ? FIRST : FRESH);
                opinions.add(complete(data));
                return new Response(opinions.getLast(), sources);
            }

            @Override public Response coordinateReview(UUID request, Message message, boolean search, int step,
                                                        String current, ReviewMaterials review) throws IOException {
                assertEquals(5, step);
                assertEquals(revision, current);
                assertEquals(book.run(id).orElseThrow().pending().calls().coordinator(), request);
                for (String note : List.of("本次独立报告已有网页检索记录", "仍须核对报告内容", "历史中的检索失败不适用于这份报告"))
                    assertEquals(!sources.isEmpty(), message.instructions().contains(note), note);
                writers.add(request);
                inputs.add(message.input());
                if (stop != null) throw stop;
                return new Response(response, List.of());
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> {})) {
            return pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
    }

    private void recover(ResearchRun blocked) throws IOException {
        var book = new Notebook(home, profile);
        assertEquals(blocked, book.run(id).orElseThrow());
        assertEquals(Status.BLOCKED, blocked.status());
        assertEquals(Action.INTERRUPT, blocked.history().getLast().action());
        assertNull(blocked.pending());
        assertFalse(Files.exists(book.store().open(id).directory().resolve("research/reviews")));
        var next = blocked.recover();
        book.saveRun(id, next.status() == Status.LIMIT ? next.extend() : next);
    }

    private void start(int limit) throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Count the edges of a singleton.").id(), "", limit).id();
        book.saveDraft(id, 0, "Trees", BODY);
        book.saveRun(id, ResearchRun.start(id, 5, limit).instruct("boundary", "核对单点树。"));
    }

    @Test void aReaderReplyAloneDoesNotProveAWebSearch() throws Exception {
        start(1);
        // A synthetic channel can supply a valid scorecard without any recorded pages.
        delegate(UUID.randomUUID().toString(), Unavailable.accepted(Unavailable.Issue.INCOMPLETE), List.of());
        assertEquals(1, writers.size());
    }

    @ParameterizedTest @EnumSource(Scenario.class)
    void onlyAnEligibleInterruptionCanFinishWithTheOriginalIndependentSheet(Scenario scenario) throws Exception {
        start(scenario == Scenario.SECOND_BUDGET_STOP ? 1 : 2);
        var book = new Notebook(home, profile);
        String owner = UUID.randomUUID().toString();
        recover(delegate(owner, switch (scenario) {
            case OTHER_FAILURE -> Unavailable.accepted(Unavailable.Issue.INCOMPLETE);
            case REJECTED -> Unavailable.rejected(Unavailable.Issue.UNKNOWN);
            case RATE_LIMIT -> Unavailable.rateLimited(ResearchPilot.Delivery.REJECTED);
            default -> Unavailable.budget();
        }));
        assertEquals(1, readers.size());
        assertTrue(inputs.getFirst().contains(FIRST));
        UUID original = readers.getFirst();
        switch (scenario) {
            case SECOND_BUDGET_STOP -> {
                var before = book.run(id).orElseThrow().gaps();
                var stopped = delegate(owner, Unavailable.budget(ResearchPilot.Delivery.ACCEPTED));
                assertTrue(before.contains(ResearchPilot.budgetGap(List.of())));
                assertEquals(ResearchPilot.budgetGap(before), stopped.gaps().getLast());
                assertFalse(before.contains(stopped.gaps().getLast()));
                recover(stopped);
            }
            case NOT_SENT -> {
                var refused = delegate(owner, Unavailable.budget());
                assertEquals(Status.BLOCKED, refused.status());
                assertEquals(Action.REJECT, refused.history().getLast().action());
                assertEquals(1, refused.used());
                assertEquals(List.of(original), readers);
                assertTrue(cleared.isEmpty());
                assertEquals(refused, new Notebook(home, profile).run(id).orElseThrow());
                assertEquals(2, inputs.size());
                assertTrue(inputs.getLast().contains(FIRST));
                return;
            }
            case EDITION -> book.saveDraft(id, 1, "Trees", BODY + "\nWe use simple graphs.");
            case RESUMED -> {
                var paused = book.saveRun(id, book.run(id).orElseThrow().pause());
                assertEquals(Status.PAUSED, paused.status());
                book.saveRun(id, paused.resume());
            }
            case INSTRUCTION -> book.saveRun(id, book.run(id).orElseThrow().instruct("edit", "核对无自环约定。"));
            case RULES -> Files.writeString(home.resolve("math_research_public/docs/research/ITERATION_PROTOCOL.md"),
                    "\nRecheck all boundary cases.\n", StandardOpenOption.APPEND);
            case ACCOUNT -> owner = UUID.randomUUID().toString();
            case MODEL -> model = "replacement";
            default -> { }
        }
        var finished = delegate(owner, null);
        var reopened = new Notebook(home, profile);
        assertEquals(finished, reopened.run(id).orElseThrow());
        assertEquals(Status.LIMIT, finished.status(), finished.gaps()::toString);
        boolean reused = switch (scenario) {
            case SAME, RESUMED, REJECTED, RATE_LIMIT, SECOND_BUDGET_STOP -> true;
            default -> false;
        };
        assertEquals(reused ? 1 : 2, readers.size());
        assertEquals(reused ? List.of(original) : List.of(), cleared);
        assertEquals(scenario == Scenario.SECOND_BUDGET_STOP ? 3 : 2, writers.size());
        assertEquals(writers.size(), writers.stream().distinct().count());
        assertEquals(reused, inputs.getLast().contains(FIRST));
        assertEquals(!reused, inputs.getLast().contains(FRESH));
        var last = finished.history().getLast();
        assertEquals(Action.RETRY, last.action());
        assertEquals(reused ? original : null, last.instructionReceipt().resumedReview());
        var sheets = last.report().receipts().stream().filter(r -> r.check() == Check.REVIEW).toList();
        assertEquals(1, sheets.size());
        String reviewer = automaticReviewer(readers.getLast().toString());
        assertEquals(reviewer, sheets.getFirst().source());
        assertEquals(reused, reviewer.equals(automaticReviewer(original.toString())));
        assertTrue(ReviewStageArchive.matchesDecision(reopened, id, profile, reviewer,
                automaticReviewer(writers.getLast().toString()), hash(opinions.getLast().getBytes(UTF_8)),
                hash(response.getBytes(UTF_8))));
        assertFalse(last.report().receipts().stream().anyMatch(r -> r.check() == Check.EQUAL_REVIEWS));
        assertTrue(finished.canContinueVerification());
    }
}
