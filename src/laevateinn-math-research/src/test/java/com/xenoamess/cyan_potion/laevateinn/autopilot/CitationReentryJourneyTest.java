package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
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
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;

    @Test void authorCorrectionBeforeTheFirstAuditSplitsBothReviewsAndAuditsAcrossGroups() throws Exception {
        correctAuthor(false);
    }

    @Test
    void afterAcquisitionAMissingSearchPreservesTheFirstReviewAndTheRegisteredSource() throws Exception {
        correctAuthor(true);
    }

    private void correctAuthor(boolean afterInitial) throws Exception {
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
            String original = corrected.replace("A. Example.", "B. Example.");
            assertNotEquals(original, corrected);
            book.saveArticle(id, 0, article.title(), original);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("start", "核对双计数及边界。"));
            var ordinary = new AuditJourneyTest.Script(book, id, 1, home, profile);
            var sources = new FullJourneyTest.OfflineSources(ordinary);
            var channel = new ResearchPilot.Channel() {
                private String originalLocator;

                @Override public boolean valid() { return true; }
                @Override public boolean continueVerification() { return true; }
                @Override public boolean carryRegisteredSources() { return true; }
                @Override public Optional<ResearchPilot.Preprints> preprints() { return sources.preprints(); }

                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException {
                    var run = book.run(id).orElseThrow();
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
                    int round = (run.group() - 1) * 2 + turn - (afterInitial ? 1 : 0);
                    // The independent supplementary search can fail before it produces any sheet.
                    if (afterInitial && round == 3) {
                        assertTrue(independent && search);
                        assertTrue(message.instructions().contains("仅补审"));
                        throw ResearchPilot.Unavailable.withheld(12, 7, ResearchPilot.Unavailable.Issue.NO_SOURCE);
                    }
                    if (afterInitial && round > 3) round--;
                    return switch (round) {
                        case 0 -> {
                            assertTrue(search);
                            assertFalse(independent);
                            assertTrue(SourceDesk.canRegisterPublic(book, id, 1, profile, PREPRINT));
                            yield reply(false, "原稿初核完成，仍需盲核。", AuditJourneyTest.audit("首次核对原稿书目", PREPRINT));
                        }
                        case 1 -> {
                            assertTrue(search);
                            if (afterInitial) {
                                originalLocator = SourceDesk.matchQuote(book, id, 1, profile, PREPRINT, QUOTE).orElseThrow();
                                if (independent) yield reply(true, "原稿独立盲核已完成。",
                                        AuditJourneyTest.audit("另一会话核对原稿书目", PREPRINT));
                            } else assertFalse(independent);
                            var edit = JSON.createObjectNode().put("mode", "revise").put("title", article.title())
                                    .put("body", corrected).put("reason", "按首页更正书目作者，正文和原文网址不变。");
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
                            }
                            var rules = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR);
                            yield reply(true, "已复审修订稿。", data.put("reviewRules", rules.digest()));
                        }
                        case 4 -> {
                            assertTrue(search);
                            assertFalse(independent);
                            assertFalse(message.instructions().contains("仅补审"));
                            assertEquals(!afterInitial, SourceDesk.canRegisterPublic(book, id, 2, profile, PREPRINT));
                            if (afterInitial) assertEquals(originalLocator,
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
                done = progress.await(pilot.start(ready, 70, Stage.revisionOf(book, id), channel), afterInitial);
            }
            var stages = new ArrayList<>(List.of("新版补审 · 独立审稿与检索", "新版补审 · 主笔复核审稿意见",
                    "新版补审 · 独立审稿与检索", "新版补审 · 主笔复核审稿意见",
                    "引用初核 · 主笔逐条查证", "引用盲核 · 独立查证原文", "引用对照 · 主笔核对两份表"));
            if (afterInitial) stages.add(2, "新版补审 · 独立审稿与检索");
            assertEquals(stages, progress.afterRevision);
            sources.verify();
            assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
            verifyReopened(new Notebook(home, profile), profile, done, afterInitial);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private record Round(int step, int group, int attempt) {}

    private static List<Round> expectedRounds(boolean afterInitial) {
        var rounds = new ArrayList<>(List.of(new Round(4, 1, 1), new Round(5, 1, 1), new Round(5, 1, 2),
                new Round(6, 1, 1)));
        if (afterInitial) rounds.add(new Round(6, 1, 2));
        rounds.add(new Round(4, 1, 2));
        // Two supplementary reviews, a new seal and a blind comparison. Each group has two slots.
        int spent = afterInitial ? 2 : 1;
        int calls = afterInitial ? 5 : 4;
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

        ResearchRun await(CompletionStage<ResearchRun> journey, boolean afterInitial)
                throws InterruptedException, ExecutionException {
            var completed = journey.toCompletableFuture();
            completed.whenComplete((result, failure) -> changes.add(Optional.empty()));
            var expected = expectedRounds(afterInitial);
            int index = 0;
            while (true) {
                var change = changes.poll(2, TimeUnit.MINUTES);
                assertNotNull(change, () -> "Citation reentry stalled at " + current + " (afterInitial=" + afterInitial + ")");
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

    private void verifyReopened(Notebook book, Path profile, ResearchRun done, boolean afterInitial) throws IOException {
        String id = done.id();
        assertEquals(done, book.run(id).orElseThrow());
        assertTrue(done.skipped().isEmpty());
        var rounds = done.history().stream().filter(e -> e.report() != null).toList();
        assertEquals(expectedRounds(afterInitial), rounds.stream()
                .map(event -> new Round(event.step(), event.group(), event.attempt().number())).toList());
        var audit = rounds.stream().filter(e -> e.step() == 6).skip(afterInitial ? 1 : 0).toList();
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
        assertEquals(afterInitial ? List.of(1, 2, 2, 3, 3, 4) : List.of(1, 1, 2, 2, 3),
                audit.stream().map(ResearchRun.Event::group).toList());
        assertFalse(audit.get(1).report().gaps(5).isEmpty());
        if (afterInitial) {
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
    }

    private static String reply(boolean complete, String summary, ObjectNode data) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return answer.set("data", data).toString();
    }
}
