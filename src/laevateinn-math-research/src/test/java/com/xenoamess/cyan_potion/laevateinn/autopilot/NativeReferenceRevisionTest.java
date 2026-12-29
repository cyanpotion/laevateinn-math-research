package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.ORIGIN;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.QUOTE;
import static org.junit.jupiter.api.Assertions.*;

/** Real local builds, proof checks and journal. Only the readers and their public source are synthetic. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(value = 15, unit = TimeUnit.MINUTES)
final class NativeReferenceRevisionTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String REVISED = "https://example.invalid/corrected";
    private static final String ISSUE = "I1-R1-EDIT";
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;
    private Path profile;
    private String id;
    private final ManuscriptJourneyTest.Article article = FullJourneyTest.counting();

    @Test void bibliographyEditReopensProofAndRequiresFreshReviewsAndBothAudits() throws Exception {
        assertTrue(TexCompiler.available());
        var previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            AuditJourneyTest.copyRules(home, 4);
            profile = home.resolve("profile");
            var book = new Notebook(home, profile);
            var version = LeanToolchains.choose(System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
            var lock = LeanToolchains.resolve(version, LeanToolchains.offline()).orElseThrow();
            id = book.start(book.topics().add(article.title(), article.question()).id(), lock, 2).id();
            book.saveArticle(id, 0, article.title(), article.revised());
            AuditJourneyTest.registerSource(book, id, 1, home, profile);
            var initial = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("all", "核对一般式和零值。"));
            var edited = play(book, initial, 1);
            assertEquals(ResearchRun.Status.LIMIT, edited.status(), edited.gaps()::toString);
            var edit = edited.history().getLast();
            assertTrue(ResearchRun.requiresRevisionProof(edit), edit.gaps()::toString);
            assertEquals(List.of(Check.COMMIT), edit.report().receipts().stream().map(r -> r.check()).toList());

            var reopened = new Notebook(home, profile);
            assertEquals(edited, reopened.run(id).orElseThrow());
            var ready = reopened.saveRun(id, edited.extend(5));
            assertEquals(4, ready.step());
            assertFalse(ProofStage.current(new Stage.Context(reopened, home, profile, ready, 2, 70,
                    Stage.revisionOf(reopened, id))));
            assertTrue(SourceDesk.matchQuote(reopened, id, 2, profile, ORIGIN, QUOTE).isEmpty());
            AuditJourneyTest.registerSource(reopened, id, 2, home, profile, REVISED);
            var done = play(reopened, ready, 2);
            assertEquals(ResearchRun.Status.SHELVED, done.status(), done.gaps()::toString);
            assertTrue(done.skipped().isEmpty());
            verifyRevisedAudit(done, edit);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private void verifyRevisedAudit(ResearchRun done, ResearchRun.Event edit) throws IOException {
        var proofs = done.history().stream().filter(e -> e.step() == 4 && e.action() == ResearchRun.Action.PASS)
                .map(ResearchRun.Event::report).toList();
        assertEquals(List.of(edit.attempt().revision(), edit.report().revision()),
                proofs.stream().map(r -> r.revision()).toList());
        for (var proof : proofs) {
            var checks = proof.receipts().stream().map(r -> r.check()).toList();
            assertTrue(checks.containsAll(List.of(Check.LOCAL_PROOFS, Check.MODEL_OPINION)));
        }
        var audits = done.history().stream().filter(e -> e.step() == 6 && e.group() == 2 && e.report() != null).toList();
        assertEquals(5, audits.size());
        for (var review : audits.subList(0, 2)) {
            assertTrue(review.report().receipts().stream().anyMatch(r -> r.check() == Check.REVIEW));
        }
        assertTrue(audits.get(2).gaps().stream().anyMatch(g -> g.contains("书目与核验来源不符")));
        assertFalse(audits.get(2).report().receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        var last = audits.getLast();
        assertTrue(last.report().receipts().stream().allMatch(r -> r.revision().equals(edit.report().revision())));
        assertTrue(last.report().receipts().stream().anyMatch(r -> r.check() == Check.MODEL_OPINION));
        var restored = new Notebook(home, profile);
        assertEquals(done, restored.run(id).orElseThrow());
        ReferenceStage.verifyRecordedAudit(restored, done, last);
        var archive = ReferenceStage.verifiedPublication(restored, id, last);
        assertEquals(List.of(REVISED), archive.index().origins());
        assertEquals(audits.get(3).attempt().id(), archive.comparison().required("initialAttempt").textValue());
        assertEquals(ISSUE, archive.comparison().at("/coordinator/data/rechecks/0/id").textValue());
    }

    // Step.group.turn and the actual request role. Proof and audit verdicts are
    // separate requests, even though neither starts a new research round.
    private static List<String> expectedCalls(int edition) {
        if (edition == 1) return List.of(
                "4.1.1 main", "4.1.1 verdict",
                "5.1.1 reader", "5.1.1 main", "5.1.2 reader", "5.1.2 main",
                "6.1.1 audit", "6.1.2 reader", "6.1.2 audit");
        return List.of(
                "4.1.2 main", "4.1.2 verdict",
                "6.2.1 reader", "6.2.1 main", "6.2.2 reader", "6.2.2 main",
                "6.2.3 audit", "6.2.4 audit", // obsolete URL rejected, then a new seal
                "6.2.5 reader", "6.2.5 audit", "6.2.5 verdict",
                "7.1.1 main");
    }

    private ResearchRun play(Notebook book, ResearchRun ready, int edition) throws Exception {
        var ordinary = new AuditJourneyTest.Script(book, id, edition, home, profile);
        var calls = new LinkedBlockingQueue<Optional<String>>();
        var latest = new AtomicReference<ResearchPilot.Progress>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean carryRegisteredSources() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var run = book.run(id).orElseThrow();
                int turn = run.pending().number();
                assertEquals(run.step(), step);
                String role = independent ? (search ? "reader" : "verdict") : (search ? "audit" : "main");
                calls.add(Optional.of(step + "." + run.group() + "." + turn + " " + role));
                String input = message.input();
                if (step == 4) {
                    assertEquals(edition, turn);
                    return independent ? ProofVerdictTest.pass(input)
                            : FullJourneyTest.countingProof(book.draft(id, edition).orElseThrow().body());
                }
                if (step != 6 || edition == 1 && (turn == 1 || independent)) {
                    return ordinary.send(request, message, search, independent, step);
                }
                if (edition == 1) {
                    // Keep the same theorems. A change to the bibliography alone invalidates this edition.
                    var edit = JSON.createObjectNode().put("mode", "revise").put("title", article.title())
                            .put("body", article.revised().replace(ORIGIN, REVISED)).put("reason", "依首页更正书目来源。");
                    edit.putArray("issues").add("R1");
                    edit.putArray("pending");
                    return reply(false, "已修正来源，须重新核验。", edit);
                }
                if (turn <= 2) return supplementary(book, message, independent, turn);
                var ctx = new Stage.Context(book, home, profile, run, edition, 70, run.pending().revision());
                return recheck(ctx, input, independent, search, turn);
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(4, new ProofStage(), 5, new ReviewStage(),
                6, new ReferenceStage(), 7, new LessonsStage()), latest::set)) {
            var done = pilot.start(ready, 70, Stage.revisionOf(book, id), channel).toCompletableFuture();
            done.whenComplete((result, error) -> calls.add(Optional.empty()));
            // Replaying Lean and checking the Git archive repeatedly can exhaust a
            // cumulative deadline. Only the next expected request earns a fresh wait.
            var expected = expectedCalls(edition);
            for (int i = 0; ; i++) {
                String next = i < expected.size() ? expected.get(i) : "completion";
                var call = calls.poll(2, TimeUnit.MINUTES);
                assertNotNull(call, () -> "Edition " + edition + " stalled before " + next + ", last activity: " + latest.get());
                if (call.isEmpty()) {
                    var result = done.get();
                    assertEquals(expected.size(), i, () -> "Stopped before " + next + ": " + result.gaps());
                    return result;
                }
                assertEquals(next, call.get(), () -> "Unexpected request on edition " + edition);
            }
        }
    }

    private String supplementary(Notebook book, Message message, boolean independent, int turn) throws IOException {
        assertTrue(message.instructions().contains("仅补审"));
        String excerpt = turn == 1 ? AuditJourneyTest.FIRST : AuditJourneyTest.ZERO;
        var data = independent ? AuditJourneyTest.review(book, id, 2, home, profile, excerpt, true)
                : AuditJourneyTest.respond(excerpt, true);
        if (independent) {
            var code = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(message.input());
            assertTrue(code.find());
            data.put("basis", code.group(1));
        }
        var rules = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR);
        return reply(true, "本轮审稿已完成。", data.put("reviewRules", rules.digest()));
    }

    private static String recheck(Stage.Context ctx, String input, boolean independent, boolean search, int turn)
            throws IOException {
        if (turn == 3) {
            assertEquals(ReferenceStageArchive.Previous.empty(Set.of(ISSUE)), ReferenceStageArchive.previous(ctx));
            var old = ctx.run().history().stream().filter(e -> e.step() == 6 && e.group() == 1 && e.report() != null)
                    .findFirst().orElseThrow().report();
            assertThrows(IOException.class, () -> ReferenceStage.materialForCheck(ctx, old.receipts()));
        }
        if (turn < 5) {
            assertFalse(independent);
            // Try the obsolete URL first, then perform a fresh initial audit.
            var audit = AuditJourneyTest.audit("重新初核", turn == 3 ? ORIGIN : REVISED);
            return reply(false, "本版初核已完成，仍需盲核。", audit);
        }
        if (!search) {
            assertTrue(independent);
            var packet = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
            String evidence = packet.required("evidence").textValue();
            assertTrue(evidence.contains(REVISED));
            assertFalse(evidence.contains(ORIGIN));
            return ReferenceVerdictTest.pass(input);
        }
        if (independent) {
            assertFalse(input.contains(ORIGIN));
            return reply(true, "本版全篇参考文献及引用的独立盲核已完成。", AuditJourneyTest.audit("重新盲核", REVISED));
        }
        assertTrue(input.contains(ISSUE));
        var data = AuditJourneyTest.compare();
        data.withArray("rechecks").addObject().put("id", ISSUE).put("now", "R1")
                .put("quote", QUOTE).put("locator", "p.1")
                .put("result", "PASS").put("basis", "依修订后来源的首页复核书目。");
        return reply(true, "本版全篇参考文献及引用均已核验完成，无遗留问题。", data);
    }

    private static String reply(boolean complete, String summary, ObjectNode data) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return answer.set("data", data).toString();
    }
}
