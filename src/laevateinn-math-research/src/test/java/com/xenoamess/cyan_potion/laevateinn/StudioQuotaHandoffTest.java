package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Offline step-five transport. Only the independent reader has answered when the first plan stops. */
@Timeout(60)
class StudioQuotaHandoffTest {
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String NOTE = "核对单顶点情形";
    private record Prompt(String title, String text, ResearchSession.Edit submit) {
        void approve() throws IOException { submit.accept(text); }
    }
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();
    private final List<Message> calls = new ArrayList<>();
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String paper, revision;
    private ChatGptAccounts accounts;
    private UUID original, backup;
    private CompletionStage<ResearchRun> task;

    @BeforeEach void freezeReviewDraft() throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"5":["review.md"]}}
                """);
        Files.writeString(rules.resolve("review.md"), "Review the frozen draft.");
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "How many edges does a tree have?").id(), "").id();
        book.saveDraft(paper, 0, "Trees", DRAFT);
        revision = Stage.revisionOf(book, paper);
        book.saveRun(paper, ResearchRun.start(paper, 5).instruct("boundary", NOTE));
        accounts = SyntheticAccounts.open(profile);
        original = accounts.add("甲");
        backup = accounts.add("乙");
        accounts.login(original);
        accounts.login(backup);
        accounts.select(original);
    }

    private ResearchPilot pilot() {
        var review = new Stage() {
            @Override public String format(boolean independent) { return "提交核查意见。"; }
            @Override public Evidence apply(Context context, Answer main, Answer reader) {
                return Evidence.awaiting(context, "请核对原文。");
            }
        };
        return new ResearchPilot(book, home, profile, 1, Map.of(5, review), ignored -> { });
    }

    private ResearchPilot.Channel transport(UUID owner, Delivery firstReader) {
        var budget = new StudioBudget(profile);
        return new ResearchPilot.Channel() {
            @Override public boolean valid() {
                return accounts.profiles().stream().anyMatch(p -> p.id().equals(owner) && p.selected()
                        && p.availableForNewTask());
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException, InterruptedException {
                assertEquals("synthetic-" + owner, accounts.accessToken(owner));
                calls.add(message);
                try (var ticket = budget.begin(owner, paper, step, independent, "test-model", request)) {
                    if (independent) {
                        if (firstReader == Delivery.UNKNOWN) throw new ResearchPilot.Unavailable(Delivery.UNKNOWN);
                        ticket.finish(Outcome.COMPLETED);
                        return """
                                {"status":"COMPLETE","summary":"本轮核对完成。","quote":"核对完成。","gaps":[],
                                 "data":{"review":"%s","study":"%s"}}
                                """.formatted(owner.equals(original) ? "A_ONLY" : "B_ONLY", request);
                    }
                    if (owner.equals(original)) {
                        accounts.markUsageLimited(owner);
                        ticket.finish(Outcome.REJECTED);
                        throw new ResearchPilot.Unavailable(Delivery.REJECTED);
                    }
                    ticket.finish(Outcome.COMPLETED);
                    return """
                            {"status":"BLOCKED","summary":"缺少原文。","quote":"缺少原文。","gaps":["核对原文"],"data":{}}
                            """;
                }
            }
        };
    }

    private Prompt preview(ResearchPilot pilot, Delivery firstReader) throws IOException {
        var run = book.run(paper).orElseThrow();
        var channel = transport(StudioConsent.previewAccount(accounts.profiles()).id(), firstReader);
        new StudioConsent(profile).request(accounts::profiles,
                (title, text, submit) -> prompts.add(new Prompt(title, text, submit)), reason -> fail(reason),
                paper, "自动研究", book.draft(paper).orElseThrow().body() + "\n" + NOTE,
                approved -> task = pilot.start(run, 70, revision, channel));
        return prompts.remove();
    }

    private void assertOwner(UUID owner) throws IOException {
        assertEquals(owner, new StudioConsent(profile).binding(paper));
    }

    private ResearchRun reopen(Delivery firstReader) throws Exception {
        ResearchRun checkpoint;
        try (var pilot = pilot()) {
            preview(pilot, firstReader).approve();
            checkpoint = task.toCompletableFuture().get(20, TimeUnit.SECONDS);
            task = null;
        }
        // A separate usage stop is not evidence of whether the outstanding request was admitted.
        if (firstReader == Delivery.UNKNOWN) accounts.markUsageLimited(original);
        accounts.disconnect();
        accounts = SyntheticAccounts.restore(profile, id -> SyntheticAccounts.Refresh.OK);
        assertEquals(backup, accounts.preferredForNewTask().orElseThrow());
        accounts.select(backup);
        assertThrows(IOException.class, () -> accounts.accessToken(original));
        book = new Notebook(home, profile);
        assertEquals(checkpoint, book.run(paper).orElseThrow());
        assertOwner(original);
        return checkpoint;
    }

    @Test void coordinatorQuotaStopRequiresANewBlindReadAfterRestartAndExplicitHandoff() throws Exception {
        var stopped = reopen(Delivery.ACCEPTED);
        assertEquals(Status.BLOCKED, stopped.status());
        assertEquals(ResearchRun.Action.INTERRUPT, stopped.history().getLast().action());
        assertEquals(1, stopped.used());
        assertEquals(2, calls.size());
        assertTrue(calls.getLast().input().contains("A_ONLY"));
        var prior = BudgetLog.load(profile).receipts();
        assertEquals(List.of(Outcome.COMPLETED, Outcome.REJECTED), prior.stream().map(r -> r.usage().outcome()).toList());
        String form = StudioReview.template(stopped).replaceFirst("选择=", "选择=已解除");
        assertEquals(Status.READY, book.saveRun(paper, StudioReview.apply(stopped, form)).status());

        try (var pilot = pilot()) {
            var review = preview(pilot, Delivery.ACCEPTED);
            assertTrue(review.title().contains("乙"));
            review.approve();
            var change = prompts.remove();
            assertTrue(change.title().contains("确认改用新账号"));
            assertTrue(change.text().contains("乙"));
            assertNull(task);
            assertOwner(original);
            assertEquals(prior, BudgetLog.load(profile).receipts());
            change.approve();
            var after = task.toCompletableFuture().get(20, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Action.BLOCK, after.history().getLast().action());
            assertEquals(2, after.used());
            assertEquals(5, after.step());
            assertEquals(revision, Stage.revisionOf(book, paper));
        }
        assertOwner(backup);
        assertTrue(accounts.profiles().getFirst().usageLimited());
        assertEquals(4, calls.size());
        assertEquals("Trees\n" + DRAFT, calls.getFirst().input());
        assertEquals(calls.getFirst().input(), calls.get(2).input());
        assertTrue(calls.getLast().input().contains(NOTE));
        assertTrue(calls.getLast().input().contains("B_ONLY"));
        for (Message sent : calls.subList(2, 4)) {
            String payload = sent.instructions() + sent.input();
            for (String withheld : List.of("A_ONLY", original.toString(), "synthetic-", "thread_id",
                    prior.getFirst().request().requestId(), prior.getLast().request().requestId())) {
                assertFalse(payload.contains(withheld));
            }
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(List.of(original, original, backup, backup),
                receipts.stream().map(r -> r.request().owner().registration()).toList());
        assertEquals(4, receipts.stream().map(r -> r.request().requestId()).distinct().count());
    }

    @Test void separateUsageStopCannotResolveOrReplayAnUncertainReviewOnTheBackup() throws Exception {
        var pending = reopen(Delivery.UNKNOWN);
        assertEquals(Status.UNKNOWN, pending.status());
        String form = StudioReview.receiptTemplate(pending).replaceFirst("选择=", "选择=保持未知");
        var held = book.saveRun(paper, StudioReview.reconcile(pending, form));
        assertEquals(pending.pending(), held.pending());
        assertEquals(0, held.used());
        try (var pilot = pilot()) {
            var channel = transport(backup, Delivery.ACCEPTED);
            assertTrue(channel.valid());
            assertThrows(IOException.class, () -> pilot.start(held, 70, revision, channel));
        }
        assertOwner(original);
        assertEquals(1, calls.size());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(original, receipts.getFirst().request().owner().registration());
        assertEquals(Outcome.UNKNOWN, receipts.getFirst().usage().outcome());
    }
}
