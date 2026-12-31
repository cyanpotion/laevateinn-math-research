package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Capability.*;
import static org.junit.jupiter.api.Assertions.*;

/** A synthetic registration supplies the model catalog. Only the two local adapters receive requests. */
@Timeout(45)
class StudioProviderJourneyTest {
    private static final String MODEL = "fixture-math";
    private static final List<String> SOURCES = List.of("https://example.test/trees");
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String PRIVATE = "Coordinator notes only";
    @TempDir Path home;
    private Path profile;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成注册");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model(MODEL, "Fixture", List.of("high"))));
        advisor.select(MODEL, "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private static final class Local implements ResearchProvider {
        private final String name;
        private final Set<Capability> capabilities;
        private final LinkedBlockingQueue<Request> calls = new LinkedBlockingQueue<>();
        private final LinkedBlockingQueue<String> instructions = new LinkedBlockingQueue<>();
        private final LinkedBlockingQueue<Boolean> receipts = new LinkedBlockingQueue<>();
        private boolean waitForReceipt;
        private final CountDownLatch finish = new CountDownLatch(1);
        private List<String> sources = SOURCES;
        private Delivery failure;
        private boolean reconnect;
        private UUID retry;
        private volatile boolean closed;

        Local(String name, Capability... capabilities) {
            this.name = name;
            this.capabilities = Set.of(capabilities);
        }

        @Override public String id() { return name; }
        @Override public String label() { return "Local " + name; }
        @Override public Set<Capability> capabilities() { return capabilities; }

        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    calls.add(request);
                    if (reconnect) {
                        assertNull(request.tools());
                        assertThrows(IOException.class, () -> control.posts().beforeTool(1, 1));
                        retry = control.posts().reconnect(false);
                        control.check();
                    }
                    if (failure == Delivery.UNKNOWN) {
                        throw ResearchPilot.Unavailable.unconfirmed(ResearchPilot.Unavailable.Issue.DISCONNECTED);
                    }
                    if (failure != null) throw new ResearchPilot.Unavailable(failure);
                    assertTrue(finish.await(10, TimeUnit.SECONDS));
                    String reply = """
                            {"status":"COMPLETE","summary":"本轮核对完成。","quote":"核对完成。","gaps":[],"data":{"by":"%s"}}
                            """.formatted(name);
                    return request.search() ? new Result(reply, sources, 21, 7) : new Result(reply, List.of(), 34, 8);
                }

                @Override public boolean steerConfirmed(String text) throws IOException {
                    instructions.add(text);
                    try {
                        return waitForReceipt && Boolean.TRUE.equals(receipts.poll(10, TimeUnit.SECONDS));
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException(stopped);
                    }
                }
                @Override public void close() { closed = true; finish.countDown(); }
            };
        }

        Request pending() throws InterruptedException {
            var request = calls.poll(10, TimeUnit.SECONDS);
            assertNotNull(request, name);
            assertEquals(MODEL, request.model());
            assertEquals("high", request.effort());
            return request;
        }
    }

    @Test void consecutiveInstructionsWaitForTheirOwnReceiptAndCannotCrossTurns() throws Exception {
        var main = new Local("writer", LIVE_STEER);
        main.waitForReceipt = true;
        var receipts = new LinkedBlockingQueue<String>();
        var request = UUID.randomUUID();
        try (var channel = new StudioChannel(room, "trees", profile, 70, 4, new ResearchRoutes(List.of(main)))) {
            var pending = new FutureTask<>(() -> channel.sendObserved(request,
                    new Message("Check edges", DRAFT), false, false, 4));
            Thread.startVirtualThread(pending);
            assertEquals(request, main.pending().id());
            channel.steer(request, "first", () -> receipts.add("first"));
            assertEquals("first", main.instructions.poll(5, TimeUnit.SECONDS));
            channel.steer(request, "second", () -> receipts.add("second"));
            channel.steer(request, "third", () -> receipts.add("third"));
            assertNull(main.instructions.poll(250, TimeUnit.MILLISECONDS));
            assertTrue(receipts.isEmpty());
            main.receipts.add(true);
            assertEquals("first", receipts.poll(5, TimeUnit.SECONDS));
            assertEquals("second", main.instructions.poll(5, TimeUnit.SECONDS));
            main.receipts.add(false);
            assertEquals("third", main.instructions.poll(5, TimeUnit.SECONDS));
            channel.steer(request, "retired", () -> receipts.add("retired"));
            main.finish.countDown();
            assertNotNull(pending.get(5, TimeUnit.SECONDS));
            main.receipts.add(true);
            assertNull(main.instructions.poll(250, TimeUnit.MILLISECONDS));
            assertTrue(receipts.isEmpty());
        } finally {
            main.receipts.offer(false);
        }
    }

    @Test void blindSearchAndCoordinatorShareOneWorkflowAttemptButSeparateSessionsAndReceipts() throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"5":["review.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Read only the provided paper.");
        Files.writeString(rules.resolve("review.md"), "Check the boundary case.");
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        String id = book.startReviewed(card, "", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", DRAFT);
        var run = book.saveRun(id, ResearchRun.start(id, 5).instruct("private", PRIVATE));
        var answers = new ArrayList<Stage.Answer>();
        var stage = new Stage() {
            @Override public String format(boolean blind) { return "Return the reviewer label."; }
            @Override public Evidence apply(Context context, Answer coordinator, Answer independent) {
                answers.add(independent);
                answers.add(coordinator);
                return Evidence.awaiting(context, "请核对边界情形。");
            }
        };
        var main = new Local("writer", LIVE_STEER);
        var review = new Local("reader", WEB_SEARCH, LIVE_STEER);
        var routes = new ResearchRoutes(List.of(main, review));
        try (var channel = new StudioChannel(room, id, profile, 70, 5, routes);
             var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, stage), ignored -> {})) {
            assertTrue(channel.description().startsWith(routes.description()));
            var job = pilot.start(run, 70, Stage.revisionOf(book, id), channel).toCompletableFuture();
            var blind = review.pending();
            assertTrue(blind.search() && blind.independent());
            assertTrue(blind.stageReply());
            assertTrue(blind.message().input().contains(DRAFT));
            assertFalse(blind.message().input().contains(PRIVATE));
            assertEquals(Outcome.UNKNOWN, BudgetLog.load(profile).receipts().getFirst().usage().outcome());
            channel.steer("Never send this to the independent reader");
            assertNull(review.instructions.poll(200, TimeUnit.MILLISECONDS));
            review.finish.countDown();

            var writer = main.pending();
            assertTrue(review.closed);
            assertFalse(writer.search() || writer.independent());
            assertTrue(writer.stageReply());
            assertNotEquals(blind.id(), writer.id());
            assertTrue(writer.message().input().contains(PRIVATE));
            assertTrue(writer.message().input().contains("\"by\":\"reader\""));
            channel.steer(blind.id(), "Stale request", () -> fail("An old request cannot accept this instruction"));
            channel.steer("Check singleton trees.");
            assertEquals("Check singleton trees.", main.instructions.poll(5, TimeUnit.SECONDS));
            main.finish.countDown();
            var stopped = job.get(10, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
            assertEquals(1, stopped.used());
            assertTrue(main.closed && review.instructions.isEmpty());
            assertEquals(2, answers.size());
            assertEquals(SOURCES, answers.getFirst().searchSources());
            assertTrue(answers.getLast().searchSources().isEmpty());
            assertEquals(blind.id().toString(), answers.getFirst().requestId());
            assertEquals(writer.id().toString(), answers.getLast().requestId());
            var receipt = stopped.history().getLast().instructionReceipt();
            assertEquals(writer.id(), receipt.coordinator());
            assertTrue(receipt.answered() && receipt.sameTurn().isEmpty());
            assertTrue(StudioTimeline.report(stopped).contains("第 1 条  ·  已进入后续轮"));

            var log = BudgetLog.load(profile).receipts();
            assertEquals(2, log.size());
            assertEquals(BudgetLog.request(owner, id, 5, true, MODEL, blind.id()), log.getFirst().request());
            assertEquals(BudgetLog.request(owner, id, 5, false, MODEL, writer.id()), log.getLast().request());
            assertEquals(new Usage(Outcome.COMPLETED, 21, 7), log.getFirst().usage());
            assertEquals(new Usage(Outcome.COMPLETED, 34, 8), log.getLast().usage());
        }
    }

    @Test void completedTextWithoutRequiredSearchSourcesIsAnAcceptedInterruption() throws Exception {
        var primary = new Local("primary", WEB_SEARCH);
        primary.sources = List.of();
        primary.finish.countDown();
        var other = new Local("other", WEB_SEARCH);
        var routes = new ResearchRoutes(List.of(primary, other));
        try (var channel = new StudioChannel(room, "trees", profile, 70, 1, routes)) {
            var request = UUID.randomUUID();
            var message = new Message("Find prior work.", "Trees");
            var failure = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(request, message, true, false, 1));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertTrue(primary.closed && other.calls.isEmpty());
            var log = BudgetLog.load(profile).receipts();
            assertEquals(1, log.size());
            assertEquals(BudgetLog.request(owner, "trees", 1, false, MODEL, request), log.getFirst().request());
            assertEquals(new Usage(Outcome.FAILED, 21, 7), log.getFirst().usage());
        }
    }

    @ParameterizedTest @EnumSource(Delivery.class)
    void failedExecutionNeverChangesProviderOrReusesItsBudgetReservation(Delivery delivery) throws Exception {
        var first = new Local("primary", WEB_SEARCH);
        var other = new Local("other", WEB_SEARCH);
        first.failure = delivery;
        var request = UUID.randomUUID();
        var message = new Message("Find prior work.", "Trees");
        try (var channel = new StudioChannel(room, "trees", profile, 70, 1, new ResearchRoutes(List.of(first, other)))) {
            var failure = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(request, message, true, false, 1));
            assertEquals(delivery, failure.delivery());
            if (delivery == Delivery.UNKNOWN) {
                assertEquals("连接中断，请求状态不明，未自动重发，请核对。", channel.unconfirmedNotice());
            }
            assertTrue(first.closed);
            assertEquals(Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(request, message, true, false, 1)).delivery());
            assertEquals(1, first.calls.size());
            assertTrue(other.calls.isEmpty());
            var log = BudgetLog.load(profile).receipts();
            assertEquals(1, log.size());
            assertEquals(switch (delivery) {
                case ACCEPTED -> Outcome.FAILED;
                case REJECTED -> Outcome.REJECTED;
                case UNKNOWN -> Outcome.UNKNOWN;
            }, log.getFirst().usage().outcome());
        }
    }

    @Test void anUnconfirmedRetryOfAToolFreeRequestNeverReportsThatItWasSentOnlyOnce() throws Exception {
        var direct = new Local("primary", WEB_SEARCH);
        direct.reconnect = true;
        direct.failure = Delivery.UNKNOWN;
        var initial = UUID.randomUUID();
        var message = new Message("Find prior work.", "Trees");
        try (var channel = new StudioChannel(room, "trees", profile, 70, 5, new ResearchRoutes(List.of(direct)))) {
            assertTrue(channel.description().contains(StudioBudget.DIRECT_RECONNECT));
            var failure = assertThrows(ResearchPilot.Unavailable.class,
                    () -> channel.sendObserved(initial, message, true, true, 5));
            assertEquals(Delivery.UNKNOWN, failure.delivery());
            assertTrue(channel.unconfirmedNotice().contains("自动接续另计 1 次请求"));
            assertFalse(channel.unconfirmedNotice().contains("未自动重发"));
        }
        assertNotEquals(initial, direct.retry);
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(2, rows.size());
        assertEquals(BudgetLog.request(owner, "trees", 5, true, MODEL, initial), rows.getFirst().request());
        assertEquals(BudgetLog.request(owner, "trees", 5, true, MODEL, direct.retry), rows.getLast().request());
        assertTrue(rows.stream().allMatch(r -> r.usage().outcome() == Outcome.UNKNOWN));
    }
}
