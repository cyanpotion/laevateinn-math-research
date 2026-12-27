package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Reopen the durable reservation at the transport boundary, before either role answers. */
class ReviewReservedIdsTest {
    @TempDir Path home;

    @Test void reviewUsesBothReservedIdsAndInitialAuditOnlyUsesItsCoordinator() throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges does a singleton have?").id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", AuditJourneyTest.SECOND);
        String revision = Stage.revisionOf(book, id);
        String review = ReviewMalformedReplyTest.review(book, id, home, profile, true);
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage());
        var reservations = new ArrayList<ResearchRun.CallIds>();
        var sent = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var run = new Notebook(home, profile).run(id).orElseThrow();
                assertEquals(ResearchRun.Status.PENDING, run.status());
                var reservation = run.history().getLast();
                assertEquals(ResearchRun.Action.DISPATCH, reservation.action());
                assertEquals(step, reservation.step());
                assertEquals(reservation.attempt(), run.pending());
                var calls = reservation.attempt().calls();
                assertNotNull(calls);
                assertEquals(independent ? calls.independent() : calls.coordinator(), request);
                reservations.add(calls);
                sent.add(request);
                if (independent) return review;
                // Stop after observing the outgoing ID. Neither round should advance on a missing reply.
                throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.INCOMPLETE);
            }
        };
        var state = book.saveRun(id, ResearchRun.start(id, 5, 1).instruct("boundary", "核对单点树。"));
        for (int step : List.of(5, 6)) {
            // An explicit skip bypasses supplementary review so step six starts with the initial audit.
            if (step == 6) state = book.saveRun(id, state.recover().skip());
            assertEquals(step, state.step());
            ResearchRun stopped;
            try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
                stopped = pilot.start(state, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            }
            assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
            book = new Notebook(home, profile);
            state = book.run(id).orElseThrow();
            assertEquals(stopped, state);
        }
        var attempts = state.history().stream().filter(e -> e.action() == ResearchRun.Action.DISPATCH)
                .map(e -> e.attempt().calls()).toList();
        assertEquals(2, attempts.size());
        var reviewIds = attempts.getFirst();
        var auditIds = attempts.getLast();
        assertEquals(List.of(reviewIds, reviewIds, auditIds), reservations);
        assertEquals(4, List.of(reviewIds.independent(), reviewIds.coordinator(),
                auditIds.independent(), auditIds.coordinator()).stream().distinct().count());
        assertEquals(List.of(reviewIds.independent(), reviewIds.coordinator(), auditIds.coordinator()), sent);
    }
}
