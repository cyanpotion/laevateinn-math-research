package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Offline scheduling and persistence with synthetic replies and isolated verifier contracts. */
@Timeout(180)
final class ResearchPilotFlowTest {
    private static final String TITLE = "Trees";
    private static final String BODY = "A singleton tree has no edges.";
    private static final String QUESTION = "How many edges does a finite tree have?";
    private static final String STEER = "请先核对退化情形。";
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final Set<String> FILES = new HashSet<>();
    private static final String BLOCKED = """
            {"status":"BLOCKED","summary":"缺少原始资料。","quote":"缺少原始资料。","gaps":["核对原文"],"data":{}}
            """;
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String id;
    private String revision;
    private final List<Meaning> applied = new ArrayList<>();

    @BeforeAll static void dependencies() throws IOException {
        var loader = new RuleLoader(PUBLIC);
        for (int step = 1; step <= 7; step++) {
            FILES.addAll(loader.snapshot(step, RuleLoader.Role.COORDINATOR).paths());
        }
    }

    @BeforeEach void prepare() throws IOException {
        Path rules = home.resolve("math_research_public");
        for (var name : FILES) {
            Files.createDirectories(rules.resolve(name).getParent());
            Files.copy(PUBLIC.resolve(name), rules.resolve(name));
        }
        profile = home.resolve("profile");
        notebook = new Notebook(home, profile);
        startPaper("Tree boundaries", QUESTION, ResearchRun.UNLIMITED);
    }

    private void startBoundedPaper(int limit) throws IOException {
        startPaper("A tree without edges", "Can a singleton tree have any edges?", limit);
    }

    private void startPaper(String title, String question, int limit) throws IOException {
        var paper = notebook.start(notebook.topics().add(title, question).id(), "", limit);
        assertTrue(Files.isDirectory(paper.directory().resolve(".git")));
        id = paper.id();
        notebook.saveDraft(id, 0, TITLE, BODY);
        revision = Stage.revisionOf(notebook, id);
    }

    private ResearchPilot pilot(Consumer<ResearchPilot.Progress> progress) {
        var stages = new HashMap<Integer, Stage>();
        for (int step = 1; step <= 6; step++) stages.put(step, new SyntheticStage());
        stages.put(7, new LessonsStage());
        return new ResearchPilot(notebook, home, profile, 1, stages, progress);
    }

    private class SyntheticStage implements Stage {
        @Override public String format(boolean independent) {
            return independent ? "data 中提供独立意见。" : "data 中提供本轮材料。";
        }

        @Override public String context(Context context) { return "主任务专用资料"; }

        @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
            context.ensureCurrent();
            applied.add(main.meaning());
            if (main.meaning() != Meaning.COMPLETE) return Evidence.missing(context, "待核对");
            int step = context.run().step();
            if (step == 5 || step == 6) {
                assertNotNull(blind);
                assertTrue(blind.blindReadOnly());
                assertTrue(blind.searched());
                assertEquals(step == 6, main.searched());
                assertNotEquals(main.requestId(), blind.requestId());
                assertEquals(blind.requestId(), blind.data().path("study").textValue());
            } else assertNull(blind);
            var checks = new HashSet<>(StepReport.required(step));
            if (step == 3) checks.add(Check.TARGET);
            var receipts = checks.stream().map(check -> {
                String source = check == Check.REVIEW || check == Check.BLIND ? blind.requestId() : main.requestId();
                return new Receipt(check, context.revision(), source, "fixture/" + source + "/" + check);
            }).toList();
            return new Evidence(context.revision(), receipts, List.of());
        }
    }

    private class LocalChannel implements ResearchPilot.Channel {
        final Set<UUID> requests = new HashSet<>();
        final List<Integer> main = new ArrayList<>(), blind = new ArrayList<>();
        final List<String> steering = new ArrayList<>();
        volatile boolean valid = true;
        boolean closed;
        private UUID lastReviewer;

        @Override public boolean valid() { return valid && !closed; }
        @Override public void close() { closed = true; }
        @Override public void steer(String text) { steering.add(text); }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int scheduledStep)
                throws IOException {
            assertTrue(requests.add(request));
            var persisted = notebook.run(id).orElseThrow();
            assertEquals(Status.PENDING, persisted.status());
            int step = persisted.step();
            assertEquals(step, scheduledStep);
            if (independent) {
                blind.add(step);
                assertTrue(search);
                assertEquals(TITLE + "\n" + BODY, message.input());
                for (String hidden : List.of(QUESTION, STEER, "主任务专用资料", id)) {
                    assertFalse(message.instructions().contains(hidden));
                }
                lastReviewer = request;
                return review(step, request);
            }
            main.add(step);
            // The supplementary report uses the step-five writer policy even when scheduled at six.
            assertEquals(step <= 3 || step == 6 && !message.instructions().contains("本轮仅补审"), search);
            if (step == 5 || step == 6) {
                assertNotNull(lastReviewer);
                assertTrue(message.input().contains(lastReviewer.toString()));
                lastReviewer = null;
            }
            return answer(step, message);
        }

        String review(int step, UUID request) {
            return completed(step, true, "{\"study\":\"" + request + "\"}");
        }

        String answer(int step, Message message) throws IOException {
            if (step != 7) return completed(step, false, "{}");
            var binding = Pattern.compile("经验绑定码 ([0-9a-f-]{36})").matcher(message.input());
            assertTrue(binding.find());
            return completed("""
                    {"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s","anchor":"%s","judgment":"起初认为所有树都有边。",
                     "discovery":"单顶点树没有边，原说法缺少条件。","scope":"允许只有一个顶点的有限树。",
                     "nextCheck":"先检查只有一个顶点的边界情形。"}
                    """.formatted(binding.group(1), BODY));
        }
    }

    private static String completed(int step, boolean independent, String data) {
        if (step != 4 && step != 6) return completed(data);
        String conclusion = step == 4 ? "本版全文所有数学结论均已完成形式化证明。"
                : independent ? "本版全篇参考文献及引用的独立盲核已完成。"
                : "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        return completed(conclusion, conclusion, data);
    }

    private static String completed(String data) {
        return completed("本轮核对完成。", "核对完成。", data);
    }

    private static String completed(String summary, String quote, String data) {
        return """
                {"status":"COMPLETE","summary":"%s","quote":"%s","gaps":[],"data":%s}
                """.formatted(summary, quote, data);
    }

    private ResearchRun run(ResearchPilot pilot, LocalChannel channel) throws Exception {
        var result = pilot.start(notebook.run(id).orElseThrow(), 70, revision, channel)
                .toCompletableFuture().get(150, TimeUnit.SECONDS);
        assertFalse(pilot.active(id));
        assertTrue(channel.closed);
        assertEquals(result, new Notebook(home, profile).run(id).orElseThrow());
        return result;
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "pause", "authorized"})
    void queuedPaperOnlyAcceptsInstructionsFromItsOwnGrant(String action) throws Exception {
        var other = notebook.start(notebook.topics().add("Polygons", "How many sides has a square?").id(), "");
        var release = new CompletableFuture<Void>();
        var entered = new CountDownLatch(1);
        var first = new LocalChannel() {
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                entered.countDown();
                release.join();
                assertFalse(message.input().contains(STEER));
                return BLOCKED;
            }
        };
        var second = new LocalChannel() {
            @Override String answer(int step, Message message) {
                if (!action.equals("pause")) assertTrue(message.input().contains(STEER));
                return BLOCKED;
            }
        };
        try (var pilot = pilot(ignored -> {})) {
            var running = pilot.start(notebook.run(other.id()).orElseThrow(), 70,
                    Stage.revisionOf(notebook, other.id()), first).toCompletableFuture();
            var ready = notebook.run(id).orElseThrow();
            var queued = pilot.start(ready, 70, revision, second).toCompletableFuture();
            ResearchRun saved;
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                var window = new Notebook(home, profile);
                saved = switch (action) {
                    case "local" -> window.saveRun(id, ready.instruct("local", STEER));
                    case "pause" -> window.saveRun(id, window.saveRun(id, ready.pause()).resume());
                    case "authorized" -> pilot.instruct(id, STEER);
                    default -> throw new AssertionError(action);
                };
            } finally {
                release.complete(null);
            }
            running.get(10, TimeUnit.SECONDS);
            if (action.equals("authorized")) {
                queued.get(10, TimeUnit.SECONDS);
                assertEquals(List.of(1), second.main);
            } else {
                var failure = assertThrows(ExecutionException.class, () -> queued.get(10, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, failure.getCause());
                assertTrue(second.main.isEmpty());
                assertEquals(saved, new Notebook(home, profile).run(id).orElseThrow());
            }
        } finally {
            release.complete(null);
        }
    }

    @ParameterizedTest(name = "journal policy unchecked = {0}")
    @ValueSource(booleans = {false, true})
    void futureAuthorDutiesDoNotExcuseAnUncheckedJournalPolicy(boolean unchecked) throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 2).instruct("survey", "核查选刊政策"));
        String summary = "选刊完成。投稿前作者须核实全文并披露 AI 使用。上述义务尚未声明为已履行。"
                + (unchecked ? "政策尚未核查。" : "");
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) {
                // After an incomplete policy survey the next turn is still a real journal stage.
                if (main.size() > 1) return """
                        {"status":"BLOCKED","summary":"是否改投另一家期刊？","quote":"改投另一家期刊",
                         "gaps":["是否改投另一家期刊？"],"data":{"playerDecision":"VENUE"}}
                        """;
                assertEquals(2, step);
                var survey = JournalStageTest.sample();
                survey.putObject("selfCheck").put("policy", !unchecked).put("cost", true).put("fit", true);
                return """
                        {"status":"COMPLETE","summary":"%s","quote":"选刊完成。","gaps":[],"data":%s}
                        """.formatted(summary, survey);
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                String reply = send(request, message, search, independent, step);
                return new ResearchPilot.Response(reply, List.of("https://synthetic.invalid/evidence"));
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(notebook, home, profile, 1,
                Map.of(2, new JournalStage(), 3, new SyntheticStage()), ignored -> {})) {
            result = run(pilot, channel);
        }
        var event = result.history().stream().filter(e -> e.step() == 2 && e.report() != null).findFirst().orElseThrow();
        assertEquals(summary, event.report().reply());
        var desk = new VenueAutomation(notebook, id, 1, home, profile);
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        if (unchecked) {
            assertEquals(List.of(2, 2), channel.main);
            assertEquals(Action.RETRY, event.action());
            assertTrue(event.report().localGaps().stream().anyMatch(gap -> gap.contains("选刊答复尚未完成")));
            assertTrue(event.report().receipts().isEmpty());
            assertFalse(desk.hasRecord());
            assertTrue(desk.registered().isEmpty());
            assertTrue(notebook.store().readEvidence(id, JournalStage.FILE).isEmpty());
            assertTrue(notebook.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
        } else {
            assertEquals(List.of(2, 3), channel.main);
            assertEquals(Action.PASS, event.action());
            assertEquals(5, event.report().receipts().size());
            assertEquals(Set.of(Check.JOURNAL, Check.POLICY, Check.CAPACITY, Check.COST, Check.ESTIMATE),
                    event.report().receipts().stream().map(Receipt::check).collect(Collectors.toSet()));
            assertFalse(desk.deskPlan().checkedSlot().submitted());
            var context = new Stage.Context(notebook, home, profile, result, 1, 70, revision);
            assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        }
    }

    private RuleSelection privateRules() throws IOException {
        var library = Files.createDirectory(home.resolve("my-local-library"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Local only\nCheck isolated vertices.\nVerify vertex degrees.");
        var selection = new RuleSelection(home, profile);
        selection.choosePrivate(library);
        selection.approve(selection.preview("MEMORY.md", "2"));
        return selection;
    }

    @Test void currentPrivateSelectionSendsOnlyApprovedLinesAndPersistsOnlyItsDigest() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            privateRules();
            var snapshot = RuleLoader.selected(home, profile).snapshot(1, RuleLoader.Role.COORDINATOR);
            var channel = new LocalChannel() {
                @Override String answer(int step, Message message) throws IOException {
                    assertEquals(snapshot.digest(), notebook.run(id).orElseThrow().pending().rulesVersion());
                    assertTrue(message.instructions().contains("Check isolated vertices."));
                    for (String hidden : List.of("my-local-library", "MEMORY.md", "Local only",
                            "Verify vertex degrees.", snapshot.digest())) {
                        assertFalse((message.instructions() + message.input()).contains(hidden));
                    }
                    return BLOCKED;
                }
            };
            var stopped = run(pilot, channel);
            assertEquals(List.of(1), channel.main);
            assertEquals(snapshot.digest(), stopped.history().getLast().attempt().rulesVersion());
            assertTrue(RuleHistory.sources(profile, 1, snapshot.digest()).isEmpty());
        }
    }

    @Test void revokedPrivateRuleCannotSilentlyUseAnAvailablePublicRule() throws Exception {
        var selection = privateRules();
        selection.revoke("MEMORY.md");
        try (var pilot = pilot(ignored -> { })) {
            var channel = new LocalChannel();
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, () -> run(pilot, channel)).getCause());
            assertTrue(channel.requests.isEmpty());
            assertTrue(notebook.run(id).orElseThrow().history().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"same", "expanded", "revoked", "edited"})
    void onlyAnUnchangedPrivateApprovalCanContinueAfterReservation(String change) throws Exception {
        var selection = privateRules();
        var rules = RuleLoader.selected(home, profile);
        var before = rules.snapshot(1, RuleLoader.Role.COORDINATOR);
        var approval = rules.selectionRevision();
        var changes = new AtomicInteger();
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) {
                assertEquals("same", change);
                assertTrue(message.instructions().contains("Check isolated vertices."));
                assertFalse((message.instructions() + message.input()).contains("Local only"));
                assertFalse((message.instructions() + message.input()).contains("Verify vertex degrees."));
                // This private fixture grants only step one. Stop at its reply.
                return BLOCKED;
            }
        };
        try (var pilot = pilot(progress -> {
            if (progress.activity().equals("研究与公开检索")) {
                changes.incrementAndGet();
                assertDoesNotThrow(() -> {
                    if (change.equals("revoked")) selection.revoke("MEMORY.md");
                    if (change.equals("edited")) Files.writeString(selection.status().root().resolve("MEMORY.md"),
                            "Local only, edited\nCheck isolated vertices.\nVerify vertex degrees.");
                    selection.approve(selection.preview("MEMORY.md", change.equals("expanded") ? "2-3" : "2"));
                });
            }
        })) {
            var stopped = run(pilot, channel);
            assertEquals(1, changes.get());
            var event = stopped.history().getLast();
            assertEquals(before.digest(), event.attempt().rulesVersion());
            assertEquals(change.equals("same") || change.equals("edited"), approval.equals(rules.selectionRevision()));
            assertEquals(change.equals("same") || change.equals("revoked"),
                    before.equals(rules.snapshot(1, RuleLoader.Role.COORDINATOR)));
            if (change.equals("same")) {
                assertEquals(List.of(1), channel.main);
                assertEquals(1, channel.requests.size());
                assertEquals(1, stopped.total());
                assertEquals(Action.BLOCK, event.action());
            } else {
                assertEquals(Action.REJECT, event.action());
                assertEquals(0, stopped.total());
                assertTrue(channel.requests.isEmpty());
                assertTrue(applied.isEmpty());
            }
        }
    }

    @Test void changingToPublicWhileWaitingCannotApplyOrAutomaticallyRetryThePrivateReply() throws Exception {
        var selection = privateRules();
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                selection.useBundled();
                return completed("{}");
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(List.of(1), channel.main);
            assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(1, stopped.used());
            assertTrue(applied.isEmpty());
        }
    }

    @Test void onlyLocalCodeCanBindTheSupplementaryReviewAndProofDraftToPrivateRules() throws Exception {
        var policies = new ResearchPilot.Policies("review", "proof", true);
        var main = JsonNodeFactory.instance.objectNode();
        main.putObject("proofDraft").putObject("data");
        var independent = JsonNodeFactory.instance.objectNode();
        policies.bindPrivate(main, false);
        policies.bindPrivate(independent, true);
        assertEquals("review", main.path("reviewRules").textValue());
        assertEquals("review", independent.path("reviewRules").textValue());
        assertEquals("proof", main.path("proofDraft").path("rulesVersion").textValue());
        assertThrows(IOException.class, () -> policies.bindPrivate(independent.put("reviewRules", "forged"), true));
        main.remove("reviewRules");
        assertThrows(IOException.class, () -> policies.bindPrivate(main, false));
    }

    @Test void privateSupplementDispatchKeepsDigestsAndTheOtherRoleOutOfBothPrompts() throws Exception {
        ReferenceStageTest.privateRules(home, profile);
        var rules = RuleLoader.selected(home, profile);
        var proof = rules.snapshot(4, RuleLoader.Role.COORDINATOR);
        var review = rules.scoringSnapshot(5, RuleLoader.Role.COORDINATOR);
        var audit = rules.snapshot(6, RuleLoader.Role.COORDINATOR);
        notebook.saveRun(id, ResearchRun.start(id, 6).instruct("audit", STEER));
        String independentSheet = ReviewMalformedReplyTest.review(notebook, id, home, profile, true);
        String corrected = completed("""
                {"excerpt":"%s","impact":"已复核单顶点树的边数。","clear":true,"resolutions":[],"replacement":null}
                """.formatted(BODY));
        String misquoted = corrected.replace(BODY, "A singleton tree has one edge.");
        var channel = new LocalChannel() {
            @Override String review(int step, UUID request) {
                // Retain the cross-role marker on a valid independent sheet.
                return independentSheet.replace("\"R1\"", "\"" + request + "\"");
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var prompt = message.instructions() + message.input();
                assertEquals(audit.digest(), notebook.run(id).orElseThrow().pending().rulesVersion());
                assertTrue(prompt.contains("EditionReview"));
                assertEquals(independent, prompt.contains("EditionReader"));
                assertEquals(!independent, prompt.contains("EditionEditor"));
                assertEquals(!independent, prompt.contains("EditionProof"));
                for (var hidden : List.of("LocalOnly", "audit-rules", "reviewRules", "rulesVersion",
                        proof.digest(), review.digest(), audit.digest())) {
                    assertFalse(prompt.contains(hidden));
                }
                if (message.input().endsWith(misquoted)) {
                    assertEquals(6, step);
                    assertFalse(independent || search);
                    assertTrue(requests.add(request));
                    assertTrue(message.instructions().contains("协调者的 data.excerpt 与本版不符"));
                    return corrected;
                }
                return super.send(request, message, search, independent, step);
            }

            @Override String answer(int step, Message message) { return misquoted; }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(List.of(6), channel.blind, stopped.gaps()::toString);
            assertEquals(List.of(6), channel.main, stopped.gaps()::toString);
            assertEquals(3, channel.requests.size());
            // Both corrected and original sheets omit private digests. Local validation reaches the build check.
            assertTrue(stopped.gaps().contains(ReferenceStageInventory.UnavailableBuild.GUIDANCE), stopped.gaps()::toString);
            assertEquals(Status.BLOCKED, stopped.status());
        }
    }

    @Test void changingOnlyThePrivateProofPolicyDuringSupplementStopsTheCoordinator() throws Exception {
        var selection = ReferenceStageTest.privateRules(home, profile);
        var proof = selection.status().root().resolve("Proof.md");
        notebook.saveRun(id, ResearchRun.start(id, 6).instruct("audit", STEER));
        var channel = new LocalChannel() {
            @Override String review(int step, UUID request) {
                assertDoesNotThrow(() -> Files.writeString(proof, "LocalOnly\nDifferentProof"));
                return super.review(step, request);
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(List.of(6), channel.blind);
            assertTrue(channel.main.isEmpty());
            assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
            assertEquals(1, stopped.used());
            assertFalse(stopped.gaps().toString().contains("Proof.md"));
        }
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void recoveryOfAnEditedDraftCommissionsProofBeforeAnyFurtherReview(int editedAt) throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            var blocked = run(pilot, new LocalChannel() {
                @Override String answer(int step, Message message) throws IOException {
                    if (step == editedAt) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                    return super.answer(step, message);
                }
            });
            assertEquals(Status.BLOCKED, blocked.status());
            assertEquals(editedAt, blocked.step());
            notebook.saveDraft(id, 1, TITLE, BODY + " In particular, its edge set is empty.");
            revision = Stage.revisionOf(notebook, id);
            notebook.saveRun(id, blocked.recover());
        }
        notebook = new Notebook(home, profile);
        int before = notebook.run(id).orElseThrow().history().size();
        try (var pilot = pilot(ignored -> { })) {
            var channel = new LocalChannel() {
                @Override public String send(UUID request, Message message, boolean search,
                                             boolean independent, int step) throws IOException {
                    if (independent) {
                        blind.add(step);
                        throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                    }
                    return super.send(request, message, search, false, step);
                }
            };
            var after = run(pilot, channel);
            assertEquals(List.of(4), channel.main);
            assertEquals(List.of(editedAt), channel.blind);
            assertEquals(Action.REPROVE, after.history().get(before).action());
            assertEquals(Action.DISPATCH, after.history().get(before + 1).action());
            assertEquals(4, after.history().get(before + 1).step());
            assertEquals(revision, after.history().get(before + 1).attempt().revision());
            assertEquals(editedAt, after.step());
        }
    }

    @Test void sevenStepsUseTwoDistinctReviewRoundsAndBlindInputsThenWriteTheActualLesson() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            pilot.instruct(id, STEER);
            var channel = new LocalChannel();
            var result = run(pilot, channel);
            assertEquals(Status.SHELVED, result.status(), result.gaps()::toString);
            assertEquals(List.of(1, 2, 3, 4, 5, 5, 6, 7), channel.main);
            assertEquals(List.of(5, 5, 6), channel.blind);
            assertEquals(8, result.total());
            assertEquals(11, channel.requests.size());
            assertEquals(7, result.history().stream().filter(e -> e.action() == Action.PASS).count());
            var library = new RuleLoader(home.resolve("math_research_public"));
            for (int step = 1; step <= 7; step++) {
                var snapshot = library.snapshot(step, RuleLoader.Role.COORDINATOR);
                assertEquals(snapshot.hashes(), RuleHistory.sources(profile, step, snapshot.digest()).orElseThrow());
            }
            var lesson = new LessonBook(home).inspect(notebook.store(), id, 1);
            assertEquals(1, lesson.lessons().size());
            assertTrue(lesson.indexed() && lesson.checklistReady());
        }
    }

    @Test void missingSearchEvidenceInterruptsStepFiveBeforeTheCoordinatorOrAnyAssessment() throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 5).instruct("private", STEER));
        var channel = new LocalChannel() {
            @Override public ResearchPilot.Response sendObserved(UUID key, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                // A completed-looking answer cannot override the transport's missing search receipt.
                send(key, message, search, independent, step);
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(5, stopped.step());
            assertEquals(1, stopped.used());
            assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
            assertTrue(stopped.gaps().stream().anyMatch(gap -> gap.contains("检索凭据")));
            assertEquals(List.of(5), channel.blind);
            assertTrue(channel.main.isEmpty());
            assertTrue(applied.isEmpty());
        }
    }

    @Test void searchPagesStayWithTheirRequestAndManuscriptLocationsStayOutOfInstructions() throws Exception {
        var pending = ResearchRun.start(id, 6).dispatch(revision, "previous");
        notebook.saveRun(id, pending.finish(pending.pending().id(), StepReport.unverified(revision, "须重查来源")));
        var pages = List.of("https://example.org/reviewer", "https://example.org/coordinator");
        var stage = new SyntheticStage() {
            @Override public String material(Context c, boolean independent) {
                return independent ? "独立定位 R1" : "主任务定位 C1";
            }
            @Override public Evidence apply(Context c, Answer main, Answer blind) {
                assertEquals(List.of(pages.get(0)), blind.searchSources());
                assertEquals(List.of(pages.get(1)), main.searchSources());
                assertNotEquals(main.requestId(), blind.requestId());
                assertFalse(main.toString().contains("example.org"));
                return Evidence.awaiting(c, "测试已核对两份来源。");
            }
        };
        var channel = new LocalChannel() {
            @Override public ResearchPilot.Response sendObserved(UUID key, Message message, boolean search,
                                                                  boolean independent, int step) {
                assertEquals(6, step);
                assertTrue(search && requests.add(key));
                assertTrue(message.input().contains(independent ? "独立定位 R1" : "主任务定位 C1"));
                assertFalse(message.input().contains(independent ? "主任务定位 C1" : "独立定位 R1"));
                assertFalse(message.input().contains("example.org/reviewer"));
                assertFalse(message.instructions().contains("独立定位 R1") || message.instructions().contains("主任务定位 C1"));
                var urls = new ArrayList<>(List.of(pages.get(independent ? 0 : 1)));
                var answer = new ResearchPilot.Response(completed(step, independent,
                        "{\"searchSources\":[\"https://example.org/fake\"]}"), urls);
                urls.clear();
                assertFalse(answer.toString().contains("example.org"));
                return answer;
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(6, stage), ignored -> { })) {
            var result = run(pilot, channel);
            assertEquals(2, channel.requests.size());
            assertTrue(result.gaps().contains("测试已核对两份来源。"), result.gaps()::toString);
        }
    }

    @Test void privateExcerptFailsBeforeARequestIsSent() throws Exception {
        var pending = ResearchRun.start(id, 6).dispatch(revision, "previous");
        notebook.saveRun(id, pending.finish(pending.pending().id(), StepReport.unverified(revision, "须重查来源")));
        var stage = new SyntheticStage() {
            @Override public String material(Context c, boolean independent) {
                return "通讯作者邮箱: nobody@example.org";
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(6, stage), ignored -> { })) {
            var channel = new LocalChannel();
            var result = run(pilot, channel);
            assertTrue(channel.requests.isEmpty());
            assertEquals(1, result.total(), "Only the earlier setup round was accepted");
            assertFalse(result.gaps().toString().contains("example.org"));
        }
    }

    @Test void neitherRoleCanOverruleAnUnfinishedConclusionEvenWithAllLocalChecks() throws Exception {
        var channel = new LocalChannel() {
            @Override String review(int step, UUID request) {
                String result = super.review(step, request);
                if (step != 5) return result;
                return switch (blind.size()) {
                    // A clean first opinion establishes the prior review, so subsequent vetoes
                    // cannot be attributed to the two-round minimum.
                    case 2 -> result.replace("本轮核对完成。", "本轮核对完成。仍有一条建设性意见。");
                    case 3 -> result.replace("\"gaps\":[]", "\"gaps\":[\"补充单顶点反例\"]");
                    case 4 -> result.replace("\"COMPLETE\"", "\"INCOMPLETE\"");
                    default -> result;
                };
            }

            @Override String answer(int step, Message message) throws IOException {
                if (step == 5 && blind.size() >= 2 && blind.size() <= 4) {
                    assertTrue(message.input().contains("独立复核尚未完成"));
                }
                if (step == 5 && blind.size() == 5) {
                    return completed("{}").replace("本轮核对完成。", "本轮核对完成。修订稿尚未完成。");
                }
                if (step == 6) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                return super.answer(step, message);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            var reviews = result.history().stream().filter(e -> e.step() == 5 && e.report() != null).toList();
            assertEquals(List.of(Action.RETRY, Action.RETRY, Action.RETRY, Action.RETRY, Action.RETRY, Action.PASS),
                    reviews.stream().map(ResearchRun.Event::action).toList());
            for (var review : reviews) {
                assertEquals(Meaning.COMPLETE, review.report().meaning());
                if (review.report().localGaps().isEmpty()) {
                    assertEquals(StepReport.required(5).size(), review.report().receipts().size());
                }
            }
            assertTrue(reviews.getFirst().report().positiveConclusion(5));
            for (var rejected : reviews.subList(1, 4)) {
                assertFalse(rejected.report().positiveConclusion(5));
                assertTrue(rejected.report().receipts().isEmpty());
                assertEquals(List.of(ResearchPilot.INDEPENDENT_INCOMPLETE), rejected.report().localGaps());
            }
            assertTrue(reviews.get(1).report().unresolved().contains("本轮核对完成。仍有一条建设性意见。"));
            assertTrue(reviews.get(2).report().unresolved().contains("补充单顶点反例"));
            var unfinished = reviews.get(4).report();
            assertTrue(unfinished.unresolved().isEmpty());
            assertFalse(unfinished.positiveConclusion(5));
            assertTrue(reviews.getLast().report().positiveConclusion(5));
            assertEquals(6, result.step());
            assertEquals(Status.BLOCKED, result.status());
        }
    }

    @Test void supplementaryReviewerMustClearTheReviewPolicyAndCanOnlyRetainAnArchivalCommit() throws Exception {
        var pending = ResearchRun.start(id, 6).dispatch(revision, "previous");
        notebook.saveRun(id, pending.finish(pending.pending().id(), StepReport.unverified(revision, "须补审")));
        var channel = new LocalChannel() {
            @Override String review(int step, UUID request) {
                if (blind.size() > 1) return super.review(step, request);
                return completed("{\"study\":\"" + request + "\",\"reviewRules\":\"supplementary\"}")
                        .replace("本轮核对完成。", "本轮核对完成。仍有建设性意见。");
            }

            @Override String answer(int step, Message message) throws IOException {
                if (main.size() == 1) return completed(step, false, "{}");
                if (main.size() == 2) return BLOCKED;
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            var reports = result.history().stream().filter(e -> e.report() != null).toList();
            assertEquals(3, reports.size());
            var audit = reports.get(1);
            assertEquals(Action.RETRY, audit.action());
            assertTrue(audit.report().unresolved().contains("本轮核对完成。仍有建设性意见。"));
            assertEquals(List.of(Check.COMMIT), audit.report().receipts().stream().map(Receipt::check).toList());
            // The model's BLOCKED reply cannot park a mandatory audit. The next delivery refusal can.
            assertEquals(Action.RETRY, reports.get(2).action());
            assertEquals(Meaning.INCOMPLETE, reports.get(2).report().meaning());
            assertEquals(Action.INTERRUPT, result.history().getLast().action());
        }
    }

    @Test void proofDispatchPreservesTheLastNumberedLineAndReceivesTheEntireLargeInventory() throws Exception {
        var data = JsonNodeFactory.instance.objectNode();
        var claims = data.putArray("claims");
        var body = new StringBuilder();
        for (int i = 1; i <= 10_001; i++) {
            if (i > 1) body.append("\r\n");
            String statement = i + " is equal to " + i + ".";
            body.append(statement);
            claims.addObject().put("line", i).put("statement", statement).put("target", "identity_" + i)
                    .put("premises", "无").put("evidenceLine", i);
        }
        notebook.saveDraft(id, 1, TITLE, body.toString());
        revision = Stage.revisionOf(notebook, id);
        notebook.saveRun(id, ResearchRun.start(id, 4).instruct("proof", STEER));
        String reply = completed(4, false, data.toString());
        assertTrue(reply.length() > 1 << 20);
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) {
                assertTrue(message.input().contains("本版正文共 10001 行"));
                assertTrue(message.input().contains("L10001\\t10001 is equal to 10001."));
                assertTrue(message.input().contains(STEER));
                return reply;
            }
        };
        var stage = new SyntheticStage() {
            @Override public Evidence apply(Context context, Answer main, Answer blind) {
                assertEquals(data, main.data());
                return Evidence.awaiting(context, "等待本机核对全清单。");
            }
        };
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(4, stage), ignored -> {})) {
            var result = run(pilot, channel);
            assertEquals(List.of(4), channel.main);
            assertEquals(Status.BLOCKED, result.status());
            assertTrue(result.gaps().contains("等待本机核对全清单。"));
        }
    }

    @Test void proofContinuationRetainsSpecificModelGapsAlongsideTheLocalFinding() throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 4).instruct("proof", STEER));
        var saved = new ArrayList<String>();
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                if (!saved.isEmpty()) throw ResearchPilot.Unavailable.budget();
                return """
                        {"status":"INCOMPLETE","summary":"有待补证。","quote":"有待补证。",
                         "gaps":["须独立枚举有序对。","核对全长加权求和。"],"data":{}}
                        """;
            }
            @Override public void remember(int step, UUID request, String revision, String text, String diagnostics) {
                saved.add(diagnostics);
            }
        };
        try (var pilot = pilot(ignored -> {})) {
            run(pilot, channel);
            assertEquals(List.of("须独立枚举有序对。\n核对全长加权求和。\n待核对"), saved);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void proofBudgetOnlyConsumesATurnIfARequestWasAlreadyAccepted(boolean accepted) throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 4).instruct("proof", STEER));
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                throw accepted ? ResearchPilot.Unavailable.budget(ResearchPilot.Delivery.ACCEPTED)
                        : ResearchPilot.Unavailable.budget();
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(List.of(4), channel.main);
            assertEquals(accepted ? Action.INTERRUPT : Action.REJECT, stopped.history().getLast().action());
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(accepted ? 1 : 0, stopped.used());
            assertTrue(stopped.gaps().getLast().contains("本机预算不足"));
            assertTrue(applied.isEmpty());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "5, NO_SOURCE, 10, false", "6, NO_SOURCE, 10, false",
            "5, SEARCH_PAGES_ONLY, 10, false", "6, SEARCH_PAGES_ONLY, 10, false",
            "5, NO_SOURCE, 1, true", "5, SEARCH_PAGES_ONLY, 1, true", "5, SEARCH_PAGES_ONLY, 1, false"
    })
    void completedBlindSearchWithoutSourcesRequiresANewReaderBeforeCoordination(
            int step, ResearchPilot.Unavailable.Issue missing, int limit, boolean renew) throws Exception {
        startBoundedPaper(limit);
        notebook.saveRun(id, ResearchRun.start(id, step, limit).instruct("review", STEER));
        var channel = new LocalChannel() {
            @Override public boolean continueVerification() { return renew; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int task)
                    throws IOException {
                String result = super.send(request, message, search, independent, task);
                if (independent && blind.size() == 1)
                    throw ResearchPilot.Unavailable.accepted(missing);
                return result;
            }
            @Override String answer(int task, Message message) throws IOException {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            if (limit == 1 && !renew) {
                assertEquals(Status.LIMIT, result.status());
                assertEquals(1, channel.requests.size());
                assertEquals(List.of(step), channel.blind);
                assertTrue(channel.main.isEmpty());
                return;
            }
            assertEquals(Action.INTERRUPT, result.history().getLast().action());
            assertEquals(List.of(step, step), channel.blind);
            assertEquals(List.of(step), channel.main);
            assertEquals(3, channel.requests.size());
            var missed = result.history().get(2);
            assertEquals(Action.RETRY, missed.action());
            assertTrue(missed.report().receipts().isEmpty());
            assertTrue(missed.gaps().stream().anyMatch(gap -> gap.contains("网页来源")));
            assertEquals(2, result.total());
            assertNull(missed.instructionReceipt());
            assertEquals(limit == 1 ? 2 : 1, result.group());
            if (limit == 1) assertEquals(Action.EXTEND, result.history().get(3).action());
        }
    }

    @Test void missingCitationSourcesFromWriterDoNotAdoptTheBlindOpinionOrSpendBeyondTheGroup() throws Exception {
        prepareFinalAuditAttempt();
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                throw ResearchPilot.Unavailable.withheld(12, 7, ResearchPilot.Unavailable.Issue.NO_SOURCE);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            assertEquals(List.of(6), channel.blind);
            assertEquals(List.of(6), channel.main);
            assertEquals(Status.LIMIT, result.status());
            assertEquals(Action.RETRY, result.history().getLast().action());
            assertTrue(result.history().getLast().report().receipts().isEmpty());
            assertTrue(applied.isEmpty());
        }
    }

    private void prepareFinalAuditAttempt() throws IOException {
        // Start with nine recorded unsuccessful audits. Exercise the final pair through the real scheduler.
        startBoundedPaper(10);
        String rules = new RuleLoader(home.resolve("math_research_public"))
                .snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var audit = ResearchRun.start(id, 6, 10);
        for (int i = 1; i < audit.limit(); i++) {
            audit = audit.dispatch(revision, rules);
            audit = audit.finish(audit.pending().id(), StepReport.unverified(revision, "缺独立复核。"));
        }
        notebook.saveRun(id, audit);
    }

    @Test void acceptedBlindReviewConsumesTheLastSlotOnceIfTheCoordinatorIsRejected() throws Exception {
        prepareFinalAuditAttempt();
        class RejectedCoordinator extends LocalChannel {
            @Override String answer(int step, Message message) throws IOException {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        }
        var channel = new RejectedCoordinator();
        try (var pilot = pilot(ignored -> { })) {
            var stopped = run(pilot, channel);
            assertEquals(List.of(6), channel.blind);
            assertEquals(List.of(6), channel.main);
            assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(10, stopped.total());
            assertTrue(applied.isEmpty());
        }
        notebook = new Notebook(home, profile);
        try (var pilot = pilot(ignored -> { })) {
            var limit = pilot.change(id, ResearchRun::recover);
            assertEquals(Status.LIMIT, limit.status());
            assertEquals(10, limit.used());
            var next = new RejectedCoordinator();
            assertThrows(IOException.class, () -> pilot.start(limit, 70, revision, next));
            assertTrue(next.requests.isEmpty());
            pilot.change(id, ResearchRun::extend);
            var resumed = run(pilot, next);
            assertEquals(List.of(6), next.blind);
            assertEquals(List.of(6), next.main);
            assertEquals(Action.INTERRUPT, resumed.history().getLast().action());
            assertTrue(next.requests.stream().noneMatch(channel.requests::contains));
            assertEquals(2, resumed.group());
            assertEquals(1, resumed.used());
            assertEquals(11, resumed.total());
        }
    }

    @Test void earlyStopsConsumeExactlyOneGroupAndOnlyAnExplicitExtensionAllowsAnotherRequest() throws Exception {
        startBoundedPaper(10);
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) {
                if (main.size() > 1) assertTrue(message.input().contains("验收未通过"));
                return """
                        {"status":"INCOMPLETE","summary":"仅有提纲。","quote":"仅有提纲。","gaps":["未写正文"],"data":{}}
                        """;
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var limit = run(pilot, channel);
            assertEquals(Status.LIMIT, limit.status());
            assertEquals(10, channel.requests.size());
            assertEquals(10, limit.used());
            assertEquals(1, limit.step());
        }
        try (var reopened = pilot(ignored -> { })) {
            var next = new LocalChannel() {
                @Override String answer(int step, Message message) { return BLOCKED; }
            };
            assertThrows(IOException.class, () -> reopened.start(notebook.run(id).orElseThrow(), 70, revision, next));
            assertTrue(next.requests.isEmpty());
            reopened.change(id, ResearchRun::extend);
            var result = run(reopened, next);
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(2, result.group());
            assertEquals(1, result.used());
            assertEquals(11, result.total());
            var stored = notebook.run(id).orElseThrow().history().getLast().report();
            assertEquals(List.of("核对原文", "待核对"), stored.unresolved());
            assertEquals(List.of("待核对"), stored.localGaps());
        }
    }

    @Test void liveSteerReceiptsAreImmutableAndConfinedToTheCurrentPaperAndTurn() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            var acknowledgements = new ArrayList<Runnable>();
            var channel = new LocalChannel() {
                @Override public void steer(UUID request, String text, Runnable acknowledged) {
                    assertTrue(requests.contains(request));
                    acknowledgements.add(acknowledged);
                }

                @Override String answer(int step, Message message) throws IOException {
                    assertTrue(pilot.confirmedInstructions(id).isEmpty());
                    if (main.size() == 1) {
                        var first = pilot.instruct(id, STEER).instructions().getLast();
                        pilot.instruct(id, "再核对边数。");
                        assertTrue(pilot.confirmedInstructions(id).isEmpty());
                        acknowledgements.getFirst().run();
                        var snapshot = pilot.confirmedInstructions(id);
                        assertEquals(Set.of(UUID.fromString(first.id())), snapshot);
                        assertThrows(UnsupportedOperationException.class, snapshot::clear);
                        assertTrue(pilot.confirmedInstructions("another-paper").isEmpty());
                        acknowledgements.getLast().run();
                        assertEquals(1, snapshot.size());
                        assertEquals(2, pilot.confirmedInstructions(id).size());
                        return completed("{}");
                    }
                    acknowledgements.getFirst().run();
                    assertTrue(pilot.confirmedInstructions(id).isEmpty());
                    return BLOCKED;
                }
            };
            var result = run(pilot, channel);
            assertEquals(List.of(1, 1), channel.main);
            assertTrue(pilot.confirmedInstructions(id).isEmpty());
            var quarantine = result.history().stream().filter(event -> event.action() == Action.QUARANTINE)
                    .findFirst().orElseThrow();
            assertEquals(2, quarantine.instructionReceipt().sameTurn().size());
        }
    }

    @Test void aSameRevisionInstructionQuarantinesTheInFlightAnswerBeforeAnyStageEdit() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            var channel = new LocalChannel() {
                @Override String answer(int step, Message message) throws IOException {
                    if (main.size() == 1) {
                        pilot.instruct(id, STEER);
                        return completed("{}");
                    }
                    assertTrue(message.input().contains(STEER));
                    assertTrue(message.input().contains("旧提案已隔离"));
                    return BLOCKED;
                }
            };
            var result = run(pilot, channel);
            assertEquals(List.of(STEER), channel.steering);
            assertEquals(List.of(Meaning.BLOCKED), applied);
            assertEquals(1, result.history().stream().filter(e -> e.action() == Action.QUARANTINE).count());
            assertEquals(List.of(1, 1), channel.main);
            assertEquals(revision, Stage.revisionOf(notebook, id));
        }
    }

    @Test void affirmativeModelReplyWaitsForLocalDecisionAndRecoveryBeforeSendingAgain() throws Exception {
        String reason = "请先决定是否保留单顶点情形。";
        String decision = "本篇须保留单顶点情形。";
        Stage opening = new SyntheticStage() {
            @Override public Evidence apply(Context context, Answer main, Answer blind) throws IOException {
                context.ensureCurrent();
                assertEquals(Meaning.COMPLETE, main.meaning());
                if (context.run().instructions().stream().noneMatch(i -> decision.equals(i.text()))) {
                    return Evidence.awaiting(context, reason);
                }
                return super.apply(context, main, blind);
            }
        };
        var stages = Map.of(1, opening, 2, new SyntheticStage());
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, stages, ignored -> { })) {
            var first = new LocalChannel();
            var stopped = run(pilot, first);
            assertEquals(List.of(1), first.main);
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(1, stopped.total());
            assertTrue(stopped.gaps().contains(reason));
            var report = stopped.history().getLast().report();
            assertEquals("本轮核对完成。", report.reply());
            assertEquals(Meaning.BLOCKED, report.meaning());
            assertEquals(List.of(reason), report.localGaps());
            assertFalse(report.positiveConclusion(1));
            assertTrue(report.receipts().isEmpty());
        }
        notebook = new Notebook(home, profile);
        try (var pilot = new ResearchPilot(notebook, home, profile, 1, stages, ignored -> { })) {
            var next = new LocalChannel() {
                @Override String answer(int step, Message message) {
                    if (step == 2) return BLOCKED;
                    assertTrue(message.input().contains(decision));
                    return completed("{}");
                }
            };
            var reviewed = pilot.instruct(id, decision);
            assertEquals(Status.BLOCKED, reviewed.status());
            assertThrows(IOException.class, () -> pilot.start(reviewed, 70, revision, next));
            assertTrue(next.requests.isEmpty());
            var ready = pilot.change(id, ResearchRun::recover);
            assertEquals(Status.READY, ready.status());
            assertEquals(1, ready.used());
            var result = run(pilot, next);
            assertEquals(List.of(1, 2), next.main);
            assertEquals(2, result.step());
            assertEquals(3, result.total());
        }
    }

    private final class ParkedChannel implements ResearchPilot.Channel {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger calls = new AtomicInteger();
        private volatile boolean closed;

        @Override public boolean valid() { return !closed; }
        @Override public void close() {
            closed = true;
            release.countDown();
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int scheduledStep)
                throws IOException, InterruptedException {
            calls.incrementAndGet();
            entered.countDown();
            assertTrue(release.await(90, TimeUnit.SECONDS));
            if (closed) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.UNKNOWN);
            return BLOCKED;
        }

        CompletableFuture<ResearchRun> start(ResearchPilot pilot, String paper) throws IOException {
            return pilot.start(notebook.run(paper).orElseThrow(), 70, Stage.revisionOf(notebook, paper), this)
                    .toCompletableFuture();
        }
    }

    private String anotherPaper(String title, String question) throws IOException {
        return notebook.start(notebook.topics().add(title, question).id(), "").id();
    }

    @Test void reducingCapacityKeepsBothInFlightPapersAndCountsQueuedDelegationsUntilDrained() throws Exception {
        String second = anotherPaper("Triangles", "Which triangles are isosceles?");
        String third = anotherPaper("Paths", "Count simple paths between two fixed vertices.");
        var a = new ParkedChannel();
        var b = new ParkedChannel();
        var c = new ParkedChannel();
        try (var pilot = new ResearchPilot(notebook, home, profile, 2, Map.of(1, new SyntheticStage()), ignored -> { })) {
            var firstRun = a.start(pilot, id);
            var secondRun = b.start(pilot, second);
            assertTrue(a.entered.await(45, TimeUnit.SECONDS));
            assertTrue(b.entered.await(45, TimeUnit.SECONDS));
            pilot.capacity(1);
            var thirdRun = c.start(pilot, third);
            assertTrue(pilot.busy());
            assertEquals(3, pilot.delegated());
            assertEquals(2, pilot.running());
            assertTrue(pilot.active(third));
            assertThrows(IOException.class, () -> new ParkedChannel().start(pilot, third));
            assertEquals(0, c.calls.get());
            a.release.countDown();
            assertEquals(Status.BLOCKED, firstRun.get(45, TimeUnit.SECONDS).status());
            assertFalse(pilot.active(id));
            assertEquals(2, pilot.delegated());
            assertFalse(secondRun.isDone());
            assertEquals(Status.READY, notebook.run(third).orElseThrow().status());
            assertEquals(0, c.calls.get());
            b.release.countDown();
            assertEquals(Status.BLOCKED, secondRun.get(45, TimeUnit.SECONDS).status());
            assertTrue(c.entered.await(45, TimeUnit.SECONDS));
            assertTrue(pilot.busy());
            assertEquals(1, pilot.delegated());
            assertEquals(1, pilot.running());
            c.release.countDown();
            assertEquals(Status.BLOCKED, thirdRun.get(45, TimeUnit.SECONDS).status());
            assertEquals(0, pilot.running());
            assertEquals(0, pilot.delegated());
            assertFalse(pilot.busy());
            for (var channel : List.of(a, b, c)) {
                assertTrue(channel.closed);
                assertEquals(1, channel.calls.get());
            }
        }
    }

    @Test void closeDrainsTheUnsentPaperAndNeverRedispatchesTheInterruptedOne() throws Exception {
        String second = anotherPaper("Cycles", "How many edges does a simple cycle have?");
        var waiting = notebook.run(second).orElseThrow();
        var a = new ParkedChannel();
        var b = new ParkedChannel();
        var pilot = pilot(ignored -> { });
        try {
            var active = a.start(pilot, id);
            assertTrue(a.entered.await(45, TimeUnit.SECONDS));
            var queued = b.start(pilot, second);
            assertEquals(2, pilot.delegated());
            pilot.close();
            pilot.close();
            var interrupted = active.get(45, TimeUnit.SECONDS);
            assertEquals(Status.UNKNOWN, interrupted.status());
            assertEquals(waiting, queued.get(45, TimeUnit.SECONDS));
            assertTrue(a.closed && b.closed);
            assertEquals(1, a.calls.get());
            assertEquals(0, b.calls.get());
            assertFalse(pilot.busy());
            assertThrows(IOException.class, () -> new ParkedChannel().start(pilot, second));
            var restored = new Notebook(home, profile);
            assertEquals(interrupted, restored.run(id).orElseThrow());
            assertEquals(waiting, restored.run(second).orElseThrow());
        } finally {
            pilot.close();
        }
    }

    @Test void changedAccountAtSendBoundaryNeverReceivesThePaper() throws Exception {
        var channel = new LocalChannel();
        try (var pilot = pilot(progress -> {
            if (progress.activity().equals("研究与公开检索")) channel.valid = false;
        })) {
            var result = run(pilot, channel);
            assertFalse(channel.valid);
            assertTrue(channel.requests.isEmpty());
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(0, result.total());
            assertTrue(applied.isEmpty());
        }
    }

    private LocalChannel limited(ResearchPilot.Delivery delivery) {
        return new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                assertFalse(message.input().contains(ResearchPilot.RATE_LIMIT_GAP));
                throw ResearchPilot.Unavailable.rateLimited(delivery);
            }
        };
    }

    @Test void onlyTheCurrentTransportReceiptIdentifiesALimitEvenAfterRepeatedRefusals() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            var rejected = run(pilot, limited(ResearchPilot.Delivery.REJECTED));
            assertEquals(Action.REJECT, rejected.history().getLast().action());
            assertEquals(0, rejected.used());
            assertEquals(List.of(ResearchPilot.RATE_LIMIT_GAP), rejected.gaps());
            var held = pilot.change(id, run -> run.instruct("late", STEER).pause().stop().resume());
            assertTrue(ResearchPilot.rateLimited(held));
            assertFalse(ResearchPilot.rateLimited(pilot.change(id, ResearchRun::recover)));

            var interrupted = run(pilot, limited(ResearchPilot.Delivery.ACCEPTED));
            assertEquals(Action.INTERRUPT, interrupted.history().getLast().action());
            assertTrue(ResearchPilot.rateLimited(new Notebook(home, profile).run(id).orElseThrow()));
            assertEquals(1, interrupted.total());
            pilot.change(id, ResearchRun::recover);
            var other = run(pilot, new LocalChannel() {
                @Override String answer(int step, Message message) throws IOException {
                    throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                }
            });
            assertTrue(other.gaps().contains(ResearchPilot.RATE_LIMIT_GAP));
            assertFalse(ResearchPilot.rateLimited(other));
            assertEquals(1, other.used());
        }
    }

    @Test void aModelGapCannotGrantHandoffOrHideALaterTransportLimit() throws Exception {
        try (var pilot = pilot(ignored -> { })) {
            var model = run(pilot, new LocalChannel() {
                @Override String answer(int step, Message message) {
                    return BLOCKED.replace("核对原文", ResearchPilot.RATE_LIMIT_GAP);
                }
            });
            assertTrue(model.gaps().contains(ResearchPilot.RATE_LIMIT_GAP));
            assertFalse(ResearchPilot.rateLimited(model));
            var pending = model.recover().dispatch(revision, "rules");
            assertFalse(ResearchPilot.rateLimited(pending.reject(pending.pending().id(), "其他原因")));
            var legacy = ResearchPilot.RATE_LIMIT_GAP.replace("服务限流", "Codex 限流");
            assertTrue(ResearchPilot.rateLimited(pending.reject(pending.pending().id(), legacy)));
            pilot.change(id, ResearchRun::recover);
            assertTrue(ResearchPilot.rateLimited(run(pilot, limited(ResearchPilot.Delivery.REJECTED))));
        }
    }

    @Test void rateLimitAfterBlindAcceptanceCountsOnceButUnknownDeliveryStaysReserved() throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 6).instruct("private", STEER));
        try (var pilot = pilot(ignored -> { })) {
            var pair = limited(ResearchPilot.Delivery.REJECTED);
            var stopped = run(pilot, pair);
            assertEquals(List.of(6), pair.blind);
            assertEquals(List.of(6), pair.main);
            assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
            assertEquals(1, stopped.used());
            assertTrue(ResearchPilot.rateLimited(stopped));

            pilot.change(id, ResearchRun::recover);
            var unknown = run(pilot, limited(ResearchPilot.Delivery.UNKNOWN));
            assertEquals(Status.UNKNOWN, unknown.status());
            assertNotNull(unknown.pending());
            assertEquals(1, unknown.total());
            assertEquals(stopped.gaps(), unknown.gaps());
            assertFalse(ResearchPilot.rateLimited(unknown));
            assertTrue(applied.isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"1, NO_SOURCE", "2, NO_SOURCE", "2, SEARCH_PAGES_ONLY", "3, NO_SOURCE"})
    void completedSearchDraftOnlyGoesToSameStageWriter(int step, ResearchPilot.Unavailable.Issue issue) throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, step).instruct("extra", STEER));
        var channel = new LocalChannel() {
            @Override String answer(int task, Message message) throws IOException {
                assertEquals(step, task);
                String draft = "原结论草案，需要重查来源";
                if (main.size() == 1) {
                    var failure = ResearchPilot.Unavailable.accepted(issue).withSearchDraft(draft);
                    assertFalse(failure.toString().contains(draft));
                    var bytes = new java.io.ByteArrayOutputStream();
                    try (var stream = new java.io.ObjectOutputStream(bytes)) {
                        stream.writeObject(failure);
                    }
                    assertFalse(bytes.toString(java.nio.charset.StandardCharsets.UTF_8).contains(draft));
                    throw failure;
                }
                assertTrue(message.input().contains(draft));
                assertTrue(message.input().contains("草稿中的链接不能作为本次检索凭据"));
                assertTrue(message.instructions().contains("网页搜索工具提交查询"));
                assertFalse(message.instructions().contains(draft));
                if (main.size() == 2) {
                    throw ResearchPilot.Unavailable.accepted(issue).withSearchDraft("修正过的选刊范围");
                }
                assertTrue(message.input().contains("修正过的选刊范围"));
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            assertEquals(List.of(step, step, step), channel.main);
            assertTrue(applied.isEmpty());
            assertEquals(step, result.step());
            for (var event : result.history()) {
                if (event.action() == Action.RETRY) {
                    assertTrue(event.report().receipts().isEmpty());
                    assertFalse(event.report().gaps(step).toString().contains("原结论草案"));
                }
            }
        }
    }

    @Test void missingSearchDraftWithPrivateMaterialIsWithheld() throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, 2).instruct("extra", STEER));
        var channel = new LocalChannel() {
            @Override String answer(int task, Message message) throws IOException {
                if (main.size() == 1) throw ResearchPilot.Unavailable.accepted(
                        ResearchPilot.Unavailable.Issue.NO_SOURCE).withSearchDraft("草稿里有 editor@example.com");
                assertFalse(message.input().contains("editor@example.com"));
                assertTrue(message.input().contains("原文未带入本轮"));
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            assertEquals(2, run(pilot, channel).step());
            assertEquals(List.of(2, 2), channel.main);
            assertTrue(applied.isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"1, NO_SOURCE", "1, SEARCH_PAGES_ONLY", "2, NO_SOURCE", "2, SEARCH_PAGES_ONLY",
            "3, NO_SOURCE", "3, SEARCH_PAGES_ONLY"})
    void missingPublicEvidenceKeepsTheSameStageAndExplainsTheNextSearch(
            int step, ResearchPilot.Unavailable.Issue issue) throws Exception {
        notebook.saveRun(id, ResearchRun.start(id, step).instruct("extra", STEER));
        var channel = new LocalChannel() {
            @Override String answer(int task, Message message) throws IOException {
                assertTrue(message.instructions().contains("网页搜索工具提交查询"));
                if (main.size() == 1) throw ResearchPilot.Unavailable.accepted(issue);
                assertTrue(message.instructions().contains("上轮缺少可核对的查询或网页来源"));
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            assertEquals(List.of(step, step), channel.main);
            assertEquals(2, channel.requests.size());
            assertTrue(applied.isEmpty());
            var missing = result.history().get(2);
            assertEquals(Action.RETRY, missing.action());
            assertTrue(missing.report().receipts().isEmpty());
            assertFalse(ResearchPilot.missingSourceRetry(missing));
            assertEquals(Action.REJECT, result.history().getLast().action());
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(step, result.step());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "SEARCH_UNVERIFIED, 未确认检索完成",
            "TOOL_FAILED, 本机工具调用未取得结果，未发送后续请求",
            "INCOMPLETE, 回复不完整",
            "DISCONNECTED, 连接中断"
    })
    void acceptedFailureKeepsItsReasonAndEarlierGapsWithoutReplay(ResearchPilot.Unavailable.Issue issue,
                                                                  String reason) throws Exception {
        var prior = ResearchRun.start(id, 2).dispatch(revision, "previous-rules");
        String earlier = "请更新期刊收费依据";
        String gap = "本轮已受理，" + reason + "，未采用结果。";
        notebook.saveRun(id, prior.reject(prior.pending().id(), earlier).recover());
        class InterruptedChannel extends LocalChannel {
            @Override String answer(int step, Message message) throws IOException {
                throw ResearchPilot.Unavailable.accepted(issue);
            }
        }
        ResearchRun stopped;
        try (var pilot = pilot(ignored -> { })) {
            var channel = new InterruptedChannel();
            stopped = run(pilot, channel);
            assertEquals(List.of(2), channel.main);
            assertTrue(applied.isEmpty());
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(2, stopped.step());
            assertEquals(1, stopped.used());
            assertEquals(1, stopped.total());
            assertNull(stopped.pending());
            assertFalse(ResearchPilot.rateLimited(stopped));
            var event = stopped.history().getLast();
            assertEquals(Action.INTERRUPT, event.action());
            assertNull(event.report());
            assertEquals(List.of(earlier, gap), stopped.gaps());
            assertEquals(stopped.gaps(), event.gaps());
        }

        notebook = new Notebook(home, profile);
        try (var reopened = pilot(ignored -> { })) {
            var checkpoint = notebook.run(id).orElseThrow();
            assertEquals(stopped, checkpoint);
            var retry = new LocalChannel();
            assertThrows(IOException.class, () -> reopened.start(checkpoint, 70, revision, retry));
            assertTrue(retry.requests.isEmpty());
            assertEquals(stopped, notebook.run(id).orElseThrow());

            reopened.change(id, ResearchRun::recover);
            var repeated = run(reopened, new InterruptedChannel());
            assertEquals(Status.BLOCKED, repeated.status());
            assertEquals(2, repeated.total());
            assertEquals(List.of(earlier, gap, gap + "（记录 2）"), repeated.gaps());
        }
    }

    @Test void unknownDeliveryIsNotReplayedAfterRestartOrChargedAsACompletedReply() throws Exception {
        var channel = new LocalChannel() {
            @Override String answer(int step, Message message) throws IOException {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.UNKNOWN);
            }
        };
        try (var pilot = pilot(ignored -> { })) {
            var result = run(pilot, channel);
            assertEquals(Status.UNKNOWN, result.status());
            assertNotNull(result.pending());
            assertEquals(0, result.total());
            assertEquals(1, channel.requests.size());
            assertTrue(applied.isEmpty());
        }
        notebook = new Notebook(home, profile);
        try (var reopened = pilot(ignored -> { })) {
            var checkpoint = notebook.run(id).orElseThrow();
            var retry = new LocalChannel();
            assertThrows(IOException.class, () -> reopened.start(checkpoint, 70, revision, retry));
            assertTrue(retry.requests.isEmpty());
            assertEquals(checkpoint, notebook.run(id).orElseThrow());
        }
    }
}
