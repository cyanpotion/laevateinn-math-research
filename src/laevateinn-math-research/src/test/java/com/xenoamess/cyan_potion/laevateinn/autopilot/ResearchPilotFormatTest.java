package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Offline format repairs with real rule snapshots, scheduler reservations and paper checkpoints. */
@Timeout(180)
final class ResearchPilotFormatTest {
    private static final String COMPLETE = """
            {"status":"COMPLETE","summary":"本轮核对完成。","quote":"核对完成。","gaps":[],"data":{"done":true}}
            """;
    private static final String BLOCKED = """
            {"status":"BLOCKED","summary":"缺少原始资料。","quote":"缺少原始资料。","gaps":["核对原文"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
            """;
    private static final List<String> SEARCH = List.of("https://synthetic.invalid/original");
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String id;
    private String revision;
    private final List<Stage.Answer> applied = new ArrayList<>();

    @BeforeEach void prepare() throws IOException {
        var source = Path.of("math_research_public");
        var loader = new RuleLoader(source);
        var files = new HashSet<String>();
        for (int step : List.of(1, 2, 3, 5, 7)) files.addAll(loader.snapshot(step, RuleLoader.Role.COORDINATOR).paths());
        for (String name : files) {
            Path target = home.resolve(source).resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(source.resolve(name), target);
        }
        profile = home.resolve("profile");
        notebook = new Notebook(home, profile);
        id = notebook.start(notebook.topics().add("Trees", "How many edges does a finite tree have?").id(), "").id();
        notebook.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        revision = Stage.revisionOf(notebook, id);
    }

    private class LocalStage implements Stage {
        @Override public String format(boolean independent) { return "在 data 中填写 done。"; }

        @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
            context.ensureCurrent();
            assertNull(blind);
            applied.add(main);
            if (main.meaning() != Meaning.COMPLETE) return Evidence.missing(context, "待核对");
            assertTrue(main.data().path("done").asBoolean());
            var receipts = StepReport.required(context.run().step()).stream().map(check ->
                    new StepReport.Receipt(check, context.revision(), main.requestId(), "fixture/" + check)).toList();
            return new Evidence(context.revision(), receipts, List.of());
        }
    }

    private class LocalChannel implements ResearchPilot.Channel {
        final Set<UUID> requests = new HashSet<>();
        final List<Integer> steps = new ArrayList<>();
        final List<String> retained = new ArrayList<>();
        ResearchRun reservation;
        ResearchPilot pilot;
        UUID originalRequest;
        Message original;
        String last;
        int corrections;
        boolean closed;

        @Override public boolean valid() { return !closed; }
        @Override public void close() { closed = true; }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
            return fail("A response must preserve the original search evidence");
        }

        @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                           String current, boolean proofFiles) throws IOException {
            assertTrue(valid() && requests.add(request));
            assertTrue(search);
            assertFalse(proofFiles);
            assertEquals(revision, current);
            var checkpoint = notebook.run(id).orElseThrow();
            assertEquals(Status.PENDING, checkpoint.status());
            assertEquals(step, checkpoint.step());
            steps.add(step);
            if (steps.size() == 1) {
                reservation = checkpoint;
                originalRequest = request;
                original = message;
                last = malformed(0);
                return new ResearchPilot.Response(last, SEARCH);
            }
            assertEquals(2, steps.size());
            assertFalse(message.input().contains("FAKE_PRIVATE_MARKER"));
            assertEquals(10, corrections);
            assertEquals(1, checkpoint.total());
            return new ResearchPilot.Response(BLOCKED, SEARCH);
        }

        @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                             boolean independent, int step) throws IOException {
            assertTrue(valid() && requests.add(request));
            assertFalse(search || independent);
            assertEquals(1, step);
            assertEquals(reservation, notebook.run(id).orElseThrow());
            assertTrue(applied.isEmpty() && retained.isEmpty());
            corrections++;
            assertTrue(corrections <= 10);
            assertTrue(message.instructions().contains("第 " + corrections + " 次修正"));
            assertTrue(message.input().startsWith(original.input()));
            inspect(message);
            last = repair(corrections);
            // A correction must not replace the original search evidence.
            return new ResearchPilot.Response(last, List.of("https://synthetic.invalid/correction"));
        }

        String malformed(int index) { return "{\"data\":{\"draft\":" + index + "}}"; }
        String repair(int attempt) throws IOException { return attempt == 10 ? COMPLETE : malformed(attempt); }

        void inspect(Message message) {
            assertTrue(message.input().contains(last));
            assertTrue(message.instructions().contains("顶层缺少 status"));
        }

        @Override public void remember(int step, UUID request, String current, String text, String evidence) {
            assertEquals(1, step);
            assertEquals(10, corrections);
            assertEquals(originalRequest, request);
            assertEquals(revision, current);
            assertTrue(evidence.contains("修正格式 10 次"));
            retained.add(text);
        }
    }

    private ResearchRun run(Stage stage, LocalChannel channel, Consumer<ResearchPilot.Progress> progress)
            throws Exception {
        var ready = notebook.run(id).orElseThrow();
        try (var pilot = new ResearchPilot(notebook, home, profile, 1,
                Map.of(ready.step(), stage, 2, new LocalStage()), progress)) {
            channel.pilot = pilot;
            var result = pilot.start(ready, 70, revision, channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
            assertFalse(pilot.active(id));
            assertTrue(channel.closed);
            assertEquals(result, new Notebook(home, profile).run(id).orElseThrow());
            assertEquals(revision, Stage.revisionOf(notebook, id));
            return result;
        }
    }

    @Test void tenthCorrectionCanStillPassAndOnlyTheOriginalNodeIsCharged() throws Exception {
        var channel = new LocalChannel();
        var result = run(new LocalStage(), channel, ignored -> {});
        assertEquals(List.of(1, 2), channel.steps);
        assertEquals(12, channel.requests.size());
        assertTrue(channel.retained.isEmpty());
        assertEquals(List.of(Meaning.COMPLETE, Meaning.BLOCKED), applied.stream().map(Stage.Answer::meaning).toList());
        var first = applied.getFirst();
        assertEquals(channel.originalRequest.toString(), first.requestId());
        assertTrue(first.searched());
        assertEquals(SEARCH, first.searchSources());
        assertEquals(Status.BLOCKED, result.status());
        assertEquals(2, result.total());
        assertEquals(List.of(Action.PASS, Action.BLOCK), result.history().stream()
                .filter(e -> e.report() != null).map(ResearchRun.Event::action).toList());
    }

    @Test void tenInvalidManuscriptCorrectionsThenOneFreshDispatchAtTheSameStep() throws Exception {
        var channel = new LocalChannel() {
            @Override String malformed(int index) { return COMPLETE.replace("\"done\":true", "\"draft\":" + index); }
            @Override String repair(int attempt) { return malformed(attempt); }
            @Override void inspect(Message message) {
                assertTrue(message.input().contains(last));
                assertTrue(message.instructions().contains("data.title"));
            }
        };
        var result = run(new OpeningStage(), channel, ignored -> {});
        assertEquals(List.of(1, 1), channel.steps);
        assertEquals(12, channel.requests.size());
        assertEquals(List.of(channel.malformed(10)), channel.retained);
        assertEquals(Status.BLOCKED, result.status());
        assertEquals(2, result.used());
        var events = result.history().stream().filter(e -> e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.BLOCK), events.stream().map(ResearchRun.Event::action).toList());
        var report = events.getFirst().report();
        assertEquals(Meaning.INCOMPLETE, report.meaning());
        assertTrue(report.receipts().isEmpty());
        assertTrue(report.localGaps().getFirst().contains("修正格式 10 次"));
        assertTrue(report.localGaps().getFirst().contains("data.title"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 7})
    void repeatedExhaustionReturnsUnadoptedProgressToTheSameCoordinator(int step) throws Exception {
        var ready = notebook.saveRun(id, ResearchRun.start(id, step).instruct("test", "请继续核对。"));
        var fresh = new ArrayList<Message>();
        var requests = new HashSet<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int node) {
                assertTrue(requests.add(request));
                assertFalse(independent);
                assertEquals(step, node);
                int attempt = (requests.size() - 1) % 11;
                assertEquals(step != 7 && attempt == 0, search);
                if (attempt == 0) {
                    fresh.add(message);
                    if (fresh.size() == 3) return BLOCKED;
                } else {
                    assertTrue(message.instructions().contains("第 " + attempt + " 次修正"));
                }
                return "{\"work\":\"draft-" + fresh.size() + "-" + attempt + "\"}";
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(step, new LocalStage()), p -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(150, TimeUnit.SECONDS);
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(List.of(Action.RETRY, Action.RETRY, Action.BLOCK), result.history().stream()
                    .filter(e -> e.report() != null).map(ResearchRun.Event::action).toList());
        }
        assertEquals(23, requests.size());
        assertEquals(1, applied.size());
        assertTrue(fresh.get(1).input().contains("draft-1-10"));
        assertTrue(fresh.get(1).input().contains("顶层缺少 status"));
        assertTrue(fresh.get(2).input().contains("draft-1-10"));
        assertTrue(fresh.get(2).input().contains("draft-2-10"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void optimizationRetryOnlyCarriesTheRejectedManuscriptWithARecognizedLocalDiagnostic(boolean trusted)
            throws Exception {
        int step = 3;
        var ready = notebook.saveRun(id, ResearchRun.start(id, step).instruct("test", "核对修订稿。"));
        String line = "修订稿第 19 行排版未通过，请核对该行的文字、公式定界符和命令后重新交稿。";
        String gap = trusted ? line : line + " FAKE_PRIVATE_MARKER";
        var stage = new LocalStage() {
            @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
                context.ensureCurrent();
                return main.meaning() == Meaning.COMPLETE ? Evidence.missing(context, gap)
                        : Evidence.awaiting(context, "待补充");
            }
        };
        var calls = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int node) {
                assertEquals(step, node);
                assertTrue(search);
                assertFalse(independent);
                calls.add(message);
                assertTrue(calls.size() <= 3);
                return calls.size() == 3 ? BLOCKED : COMPLETE.replace("done", "draft-" + calls.size());
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(step, stage), p -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(3, calls.size());
        }
        assertFalse(calls.getFirst().input().contains(line));
        assertEquals(trusted, calls.get(1).input().contains(line));
        assertEquals(trusted, calls.get(1).input().contains("draft-1"));
        assertEquals(trusted, calls.getLast().input().contains("draft-1"));
        assertEquals(trusted, calls.getLast().input().contains("draft-2"));
        assertFalse(calls.getLast().input().contains("FAKE_PRIVATE_MARKER"));
        assertEquals(revision, Stage.revisionOf(notebook, id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"准备独立复核材料", "保存复核记录", "核对独立意见", "整理回执"})
    void onlyTheLocalDiagnosisCanIdentifyAStageAfterVerification(String phase) {
        var pending = ResearchRun.start(id, 4).dispatch(revision, "rules");
        String request = pending.pending().id();
        for (String suffix : List.of("时读写失败，本轮未完成。", "时未能完成检查。")) {
            String notice = "本机" + phase + suffix;
            var event = pending.finish(request, StepReport.localRetry(revision, notice)).history().getLast();
            assertEquals(notice, ResearchPilot.localFailure(event));
            assertTrue(ResearchPilot.afterLocalVerification(event));
            assertTrue(event.report().receipts().isEmpty());
            var imitation = pending.finish(request, StepReport.unverified(revision, notice)).history().getLast();
            assertFalse(ResearchPilot.afterLocalVerification(imitation));
        }
        assertFalse(ResearchPilot.afterLocalVerification(pending.history().getLast()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptedReplyWithALocalFailureRecordsThePhaseAndRetriesWithoutExceptionText(boolean filesystem)
            throws Exception {
        int step = 3;
        var ready = notebook.saveRun(id, ResearchRun.start(id, step).instruct("test", "检查修订稿。"));
        var stage = new LocalStage() {
            @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
                if (main.meaning() == Meaning.BLOCKED) return Evidence.awaiting(context, "等待材料");
                if (filesystem) throw new java.nio.file.AccessDeniedException("PRIVATE_DIRECTORY");
                throw new IllegalArgumentException("PRIVATE_MESSAGE");
            }
        };
        var calls = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int node) {
                assertEquals(step, node);
                assertFalse(independent);
                calls.add(message);
                assertTrue(calls.size() <= 2);
                return calls.size() == 1 ? COMPLETE : BLOCKED;
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(step, stage), p -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(Status.BLOCKED, result.status());
        }
        var persisted = new Notebook(home, profile).run(id).orElseThrow();
        var failed = persisted.history().stream().filter(e -> e.action() == Action.RETRY).findFirst().orElseThrow();
        assertEquals(filesystem ? "本机核验稿件与证据时读写失败，本轮未完成。" : "本机核验稿件与证据时未能完成检查。",
                ResearchPilot.localFailure(failed));
        assertFalse(ResearchPilot.afterLocalVerification(failed));
        assertEquals("", ResearchPilot.localFailure(persisted.history().getLast()));
        assertTrue(failed.report().receipts().isEmpty());
        assertEquals(2, calls.size());
        assertFalse(failed.report().reply().contains("PRIVATE_"));
        assertFalse((calls.getLast().input() + calls.getLast().instructions()).contains("PRIVATE_"));
        assertEquals(revision, Stage.revisionOf(notebook, id));
    }

    @Test void renewedPermissionCannotRestoreThePreviousGrantsUnadoptedDraft() throws Exception {
        id = notebook.start(notebook.topics().add("Branches", "Can a tree have exactly one leaf?").id(), "", 1).id();
        notebook.saveDraft(id, 0, "Branches", "A nontrivial tree has at least two leaves.");
        revision = Stage.revisionOf(notebook, id);
        var first = new LocalChannel() {
            @Override String malformed(int index) { return "{\"data\":{\"draft\":\"private-retry-marker\"}}"; }
            @Override String repair(int attempt) { return malformed(attempt); }
        };
        var limit = run(new LocalStage(), first, p -> {});
        assertEquals(Status.LIMIT, limit.status());
        assertEquals(11, first.requests.size());
        assertEquals(List.of(first.malformed(10)), first.retained);
        notebook.saveRun(id, limit.extend(2));
        var next = new LocalChannel() {
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) {
                assertTrue(search);
                assertFalse(first.requests.contains(request));
                assertFalse((message.input() + message.instructions()).contains("private-retry-marker"));
                return new ResearchPilot.Response(BLOCKED, SEARCH);
            }
        };
        assertEquals(Status.BLOCKED, run(new LocalStage(), next, p -> {}).status());
    }

    @Test void escapedPrivateMaterialNeverEntersCorrectionsOrRetainedAttempts() throws Exception {
        var channel = new LocalChannel() {
            @Override String malformed(int index) { return "{\"data\":{\"note\":\"s\\u006b-FAKE_PRIVATE_MARKER\"}}"; }
            @Override String repair(int attempt) { return malformed(attempt); }
            @Override void inspect(Message message) {
                assertFalse((message.instructions() + message.input()).contains("FAKE_PRIVATE_MARKER"));
            }
        };
        var result = run(new LocalStage(), channel, ignored -> {});
        assertEquals(List.of(1, 1), channel.steps);
        assertEquals(1, channel.retained.size());
        assertFalse(channel.retained.getFirst().contains("FAKE_PRIVATE_MARKER"));
        for (var event : result.history()) {
            assertFalse(event.gaps().toString().contains("FAKE_PRIVATE_MARKER"));
            if (event.report() != null) assertFalse(event.report().reply().contains("FAKE_PRIVATE_MARKER"));
        }
        assertEquals(List.of(Meaning.BLOCKED), applied.stream().map(Stage.Answer::meaning).toList());
    }

    @Test void blindRepairKeepsItsRoleAndOnlyTheCorrectedStudyReachesTheCoordinator() throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 5).instruct("private", "私下指令仅给协调人"));
        var channel = new LocalChannel() {
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                 boolean independent, int step) throws IOException {
                assertTrue(independent && requests.add(request));
                assertEquals(5, step);
                assertFalse((message.input() + message.instructions()).contains("私下指令仅给协调人"));
                if (search) {
                    reservation = notebook.run(id).orElseThrow();
                    assertEquals(reservation.pending().calls().independent(), request);
                    assertEquals("Trees\nA singleton tree has no edges.", message.input());
                    return new ResearchPilot.Response("{\"draft\":\"DiscardedStudy\"}", SEARCH);
                }
                assertEquals(reservation, notebook.run(id).orElseThrow());
                assertTrue(message.input().contains("DiscardedStudy"));
                return new ResearchPilot.Response(COMPLETE.replace("\"done\":true", "\"study\":\"FinalStudy\""),
                        List.of());
            }

            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) {
                assertFalse(search || proofFiles);
                assertTrue(requests.add(request));
                assertEquals(5, step);
                assertEquals(reservation.pending().calls().coordinator(), request);
                assertTrue(message.input().contains("FinalStudy"));
                assertFalse(message.input().contains("DiscardedStudy"));
                return new ResearchPilot.Response(BLOCKED, List.of());
            }

            @Override public void remember(int step, UUID request, String current, String text, String evidence) {
                assertEquals(5, step);
                assertEquals(reservation.pending().calls().coordinator(), request);
                assertEquals(revision, current);
                assertEquals(BLOCKED, text);
                assertTrue(evidence.contains("FinalStudy"));
                assertFalse(evidence.contains("DiscardedStudy"));
                retained.add(text);
            }
        };
        var stage = new LocalStage() {
            @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
                context.ensureCurrent();
                assertTrue(blind.blindReadOnly() && blind.searched());
                assertEquals(context.run().pending().calls().independent().toString(), blind.requestId());
                assertEquals(SEARCH, blind.searchSources());
                assertEquals("FinalStudy", blind.data().path("study").textValue());
                applied.add(blind);
                return Evidence.awaiting(context, "待玩家核对");
            }
        };
        var result = run(stage, channel, ignored -> {});
        assertEquals(Status.BLOCKED, result.status());
        assertEquals(1, result.total());
        assertEquals(1, applied.size());
        assertEquals(3, channel.requests.size());
        assertEquals(List.of(BLOCKED), channel.retained);
    }

    @ParameterizedTest
    @EnumSource(value = ResearchPilot.Unavailable.Issue.class, names = {"CANCELLED", "CODEX_TURN_FAILED", "CODEX_INTERRUPTED"})
    void unknownDeliveryRetainsItsCauseAndSingleOriginalReservation(ResearchPilot.Unavailable.Issue cause)
            throws Exception {
        var channel = new LocalChannel() {
            @Override String repair(int attempt) throws IOException {
                throw ResearchPilot.Unavailable.unconfirmed(cause);
            }
        };
        var result = run(new LocalStage(), channel, ignored -> {});
        assertEquals(Status.UNKNOWN, result.status());
        assertEquals(channel.reservation.pending(), result.pending());
        assertEquals(ResearchRun.TransportIssue.valueOf(cause.name()), result.pendingIssue());
        assertEquals(channel.reservation.gaps(), result.gaps());
        assertEquals(0, result.total());
        assertEquals(1, channel.corrections);
        assertEquals(List.of(1), channel.steps);
        assertTrue(applied.isEmpty() && channel.retained.isEmpty());
    }

    @Test void pauseAtTheRepairBoundaryWithdrawsPermissionBeforeAnyCorrectionIsSent() throws Exception {
        var channel = new LocalChannel();
        var result = run(new LocalStage(), channel, progress -> {
            if (progress.activity().startsWith("正在修正交付格式"))
                assertDoesNotThrow(() -> channel.pilot.change(id, ResearchRun::pause));
        });
        assertEquals(Status.PAUSED, result.status());
        assertEquals(List.of(1), channel.steps);
        assertEquals(1, channel.requests.size());
        assertEquals(0, channel.corrections);
        assertTrue(applied.isEmpty() && channel.retained.isEmpty());
    }

    @Test void budgetRejectionDuringRepairStopsAfterTheAlreadyAcceptedAnswer() throws Exception {
        var channel = new LocalChannel() {
            @Override String repair(int attempt) throws IOException {
                throw ResearchPilot.Unavailable.budget();
            }
        };
        var result = run(new LocalStage(), channel, ignored -> {});
        assertEquals(Status.BLOCKED, result.status());
        assertEquals(Action.INTERRUPT, result.history().getLast().action());
        assertEquals(1, result.total());
        assertEquals(List.of(1), channel.steps);
        assertEquals(1, channel.corrections);
        assertTrue(applied.isEmpty() && channel.retained.isEmpty());
    }
}
