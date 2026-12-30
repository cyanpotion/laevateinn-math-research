package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class StudioExplicitLimitsJourneyTest {
    @TempDir Path home;
    private Path profile;
    private String paper;
    private final List<String> dispatched = new ArrayList<>();

    @ParameterizedTest
    @CsvSource({"2, BLOCKED, 2", "4, LIMIT, 3"})
    @Timeout(90)
    void oldPaperKeepsBothLimitsAcrossReopenHandoffAndAutomaticRetry(int budget, Status stop, int spent)
            throws Exception {
        profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the single vertex case.");
        var roster = SyntheticAccounts.open(profile);
        UUID original = roster.add("甲"), backup = roster.add("乙");
        roster.login(original);
        roster.login(backup);
        roster.disconnect();

        // The old two-line schedule is still a valid, explicit choice for this paper.
        StudioSchedule.load(profile).save(profile, "并行论文=1\n每步轮次=3\n");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        paper = book.startReviewed(card, "", StudioSchedule.load(profile).attempts(), Notebook.Harness.DIRECT).id();
        var meter = new StudioBudget(profile);
        String cap = "本篇累计请求=" + budget;
        meter.save(paper, meter.template(paper).replace("本篇累计请求=不限", cap));

        ResearchRun stopped;
        try (var room = reopen(original)) {
            stopped = delegate(room, null, budget);
            assertEquals(Status.BLOCKED, stopped.status(), stopped.gaps()::toString);
            assertEquals(Action.INTERRUPT, StudioHandoff.researchStop(stopped));
            assertEquals(1, stopped.used());
            assertEquals(1, dispatched.size());
            SyntheticAccounts.open(profile).markUsageLimited(original);
            assertTrue(room.advisor.refreshUsagePause());
            room.advisor.moveAccount(backup, 0);
        }

        // New papers are now unlimited. Reopening alone must not transfer or dispatch anything.
        StudioSchedule.load(profile).save(profile, StudioSchedule.INITIAL.template());
        assertEquals(ResearchRun.UNLIMITED, StudioSchedule.load(profile).attempts());
        var before = BudgetLog.load(profile).receipts();
        assertEquals(1, before.size());
        assertEquals(Outcome.FAILED, before.getFirst().usage().outcome());
        ResearchRun after;
        try (var room = reopen(backup)) {
            assertEquals(stopped, room.run);
            assertEquals(original, room.consent.binding(paper));
            assertEquals(3, room.run.groupLimit());
            assertEquals(1, dispatched.size());
            after = delegate(room, original, budget);
            assertEquals(backup, room.consent.binding(paper));
        }
        assertEquals(stop, after.status(), after.gaps()::toString);
        assertEquals(1, after.step());
        assertEquals(1, after.group());
        assertEquals(3, after.limit());
        assertEquals(3, after.groupLimit());
        assertEquals(spent, after.used());
        assertNull(after.pending());
        int prefix = stopped.history().size();
        assertEquals(stopped.history(), after.history().subList(0, prefix));
        assertEquals(List.of(Action.RECOVER, Action.DISPATCH, Action.RETRY, Action.DISPATCH,
                        stop == Status.BLOCKED ? Action.REJECT : Action.RETRY),
                after.history().stream().skip(prefix).map(ResearchRun.Event::action).toList());
        if (stop == Status.BLOCKED) assertTrue(after.gaps().stream().anyMatch(g -> g.contains("预算")));

        assertEquals(after, new Notebook(home, profile).run(paper).orElseThrow());
        var usage = new StudioBudget(profile).preview(paper).paper();
        assertEquals(budget, usage.limits().requests());
        assertEquals(spent, usage.requests());
        assertEquals(0, usage.concurrent());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(before, receipts.subList(0, 1));
        assertEquals(spent, receipts.size());
        assertEquals(dispatched, receipts.stream().map(row -> row.request().requestId()).toList());
        assertEquals(spent, dispatched.stream().distinct().count());
        for (int i = 0; i < receipts.size(); i++) {
            var row = receipts.get(i);
            assertEquals(paper, row.request().paper());
            assertEquals(i == 0 ? original : backup, row.request().owner().registration());
            if (i > 0) assertEquals(Outcome.COMPLETED, row.usage().outcome());
        }
    }

    private ResearchSession reopen(UUID owner) throws IOException {
        var advisor = SyntheticAdvisor.remembered(home, profile, 0);
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        assertTrue(advisor.followPriority());
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(StudioConsent.previewAccount(advisor.profiles()),
                List.of(new Model("chosen", "Fixture", List.of("high"))));
        advisor.select("chosen", "high");
        room.openQueued(paper);
        return room;
    }

    private ResearchRun delegate(ResearchSession room, UUID prior, int budget) throws Exception {
        var checkpoint = room.run;
        var revision = Stage.revisionOf(room.notebook, paper);
        try (var channel = new StudioChannel(room, paper, profile, 70, 1, routes(prior == null));
             var pilot = new ResearchPilot(room.notebook, home, profile, 1, Map.of(1, new OpeningStage()), e -> {})) {
            var preview = room.authorizationText(checkpoint, 70, channel);
            int used = prior == null ? 0 : 1;
            assertTrue(preview.contains("第 1 组最多 3 轮，已用 " + used + " 轮"));
            assertTrue(preview.contains("本篇同时 0/不限 · 累计 " + used + "/" + budget + " 次"));
            var task = new AtomicReference<CompletionStage<ResearchRun>>();
            StudioConsent.Transfer start = () -> {
                var ready = prior == null ? checkpoint : room.notebook.saveRun(paper, checkpoint.recover());
                channel.approveOpening(ready, revision);
                task.set(pilot.start(ready, 70, revision, channel));
            };
            if (prior == null) {
                room.editor = (title, initial, accept) -> accept.accept(initial);
                room.consent.request(room, paper, "自动研究", preview, approved -> start.start());
            } else {
                var target = StudioConsent.previewAccount(room.advisor.profiles());
                room.consent.handoff(paper, prior, target, room.advisor::profiles, start);
            }
            return task.get().toCompletableFuture().get(45, TimeUnit.SECONDS);
        }
    }

    private ResearchRoutes routes(boolean interrupt) {
        return new ResearchRoutes(List.of(new ResearchProvider() {
            @Override public String id() { return "synthetic"; }
            @Override public String label() { return "Fixture"; }
            @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
            @Override public Session open(Request request) {
                return new Session() {
                    @Override public Result execute(Control control) throws IOException {
                        control.check();
                        assertTrue(request.search());
                        assertFalse(request.independent());
                        dispatched.add(request.id().toString());
                        assertTrue(dispatched.size() <= 3, "Exceeded the paper's original round limit");
                        if (interrupt) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
                        return new Result("""
                                {"status":"INCOMPLETE","summary":"仍需补证。","quote":"仍需补证。",
                                 "gaps":["核对单顶点情形。"],"data":{}}
                                """, List.of("https://example.test/trees"), 17, 4);
                    }
                    @Override public void close() { }
                };
            }
        }));
    }
}
