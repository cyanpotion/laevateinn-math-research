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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.PREPRINT;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.QUOTE;
import static org.junit.jupiter.api.Assertions.*;

/** A single offline delegation. Only the readers and the public PDF transport are simulated. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(480)
final class CitationReentryJourneyTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String ISSUE = "I1-R1-EDIT";
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;

    @Test void authorCorrectionBeforeTheFirstAuditSplitsBothReviewsAndAuditsAcrossGroups() throws Exception {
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
                    return switch ((run.group() - 1) * 2 + turn) {
                        case 1 -> {
                            assertFalse(independent);
                            var edit = JSON.createObjectNode().put("mode", "revise").put("title", article.title())
                                    .put("body", corrected).put("reason", "按首页更正书目作者，正文和原文网址不变。");
                            edit.putArray("issues").add("R1");
                            edit.putArray("pending");
                            yield reply(false, "已更正作者，须重新核验。", edit);
                        }
                        case 2, 3 -> {
                            assertTrue(message.instructions().contains("仅补审"));
                            assertEquals(independent, search);
                            String excerpt = run.group() == 1 ? AuditJourneyTest.FIRST : AuditJourneyTest.ZERO;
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
                            assertTrue(SourceDesk.canRegisterPublic(book, id, 2, profile, PREPRINT));
                            yield reply(false, "初核完成，仍需盲核。", AuditJourneyTest.audit("依首页初核修正的作者", PREPRINT));
                        }
                        case 5 -> comparison(message.input(), independent, search);
                        default -> throw new AssertionError("Unexpected citation retry " + run.gaps());
                    };
                }
            };
            ResearchRun done;
            try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, new ProofStage(), 5, new ReviewStage(),
                    6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
                done = pilot.start(ready, 70, Stage.revisionOf(book, id), channel)
                        .toCompletableFuture().get(360, TimeUnit.SECONDS);
            }
            assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
            sources.verify();
            verifyReopened(new Notebook(home, profile), profile, done);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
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

    private void verifyReopened(Notebook book, Path profile, ResearchRun done) throws IOException {
        String id = done.id();
        assertEquals(done, book.run(id).orElseThrow());
        assertTrue(done.skipped().isEmpty());
        var rounds = done.history().stream().filter(e -> e.report() != null).toList();
        assertEquals(List.of(4, 5, 5, 6, 4, 6, 6, 6, 6, 7), rounds.stream().map(ResearchRun.Event::step).toList());
        var edit = rounds.get(3);
        assertTrue(ResearchRun.requiresRevisionProof(edit));
        assertEquals(1, rounds.get(4).group());
        assertEquals(2, rounds.get(4).attempt().number());
        for (var proof : List.of(rounds.get(0), rounds.get(4))) {
            assertEquals(Action.PASS, proof.action());
            var checks = proof.report().receipts().stream().map(StepReport.Receipt::check).toList();
            assertTrue(checks.containsAll(List.of(Check.LOCAL_PROOFS, Check.MODEL_OPINION)));
        }
        var audit = rounds.stream().filter(e -> e.step() == 6).toList();
        assertEquals(List.of(1, 1, 2, 2, 3), audit.stream().map(ResearchRun.Event::group).toList());
        assertFalse(audit.get(1).report().gaps(5).isEmpty());
        assertTrue(audit.get(2).report().gaps(5).isEmpty());
        var revision = Stage.revisionOf(book, id);
        assertEquals(revision, edit.report().revision());
        assertEquals(revision, rounds.get(4).report().revision());
        var context = new Stage.Context(book, home, profile, done, 2, 70, revision);
        assertTrue(ProofStage.current(context));
        assertTrue(ReviewStage.current(context));
        assertTrue(SourceDesk.matchQuote(book, id, 2, profile, PREPRINT, QUOTE).isPresent());
        var archived = ReferenceStage.verifiedPublication(book, id, audit.getLast());
        assertEquals(audit.get(3).attempt().id(), archived.comparison().required("initialAttempt").textValue());
        assertEquals(ISSUE, archived.comparison().at("/coordinator/data/rechecks/0/id").textValue());
    }

    private static String reply(boolean complete, String summary, ObjectNode data) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return answer.set("data", data).toString();
    }
}
