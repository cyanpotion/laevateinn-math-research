package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.PREPRINT;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.QUOTE;
import static org.junit.jupiter.api.Assertions.*;

/** A single offline delegation. Only the readers and the public PDF transport are simulated. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(value = 15, unit = TimeUnit.MINUTES)
final class CitationReentryJourneyTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String ISSUE = "I1-R1-EDIT";
    private static final String OBJECTION = "旧书目与登记原件的作者不符，须核对实际使用的版本。";
    private static final List<String> DEPTH = List.of("基础·成果深度", "已验证贡献·成果深度");
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;

    @Test void authorCorrectionBeforeTheFirstAuditSplitsBothReviewsAndAuditsAcrossGroups() throws Exception {
        correctAuthor(Correction.BEFORE_AUDIT);
    }

    @Test
    void afterAcquisitionAMissingSearchPreservesTheFirstReviewAndTheRegisteredSource() throws Exception {
        correctAuthor(Correction.AFTER_ACQUISITION);
    }

    @Test void rejectedVerdictRequiresFreshReviewersAndAdjudicationBeforeAuditingTheReplacement() throws Exception {
        correctAuthor(Correction.AFTER_REJECTION);
    }

    private enum Correction {
        BEFORE_AUDIT(0), AFTER_ACQUISITION(1), AFTER_REJECTION(2);

        final int priorRounds;
        Correction(int priorRounds) { this.priorRounds = priorRounds; }
    }

    private void correctAuthor(Correction correction) throws Exception {
        boolean acquired = correction == Correction.AFTER_ACQUISITION;
        boolean rejected = correction == Correction.AFTER_REJECTION;
        String previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            AuditJourneyTest.copyRules(home, 4);
            Path profile = home.resolve("profile");
            var book = new Notebook(home, profile);
            var article = FullJourneyTest.counting();
            var version = LeanToolchains.choose(System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
            String lock = LeanToolchains.resolve(version, LeanToolchains.offline()).orElseThrow();
            String id = book.start(book.topics().add(article.title(), article.question()).id(), lock, 2).id();
            String corrected = article.revised().replace(AuditJourneyTest.ORIGIN, PREPRINT);
            String original = (rejected ? article.revised() : corrected).replace("A. Example.", "B. Example.");
            assertNotEquals(original, corrected);
            book.saveArticle(id, 0, article.title(), original);
            if (rejected) AuditJourneyTest.registerSource(book, id, 1, home, profile);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("start", "核对双计数及边界。"));
            var ordinary = new AuditJourneyTest.Script(book, id, 1, home, profile);
            var sources = new FullJourneyTest.OfflineSources(ordinary);
            var channel = new ResearchPilot.Channel() {
                private String originalLocator;
                private String firstReviewer;
                private final HashSet<UUID> requests = new HashSet<>();

                @Override public boolean valid() { return true; }
                @Override public boolean continueVerification() { return true; }
                @Override public boolean carryRegisteredSources() { return true; }
                @Override public Optional<ResearchPilot.Preprints> preprints() { return sources.preprints(); }

                @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                        throws IOException {
                    if (rejected && step == 6) StageHistory.append(profile, id, step, "fixture", "offline",
                            request.toString(), revision, text, evidence);
                }

                @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                    return rejected && step == 6 ? StageHistory.indexed(profile, id, step, "fixture", "offline")
                            : ResearchPilot.Channel.super.priorContext(step);
                }

                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException {
                    var run = book.run(id).orElseThrow();
                    assertTrue(requests.add(request), "A prior request was reused for a fresh call");
                    int turn = run.pending().number();
                    if (step == 4) {
                        if (independent) return ProofVerdictTest.pass(message.input());
                        if (turn == 2) {
                            assertEquals(6, run.proofRevisionStep());
                            var ctx = new Stage.Context(book, home, profile, run, 2, 70, run.pending().revision());
                            assertFalse(ProofStage.current(ctx));
                            assertFalse(ReviewStage.current(ctx));
                            assertEquals(corrected, book.draft(id, 2).orElseThrow().body());
                        }
                        return FullJourneyTest.countingProof(book.draft(id, turn).orElseThrow().body());
                    }
                    if (step != 6) return ordinary.send(request, message, search, independent, step);
                    int round = (run.group() - 1) * 2 + turn - correction.priorRounds;
                    if (rejected && round <= 0) {
                        if (search) return ordinary.send(request, message, true, independent, step);
                        assertTrue(independent);
                        assertTrue(message.input().contains(AuditJourneyTest.ORIGIN));
                        assertTrue(message.input().contains("盲核独有的检索笔记"));
                        return ReferenceVerdictTest.reject(message.input(), "sourceSupport", "FAIL", OBJECTION);
                    }
                    if (rejected && independent) {
                        String prompt = message.instructions() + message.input();
                        assertTrue(prompt.contains(PREPRINT));
                        for (String stale : List.of(AuditJourneyTest.ORIGIN, OBJECTION, "盲核独有的检索笔记"))
                            assertFalse(prompt.contains(stale), stale);
                        assertEquals(!search, prompt.contains(ISSUE), "Only the final opinion should see the recheck");
                        if (firstReviewer != null) assertFalse(prompt.contains(firstReviewer));
                    }
                    // The independent supplementary search can fail before it produces any sheet.
                    if (correction != Correction.BEFORE_AUDIT && round == 3) {
                        assertTrue(independent && search);
                        assertTrue(message.instructions().contains("仅补审"));
                        throw ResearchPilot.Unavailable.withheld(12, 7, ResearchPilot.Unavailable.Issue.NO_SOURCE);
                    }
                    if (correction != Correction.BEFORE_AUDIT && round > 3) round--;
                    return switch (round) {
                        case 0 -> {
                            assertTrue(search);
                            assertFalse(independent);
                            assertTrue(SourceDesk.canRegisterPublic(book, id, 1, profile, PREPRINT));
                            yield reply(false, "原稿初核完成，仍需盲核。", AuditJourneyTest.audit("首次核对原稿书目", PREPRINT));
                        }
                        case 1 -> {
                            assertTrue(search);
                            if (acquired) {
                                originalLocator = SourceDesk.matchQuote(book, id, 1, profile, PREPRINT, QUOTE).orElseThrow();
                                if (independent) yield reply(true, "原稿独立盲核已完成。",
                                        AuditJourneyTest.audit("另一会话核对原稿书目", PREPRINT));
                            } else assertFalse(independent);
                            if (rejected) assertTrue(message.input().contains(OBJECTION));
                            var edit = JSON.createObjectNode().put("mode", "revise").put("title", article.title())
                                    .put("body", corrected).put("reason", rejected
                                            ? "改引有明确版本号的公开稿，依首页更正作者。"
                                            : "按首页更正书目作者，正文和原文网址不变。");
                            edit.putArray("issues").add("R1");
                            edit.putArray("pending");
                            yield reply(false, "已更正作者，须重新核验。", edit);
                        }
                        case 2, 3 -> {
                            assertTrue(message.instructions().contains("仅补审"));
                            assertEquals(independent, search);
                            String excerpt = round == 2 ? AuditJourneyTest.FIRST : AuditJourneyTest.ZERO;
                            var data = independent ? AuditJourneyTest.review(book, id, 2, home, profile, excerpt, true)
                                    : AuditJourneyTest.respond(excerpt, true);
                            if (independent) {
                                var code = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(message.input());
                                assertTrue(code.find());
                                data.put("basis", code.group(1));
                                if (rejected) {
                                    if (round == 2) firstReviewer = ResearchRun.automaticReviewer(request.toString());
                                    for (String key : DEPTH)
                                        ((ObjectNode) data.required("scores").required(key)).put("score", round == 2 ? 3 : 4);
                                }
                            } else if (rejected && round == 3) {
                                assertTrue(message.input().contains(firstReviewer));
                                var differences = data.putObject("adjudication").put("previous", firstReviewer)
                                        .putObject("differences");
                                for (String key : DEPTH)
                                    differences.putObject(key).put("previous", 3).put("current", 3).put("excerpt", excerpt)
                                            .put("reason", "两轮都证明了零边界及同一计数恒等式，量词和适用范围相同。");
                            }
                            var rules = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR);
                            yield reply(true, "已复审修订稿。", data.put("reviewRules", rules.digest()));
                        }
                        case 4 -> {
                            assertTrue(search);
                            assertFalse(independent);
                            assertFalse(message.instructions().contains("仅补审"));
                            assertEquals(!acquired, SourceDesk.canRegisterPublic(book, id, 2, profile, PREPRINT));
                            if (acquired) assertEquals(originalLocator,
                                    SourceDesk.matchQuote(book, id, 2, profile, PREPRINT, QUOTE).orElseThrow());
                            yield reply(false, "初核完成，仍需盲核。", AuditJourneyTest.audit("依首页初核修正的作者", PREPRINT));
                        }
                        case 5 -> comparison(message.input(), independent, search);
                        default -> throw new AssertionError("Unexpected citation retry " + run.gaps());
                    };
                }
            };
            ResearchRun done;
            var progress = new JourneyProgress();
            try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, new ProofStage(), 5, new ReviewStage(),
                    6, new ReferenceStage(), 7, new LessonsStage()), progress::accept)) {
                done = progress.await(pilot.start(ready, 70, Stage.revisionOf(book, id), channel), correction);
            }
            var stages = new ArrayList<>(List.of("新版补审 · 独立审稿与检索", "新版补审 · 主笔复核审稿意见",
                    "新版补审 · 独立审稿与检索", "新版补审 · 主笔复核审稿意见",
                    "引用初核 · 主笔逐条查证", "引用盲核 · 独立查证原文", "引用对照 · 主笔核对两份表"));
            if (correction != Correction.BEFORE_AUDIT) stages.add(2, "新版补审 · 独立审稿与检索");
            assertEquals(stages, progress.afterRevision);
            sources.verify();
            assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
            verifyReopened(new Notebook(home, profile), profile, done, correction);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private record Round(int step, int group, int attempt) {}

    private static List<Round> expectedRounds(Correction correction) {
        var rounds = new ArrayList<>(List.of(new Round(4, 1, 1), new Round(5, 1, 1), new Round(5, 1, 2)));
        int spent = correction.priorRounds + 1;
        for (int i = 0; i < spent; i++) rounds.add(new Round(6, 1 + i / 2, 1 + i % 2));
        rounds.add(new Round(4, 1, 2));
        // Two supplementary reviews, a new seal and a blind comparison. Each group has two slots.
        int calls = correction == Correction.BEFORE_AUDIT ? 4 : 5;
        for (int i = spent; i < spent + calls; i++) rounds.add(new Round(6, 1 + i / 2, 1 + i % 2));
        rounds.add(new Round(7, 1, 1));
        return rounds;
    }

    // Two native proof replays and repeated archive checks can consume a whole-journey
    // deadline on busy machines. Only the next expected round earns a fresh wait.
    private static final class JourneyProgress {
        private final LinkedBlockingQueue<Optional<Round>> changes = new LinkedBlockingQueue<>();
        private volatile Round current;
        private boolean revised;
        private final List<String> afterRevision = new ArrayList<>();

        void accept(ResearchPilot.Progress event) {
            var next = new Round(event.step(), event.group(), event.attempt());
            if (next.equals(new Round(4, 1, 2))) revised = true;
            if (revised && next.step() == 6 && (event.activity().startsWith("新版补审 · ")
                    || event.activity().startsWith("引用初核 · ") || event.activity().startsWith("引用盲核 · ")
                    || event.activity().startsWith("引用对照 · "))) afterRevision.add(event.activity());
            if (next.equals(current)) return;
            current = next;
            changes.add(Optional.of(next));
        }

        ResearchRun await(CompletionStage<ResearchRun> journey, Correction correction)
                throws InterruptedException, ExecutionException {
            var completed = journey.toCompletableFuture();
            completed.whenComplete((result, failure) -> changes.add(Optional.empty()));
            var expected = expectedRounds(correction);
            int index = 0;
            while (true) {
                var change = changes.poll(2, TimeUnit.MINUTES);
                assertNotNull(change, () -> "Citation reentry stalled at " + current + " (" + correction + ")");
                if (change.isEmpty()) {
                    var done = completed.get();
                    assertEquals(expected.size(), index, done.gaps()::toString);
                    return done;
                }
                assertTrue(index < expected.size(), () -> "Unexpected extra round " + change.get());
                assertEquals(expected.get(index++), change.get());
            }
        }
    }

    private static String comparison(String input, boolean independent, boolean search) throws IOException {
        if (!search) {
            assertTrue(independent);
            return ReferenceVerdictTest.pass(input);
        }
        if (independent) {
            assertFalse(input.contains("依首页初核修正的作者"));
            return reply(true, "本版全篇参考文献及引用的独立盲核已完成。", AuditJourneyTest.audit("独立核对作者", PREPRINT));
        }
        assertTrue(input.contains(ISSUE));
        var data = AuditJourneyTest.compare();
        data.withArray("rechecks").addObject().put("id", ISSUE).put("now", "R1")
                .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS").put("basis", "已逐字比对首页作者。");
        return reply(true, "本版全篇参考文献及引用均已核验完成，无遗留问题。", data);
    }

    private void verifyReopened(Notebook book, Path profile, ResearchRun done, Correction correction) throws IOException {
        String id = done.id();
        assertEquals(done, book.run(id).orElseThrow());
        assertTrue(done.skipped().isEmpty());
        var rounds = done.history().stream().filter(e -> e.report() != null).toList();
        assertEquals(expectedRounds(correction), rounds.stream()
                .map(event -> new Round(event.step(), event.group(), event.attempt().number())).toList());
        var audit = rounds.stream().filter(e -> e.step() == 6).skip(correction.priorRounds).toList();
        var edit = audit.getFirst();
        assertTrue(ResearchRun.requiresRevisionProof(edit));
        var proofs = rounds.stream().filter(e -> e.step() == 4).toList();
        assertEquals(1, proofs.getLast().group());
        assertEquals(2, proofs.getLast().attempt().number());
        for (var proof : proofs) {
            assertEquals(Action.PASS, proof.action());
            var checks = proof.report().receipts().stream().map(StepReport.Receipt::check).toList();
            assertTrue(checks.containsAll(List.of(Check.LOCAL_PROOFS, Check.MODEL_OPINION)));
        }
        assertEquals(switch (correction) {
            case BEFORE_AUDIT -> List.of(1, 1, 2, 2, 3);
            case AFTER_ACQUISITION -> List.of(1, 2, 2, 3, 3, 4);
            case AFTER_REJECTION -> List.of(2, 2, 3, 3, 4, 4);
        },
                audit.stream().map(ResearchRun.Event::group).toList());
        assertFalse(audit.get(1).report().gaps(5).isEmpty());
        if (correction != Correction.BEFORE_AUDIT) {
            assertTrue(ResearchRun.skippedSearch(audit.get(2), audit.get(3).attempt()));
            assertTrue(audit.get(2).report().receipts().isEmpty());
        }
        assertTrue(audit.get(audit.size() - 3).report().gaps(5).isEmpty());
        var revision = Stage.revisionOf(book, id);
        assertEquals(revision, edit.report().revision());
        assertEquals(revision, proofs.getLast().report().revision());
        var context = new Stage.Context(book, home, profile, done, 2, 70, revision);
        assertTrue(ProofStage.current(context));
        assertTrue(ReviewStage.current(context));
        assertTrue(SourceDesk.matchQuote(book, id, 2, profile, PREPRINT, QUOTE).isPresent());
        var archived = ReferenceStage.verifiedPublication(book, id, audit.getLast());
        assertEquals(audit.get(audit.size() - 2).attempt().id(), archived.comparison().required("initialAttempt").textValue());
        assertEquals(ISSUE, archived.comparison().at("/coordinator/data/rechecks/0/id").textValue());
        if (correction == Correction.AFTER_REJECTION) {
            var decision = audit.get(3).report().receipts().stream().filter(r -> r.check() == Check.EQUAL_REVIEWS)
                    .findFirst().orElseThrow();
            assertEquals(StepReport.ADJUDICATION, decision.source());
            var page = SourceDesk.matchQuote(book, id, 2, profile, PREPRINT, QUOTE).orElseThrow();
            // SourceDesk only resolves the current edition. Recover the old locator from the original seal.
            var first = rounds.stream().filter(e -> e.step() == 6).findFirst().orElseThrow();
            var oldSeal = ReferenceStageArchive.committed(book, id, first);
            assertEquals(AuditJourneyTest.ORIGIN, oldSeal.at("/coordinator/data/rows/0/origin").asText());
            assertEquals(PREPRINT, archived.seal().at("/coordinator/data/rows/0/origin").asText());
            assertEquals(PREPRINT, archived.comparison().at("/blind/data/rows/0/origin").asText());
            assertNotEquals(oldSeal.required("sourcePages").required("R1").asText(), page);
            for (var table : List.of(archived.seal(), archived.comparison())) {
                for (String row : List.of("R1", "C1")) assertEquals(page, table.at("/sourcePages/" + row).asText());
            }
        }
    }

    private static String reply(boolean complete, String summary, ObjectNode data) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return answer.set("data", data).toString();
    }
}
