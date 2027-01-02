package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.provider.PublicationUpdates;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.tracking.PublicLiteratureService;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReviewBudgetTest {
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();

    private StudioBudget configured(int room, int paper) throws IOException {
        var budget = new StudioBudget(profile);
        budget.save("one", budget.template("one").replace("全室累计请求=不限", "全室累计请求=" + room)
                .replace("本篇累计请求=不限", "本篇累计请求=" + paper));
        return budget;
    }

    private StudioBudget.Ticket begin(StudioBudget budget, String paper, int step, boolean independent)
            throws IOException {
        return budget.begin(owner, paper, step, independent, "test-model", UUID.randomUUID());
    }

    private static ResearchRun dispatch(ResearchRun ready) {
        return ready.dispatch("v5-" + "c".repeat(64), "rules", ResearchRun.CallIds.random());
    }

    private static ResearchRun choose(ResearchRun run, String option) {
        return StudioReview.apply(run, StudioReview.template(run).replaceFirst("选择=", "选择=" + option));
    }

    @Test void finalBlindCallBeforeAThrottledCoordinatorStillExplainsRecoveryAfterRestart() throws Exception {
        var budget = configured(6, 6);
        var first = dispatch(ResearchRun.start("one", 6, 1));
        var next = dispatch(first.reject(first.pending().id(), ResearchPilot.RATE_LIMIT_GAP).recover());
        var sent = dispatch(next.reject(next.pending().id(), ResearchPilot.budgetGap(next.gaps())).recover());
        var attempt = sent.pending();
        var calls = attempt.calls();
        try (var blind = budget.begin(owner, "one", 6, true, true, "blind", calls.independent())) {
            blind.finish(Outcome.COMPLETED);
        }
        try (var main = budget.begin(owner, "one", 6, false, "main", calls.coordinator())) {
            main.finish(Outcome.REJECTED);
        }
        var blocked = sent.interrupted(attempt.id(), ResearchPilot.RATE_LIMIT_GAP + "（记录 2）")
                .withInstructionReceipt(attempt, new ResearchRun.InstructionReceipt(calls.coordinator(), false, List.of()));
        var mapper = new ObjectMapper();
        var paused = mapper.readValue(mapper.writeValueAsBytes(blocked.pause()), ResearchRun.class);
        String advice = String.join(" ", StudioReview.guidance(paused));
        assertTrue(advice.contains("恢复研究") && advice.indexOf("恢复研究") < advice.indexOf("重试本轮"));
        var restored = choose(paused, "恢复");
        assertTrue(ResearchPilot.rateLimited(restored));
        assertFalse(StudioReview.budgetPause(restored));
        assertNull(StudioHandoff.researchStop(restored));
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(List.of("independent", "coordinator"), receipts.stream().map(r -> r.request().role()).toList());
        for (String view : List.of(StudioReview.template(restored), StudioTimeline.report(restored))) {
            assertTrue(view.contains("服务限流") && view.contains("管理用量"), view);
            assertTrue(view.contains("重试本轮") && view.contains("续组") && view.contains("调整轮次"), view);
            assertFalse(view.contains("「已解除」") || view.contains("重新授权") || view.contains("处理研究"), view);
            assertFalse(view.contains("交接研究") || view.contains(calls.coordinator().toString()), view);
        }
        var limited = choose(restored, "重试本轮");
        assertEquals(ResearchRun.Status.LIMIT, limited.status());
        var ready = choose(limited, "续组");
        assertEquals(ResearchRun.Status.READY, ready.status());
        assertEquals(1, ready.total());
        assertEquals(6, ready.step());
        assertEquals(receipts, BudgetLog.load(profile).receipts());
        assertTrue(StudioReview.guidance(ready).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7})
    void onlyTheCurrentTransportLimitQualifiesAndAccountSuspensionKeepsItsSeparateAdvice(int step) {
        var ready = ResearchRun.start("one", step, 2);
        var sent = StudioReview.mayHaveTwoRequests(ready) ? dispatch(ready) : ready.dispatch("v1", "rules");
        var id = sent.pending().id();
        var refused = sent.reject(id, ResearchPilot.RATE_LIMIT_GAP);
        var guidance = String.join(" ", StudioReview.guidance(refused.instruct("note", "private")));
        assertTrue(guidance.contains("服务限流") && guidance.contains("管理用量"));
        assertFalse(guidance.contains("续组") || guidance.contains("private"));
        assertEquals(0, choose(refused, "重试本轮").used());
        var next = refused.recover().dispatch("v1", "rules");
        var account = next.interrupted(next.pending().id(), Unavailable.Issue.UNKNOWN.acceptedGap(next.gaps()));
        var recovery = String.join(" ", StudioReview.guidance(account));
        assertTrue(recovery.contains("核对后恢复") && recovery.contains("原账号"));
        var quoted = sent.finish(id, new StepReport(sent.pending().revision(), "private", StepReport.Meaning.BLOCKED,
                "", List.of(ResearchPilot.RATE_LIMIT_GAP), List.of()));
        for (var run : List.of(account, quoted, sent.uncertain(id), refused.recover(),
                next.reject(next.pending().id(), ResearchPilot.budgetGap(next.gaps())))) {
            assertFalse(String.join(" ", StudioReview.guidance(run)).contains("服务限流"));
        }
    }

    @Test void aRecoveredSheetRequiresTheExactSettledReviewerTicket() throws Exception {
        var budget = configured(12, 12);
        var review = UUID.randomUUID();
        try (var ticket = budget.begin(owner, "one", 5, true, "model", review)) {
            assertFalse(budget.reviewPaid(owner, "one", "model", review));
            ticket.finish(Outcome.COMPLETED);
        }
        var writer = UUID.randomUUID();
        try (var ticket = budget.begin(owner, "one", 5, false, "model", writer)) {
            ticket.finish(Outcome.COMPLETED);
        }
        var failed = UUID.randomUUID();
        try (var ticket = budget.begin(owner, "one", 5, true, "model", failed)) {
            ticket.finish(Outcome.FAILED);
        }
        var disk = new StudioBudget(profile);
        assertTrue(disk.reviewPaid(owner, "one", "model", review));
        assertFalse(disk.reviewPaid(owner, "one", "other-model", review));
        assertFalse(disk.reviewPaid(owner, "other", "model", review));
        assertFalse(disk.reviewPaid(UUID.randomUUID(), "one", "model", review));
        assertFalse(disk.reviewPaid(owner, "one", "model", writer));
        assertFalse(disk.reviewPaid(owner, "one", "model", failed));
        assertEquals(3, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void aReconnectedReviewerStillUsesTheOriginalReservation(int step) throws Exception {
        var budget = configured(5, 5);
        var first = UUID.randomUUID();
        try (var posts = new StudioToolPosts(budget.begin(owner, "one", step, true, "model", first),
                () -> true, evidence())) {
            posts.reconnect(false);
            posts.reconnect(true);
            assertFalse(budget.reviewPaid(owner, "one", step, "model", first));
            posts.finish(new Usage(Outcome.COMPLETED, 2, 3));
        }
        var restored = new StudioBudget(profile);
        assertTrue(restored.reviewPaid(owner, "one", step, "model", first));
        assertFalse(restored.reviewPaid(owner, "one", step == 5 ? 6 : 5, "model", first));
        var tail = BudgetLog.load(profile).receipts().getLast();
        assertFalse(restored.reviewPaid(owner, "one", step, "model", UUID.fromString(tail.request().requestId())));
    }

    @ParameterizedTest
    @CsvSource({"5,true,true,false", "6,false,true,false", "6,true,false,false", "6,true,true,true"})
    void onlyAnIndependentSearchInStepSixMayUseTheBlindDoiLookup(int step, boolean independent,
                                                                boolean search, boolean allowed) throws Exception {
        var budget = new StudioBudget(profile);
        var permit = new java.util.concurrent.atomic.AtomicBoolean(true);
        var updates = new PublicationUpdates(new PublicLiteratureService(java.net.ProxySelector.of(null)), () -> true);
        var grant = ResearchTools.citationReview(updates, permit::get);
        try (var ticket = budget.begin(owner, "one", step, independent, search, "model", UUID.randomUUID())) {
            ticket.bindTools(grant);
            assertEquals(allowed, ticket.permitsTools());
            permit.set(false);
            assertFalse(ticket.permitsTools());
            ticket.finish(Outcome.REJECTED);
        }
    }

    private ResearchTools evidence() {
        return ResearchTools.reviewEvidence(Map.of("claims.json", "[]"), () -> true);
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void evidenceAndReconnectsPreserveReviewerAndBillTheCoordinatorSeparately(int step) throws Exception {
        var budget = configured(5, 5);
        var first = UUID.randomUUID();
        var ticket = budget.begin(owner, "one", step, true, true, "review-model", first);
        try (var posts = new StudioToolPosts(ticket, () -> true, evidence())) {
            var control = posts.control(StudioExecution.Mode.DIRECT);
            assertTrue(control.check().isPositive());
            posts.beforeTool(2, 3);
            UUID second = posts.next();
            UUID third = posts.reconnect(true);
            assertTrue(control.check().isPositive());
            posts.beforeTool(4, 5);
            UUID fourth = posts.next();
            posts.finish(new Usage(Outcome.COMPLETED, 6, 7));
            var rows = BudgetLog.load(profile).receipts();
            var ids = List.of(first, second, third, fourth);
            assertEquals(4, ids.stream().distinct().count());
            assertEquals(ids.stream().map(id -> BudgetLog.request(owner, "one", step, true, "review-model", id)).toList(),
                    rows.stream().map(r -> r.request()).toList());
            assertEquals(second, rows.get(2).reconnectOf());
            assertEquals(1, rows.stream().filter(r -> r.reconnectOf() != null).count());
            assertEquals(List.of(new Usage(Outcome.COMPLETED, 2, 3), new Usage(Outcome.FAILED, -1, -1),
                            new Usage(Outcome.COMPLETED, 4, 5), new Usage(Outcome.COMPLETED, 6, 7)),
                    rows.stream().map(r -> r.usage()).toList());
        }
        var reopened = new StudioBudget(profile);
        try (var coordinator = begin(reopened, "one", step, false)) {
            coordinator.finish(Outcome.COMPLETED);
        }
        assertThrows(IOException.class, () -> begin(reopened, "one", step, true));
        assertEquals("coordinator", BudgetLog.load(profile).receipts().getLast().request().role());
    }

    @ParameterizedTest
    @CsvSource({"5,1,3", "6,3,1"})
    void exhaustedRoomOrPaperCannotStartAnEvidenceRead(int step, int room, int paper) throws Exception {
        var budget = configured(room, paper);
        try (var posts = new StudioToolPosts(begin(budget, "one", step, true), () -> true, evidence())) {
            var stop = assertThrows(Unavailable.class, () -> posts.beforeTool(8, 5));
            assertTrue(stop.budgetLimited());
            assertEquals(Delivery.ACCEPTED, stop.delivery());
            assertThrows(Unavailable.class, posts::next);
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest
    @CsvSource({"5,2,3", "6,3,2"})
    void aToolResultMayUseTheLastSlotButCannotAlsoPayForTheWriter(int step, int room, int paper)
            throws Exception {
        var budget = configured(room, paper);
        try (var posts = new StudioToolPosts(begin(budget, "one", step, true), () -> true, evidence())) {
            posts.beforeTool(8, 5);
            var next = posts.next();
            posts.finish(new Usage(Outcome.COMPLETED, 3, 2));
            assertEquals(next.toString(), BudgetLog.load(profile).receipts().getLast().request().requestId());
        }
        assertThrows(IOException.class, () -> begin(budget, "one", step, false));
        assertEquals(2, BudgetLog.load(profile).receipts().size());
    }

    @Test void aCompetingPaperCanLeaveTooLittleRoomForTheReviewContinuation() throws Exception {
        var budget = configured(2, 3);
        try (var posts = new StudioToolPosts(begin(budget, "one", 6, true), () -> true, evidence())) {
            posts.beforeTool(3, 5);
            try (var concurrent = begin(new StudioBudget(profile), "other", 1, false)) {
                concurrent.finish(Outcome.COMPLETED);
            }
            var stop = assertThrows(Unavailable.class, posts::next);
            assertTrue(stop.budgetLimited());
            assertEquals(Delivery.ACCEPTED, stop.delivery());
            assertThrows(Unavailable.class, posts::next);
        }
        assertEquals(List.of("one", "other"), BudgetLog.load(profile).receipts().stream()
                .map(row -> row.request().paper()).toList());
    }

    @ParameterizedTest
    @CsvSource({"5,0,2,全室", "5,2,0,本篇", "6,0,2,全室", "6,2,0,本篇"})
    void eitherLimitCanStopTheIndependentRequestBeforeAnyCharge(int step, int room, int paper, String scope)
            throws Exception {
        var window = new StudioBudget(profile);
        configured(room, paper);
        var before = BudgetLog.load(profile);
        var denied = assertThrows(IOException.class, () -> begin(window, "one", step, true));
        assertTrue(denied.getMessage().contains(scope + "累计请求已达上限"));
        assertEquals(before, BudgetLog.load(profile));
        assertTrue(window.template("one").contains("独立核对"));
        assertTrue(window.report("one").contains("其他论文"));
    }

    @ParameterizedTest
    @CsvSource({"5,1,2,全室", "5,2,1,本篇", "6,1,2,全室", "6,2,1,本篇"})
    void oneRemainingRequestPaysForTheReviewAndSurvivesUntilTheWriterCanRun(
            int step, int room, int paper, String scope) throws Exception {
        var budget = configured(room, paper);
        var review = UUID.randomUUID();
        try (var reviewer = budget.begin(owner, "one", step, true, true, "test-model", review)) {
            reviewer.finish(Outcome.COMPLETED);
        }
        var restored = new StudioBudget(profile);
        assertTrue(restored.reviewPaid(owner, "one", step, "test-model", review));
        var blocked = assertThrows(IOException.class, () -> begin(restored, "one", step, false));
        assertTrue(blocked.getMessage().contains(scope + "累计请求已达上限"));
        assertEquals(1, BudgetLog.load(profile).receipts().size());
        restored.save("one", restored.template("one").replace(scope + "累计请求=1", scope + "累计请求=2"));
        assertThrows(IOException.class, () ->
                restored.begin(owner, "one", step, true, true, "test-model", review));
        try (var writer = begin(restored, "one", step, false)) {
            writer.finish(Outcome.COMPLETED);
        }
        assertEquals(List.of("independent", "coordinator"), BudgetLog.load(profile).receipts().stream()
                .map(row -> row.request().role()).toList());
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 6})
    void twoCallsAreBilledSeparatelyAndTheLastSlotSurvivesRestart(int step) throws Exception {
        var budget = configured(2, 2);
        try (var independent = begin(budget, "one", step, true)) {
            var first = BudgetLog.load(profile).receipts();
            assertEquals(1, first.size());
            assertEquals("independent", first.getFirst().request().role());
            assertEquals(Outcome.UNKNOWN, first.getFirst().usage().outcome());
            independent.finish(Outcome.COMPLETED);
        }
        var reopened = new StudioBudget(profile);
        try (var coordinator = begin(reopened, "one", step, false)) {
            coordinator.finish(Outcome.COMPLETED);
        }
        var both = BudgetLog.load(profile).receipts();
        assertEquals(2, both.size());
        assertEquals("coordinator", both.getLast().request().role());
        assertNotEquals(both.getFirst().request().requestId(), both.getLast().request().requestId());
        assertTrue(both.stream().allMatch(r -> r.usage().outcome() == Outcome.COMPLETED));
    }

    @Test void anUnresolvedCallStillCountsAgainstThePaperAfterRestart() throws Exception {
        var budget = configured(8, 1);
        begin(budget, "one", 4, false).close();
        var reopened = new StudioBudget(profile);
        var denied = assertThrows(IOException.class, () -> begin(reopened, "one", 5, true));
        assertTrue(denied.getMessage().contains("本篇累计请求已达上限"));
        reopened.save("one", reopened.template("one").replace("本篇累计请求=1", "本篇累计请求=2"));
        try (var independent = begin(reopened, "one", 5, true)) {
            independent.finish(Outcome.COMPLETED);
        }
        assertEquals(2, BudgetLog.load(profile).receipts().size());
        assertTrue(reopened.summary("one").contains("累计 2/2 次"));
    }

    @Test void coordinatorOnlyInitialAuditMayUseOneRequest() throws Exception {
        var budget = configured(1, 1);
        try (var main = begin(budget, "one", 6, false)) {
            main.finish(Outcome.COMPLETED);
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5, 6})
    void readOnlyVerdictsAndCorrectionsNeedOnlyTheirOwnSlot(int step) throws Exception {
        var budget = configured(1, 1);
        var request = UUID.randomUUID();
        try (var last = budget.begin(owner, "one", step, true, false, "test-model", request)) {
            last.finish(Outcome.COMPLETED);
        }
        var reopened = new StudioBudget(profile);
        assertThrows(IOException.class, () ->
                reopened.begin(owner, "one", step, true, false, "test-model", UUID.randomUUID()));
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(request.toString(), receipts.getFirst().request().requestId());
        assertEquals("independent", receipts.getFirst().request().role());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void independentReconnectKeepsTheOriginalSearchAndRoleRestrictions(boolean search) throws Exception {
        var budget = configured(2, 2);
        UUID first = UUID.randomUUID();
        var ticket = budget.begin(owner, "one", 6, true, search, "test-model", first);
        try (var posts = new StudioToolPosts(ticket, () -> true, false)) {
            assertThrows(IOException.class, () -> posts.beforeTool(3, 2));
            UUID second = posts.reconnect(true);
            assertNotEquals(first, second);
            assertThrows(IOException.class, () -> posts.beforeTool(3, 2));
            var denied = assertThrows(Unavailable.class, () -> posts.reconnect(true));
            assertTrue(denied.budgetLimited());
            assertEquals(1, posts.reconnects());
            assertEquals(BudgetLog.request(owner, "one", 6, true, "test-model", second),
                    BudgetLog.load(profile).receipts().getLast().request());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(2, receipts.size());
        assertEquals(Outcome.FAILED, receipts.getFirst().usage().outcome());
    }

    @Test void settingsAndUsageExplainSeparateRequestsAndPreserveEditableFields() throws Exception {
        var budget = configured(12, 10);
        for (String paper : new String[]{null, "one"}) {
            var form = budget.template(paper);
            for (String text : new String[]{form.replace("# ", ""), budget.report(paper)}) {
                assertTrue(text.contains(StudioBudget.RESEARCH_COST));
                assertFalse(text.contains("直连"));
                assertTrue(text.contains("原版 Codex 在同一轮内重连，本机预算仍只计 1 次"));
                assertTrue(text.contains("只剩 1 次请求也可先做独审"));
                assertTrue(text.contains("暂存结果可供主笔接续"));
                assertTrue(text.contains("最终复核和格式修正各按 1 次"));
            }
            budget.save(paper, form);
        }
        assertTrue(budget.summary("one").contains("累计 0/10 次"));
        assertTrue(budget.summary(null).contains("累计 0/12 次"));
        assertFalse(budget.summaries().apply(null).contains(StudioBudget.RESEARCH_COST));
    }

    @Test void aBoundPaperShowsDirectCostsEvenBeforeTheFirstPreferenceIsSaved() throws Exception {
        var execution = new StudioExecution(profile);
        var budget = new StudioBudget(profile, execution);
        assertTrue(execution.codex(StudioExecution.Feature.RESEARCH));
        assertTrue(budget.template(null).contains(StudioBudget.DIRECT_RECONNECT));
        assertTrue(budget.report("one").contains(StudioBudget.DIRECT_REVIEW));
        assertTrue(budget.preview("one").forResearch(5, StudioExecution.Mode.DIRECT).paperLine()
                .contains(StudioBudget.DIRECT_REVIEW));

        execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        for (String text : List.of(budget.template("one"), budget.report(null))) {
            assertTrue(text.contains(StudioBudget.DIRECT_RECONNECT));
            assertTrue(text.contains(StudioBudget.DIRECT_REVIEW));
        }
        // Another window changed the preference. This room no longer has current settings.
        new StudioExecution(profile).saveAll(StudioExecution.Mode.CODEX);
        assertFalse(execution.current());
        assertFalse(budget.template(null).contains("直连"));
        assertFalse(budget.report("one").contains("直连"));
        assertFalse(budget.preview("one").forResearch(5, StudioExecution.Mode.DIRECT).paperLine().contains("直连"));
    }

    @Test void approvalOnlyDescribesReviewsWithinTheDelegation() throws Exception {
        var execution = new StudioExecution(profile);
        execution.saveAll(StudioExecution.Mode.CODEX);
        var preview = new StudioBudget(profile, execution).preview("one");
        for (int step = 1; step <= 7; step++) {
            var approved = preview.forResearch(step, StudioExecution.Mode.CODEX);
            assertTrue(approved.matches(preview));
            assertEquals(step <= 6, approved.paperLine().contains("第 4 步"));
            assertEquals(step == 5 || step == 6, approved.paperLine().contains("修稿后按需回到"));
            assertEquals(step <= 6, approved.paperLine().contains("第 6 步先盲核再对照"));
            assertEquals(step <= 6, approved.paperLine().contains("独立只读模型复核"));
            assertFalse(approved.paperLine().contains("直连"));
            // A previously bound paper can use a different route from new papers.
            var direct = preview.forResearch(step, StudioExecution.Mode.DIRECT);
            assertEquals(step <= 6, direct.paperLine().contains(StudioBudget.DIRECT_REVIEW));
            assertTrue(approved.paperLine().contains("最多再修正 10 次"));
        }
    }

    @Test void anOverlappingPaperCanUseTheLastRoomSlotWithoutAFictitiousReservation() throws Exception {
        var budget = configured(2, 2);
        try (var independent = begin(budget, "one", 5, true)) {
            try (var other = begin(budget, "other", 6, true)) {
                assertThrows(IOException.class, () -> begin(budget, "one", 5, false));
                other.finish(Outcome.COMPLETED);
            }
            independent.finish(Outcome.COMPLETED);
        }
        assertThrows(IOException.class, () -> begin(budget, "one", 5, false));
        assertEquals(2, BudgetLog.load(profile).receipts().size());
        assertTrue(budget.summary("one").contains("累计 1/2 次"));
    }
}
