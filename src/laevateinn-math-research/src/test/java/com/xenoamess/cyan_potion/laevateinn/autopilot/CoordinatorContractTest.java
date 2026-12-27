package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** An accepted coordinator envelope can still prevent archival of a valid independent review. */
final class CoordinatorContractTest {
    @TempDir Path home;

    private static String coordinator(String impact) {
        var reply = JsonNodeFactory.instance.objectNode().put("status", "COMPLETE")
                .put("summary", "本轮协调核对已完成。").put("quote", "本轮协调核对已完成。");
        reply.putArray("gaps");
        reply.putObject("data").put("excerpt", AuditJourneyTest.SECOND).put("impact", impact)
                .put("clear", true).putNull("replacement").putArray("resolutions");
        return reply.toString();
    }

    @Test void oneExtraImpactCharacterPreventsArchivalAfterBothCallsComplete() throws Exception {
        AuditJourneyTest.copyRules(home, 4);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges does a singleton have?").id(), "", 2).id();
        book.saveDraft(id, 0, "Trees", AuditJourneyTest.SECOND);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 5, 2).instruct("boundary", "核对单点树的边数。"));
        String blind = ReviewMalformedReplyTest.review(book, id, home, profile, true);
        String impact = "核对单点树边数。".repeat(256);
        assertEquals(2048, impact.length());
        String oversized = coordinator(impact + "。");
        assertEquals(2049, StageReply.parse(oversized).data().path("impact").textValue().length());

        var owner = UUID.randomUUID();
        var meter = new ResearchBudget(BudgetLog.UNLIMITED);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var entry = BudgetLog.request(owner, id, step, independent, "synthetic", request);
                meter.bind(id, entry.owner());
                try (var permit = meter.begin(entry)) {
                    assertTrue(permit.finish(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 10, 5)));
                }
                if (independent) return blind;
                assertTrue(message.instructions().lines().anyMatch(line -> line.contains("impact")
                        && line.contains("2048")), "The coordinator must see the impact limit before answering");
                return meter.checkpoint().size() == 2 ? oversized : coordinator(impact);
            }
        };

        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            var blocked = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            var billed = meter.checkpoint();
            assertEquals(List.of("independent", "coordinator"), billed.stream().map(r -> r.request().role()).toList());
            assertTrue(billed.stream().allMatch(r -> r.usage().outcome() == ResearchBudget.Outcome.COMPLETED));
            assertEquals(ResearchRun.Status.BLOCKED, blocked.status());
            assertEquals(1, blocked.used());
            var report = blocked.history().getLast().report();
            assertNotNull(report);
            assertFalse(report.localGaps().isEmpty());
            assertTrue(report.receipts().isEmpty());
            assertFalse(Files.exists(profile.resolve("reviews")));

            var resumed = book.saveRun(id, blocked.recover());
            var result = pilot.start(resumed, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(4, meter.checkpoint().size());
            var receipt = result.history().getLast().report().receipts().stream()
                    .filter(r -> r.check() == StepReport.Check.REVIEW).findFirst().orElseThrow();
            assertTrue(book.store().readCommittedEvidence(id, receipt.location(), 1024 * 1024).isPresent());
        }
    }
}
