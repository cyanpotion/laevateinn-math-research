package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintFailureTest;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.PREPRINT;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceSourceRecoveryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RETRY = "R1 未能取得可核对的公开原文，继续查证。";
    private static final String PRIVATE = "PrivateDownloadDetail";

    @ParameterizedTest @EnumSource(PublicPreprint.Failure.class)
    void onlyThePublicCategoryBecomesAStudyHint(PublicPreprint.Failure failure) {
        var issue = ReferenceStageSources.Missing.from(PublicPreprintFailureTest.failure(failure));
        assertEquals(failure.name(), issue.name());
        String hint = "R1、R3 " + issue.detail;
        assertTrue(ReferenceStageSources.automatic(hint));
        assertTrue(ReferenceStageSources.guidance(hint));
        assertFalse(ReferenceStageSources.automatic(hint + PRIVATE));
        assertFalse(ReferenceStageSources.automatic(PRIVATE + " " + issue.detail));
    }

    private static void assertReminder(String text, String expected) {
        assertTrue(text.contains("本版上轮未完成点（本机核对）"));
        assertTrue(text.contains(expected));
        assertTrue(text.contains("请重新核对"));
        assertFalse(text.contains(PRIVATE));
    }

    @ParameterizedTest @EnumSource(value = Meaning.class, names = {"INCOMPLETE", "BLOCKED"})
    void failedPublicLookupCanResumeOnlyWithAnUnfinishedInitialAudit(Meaning first, @TempDir Path home)
            throws Exception {
        checkRecovery(first, false, home, new IOException(PRIVATE), RETRY);
    }

    @Test void privateSourceChoiceStopsBeforeAdoptingTheInitialAudit(@TempDir Path home) throws Exception {
        checkRecovery(Meaning.BLOCKED, true, home, new IOException(PRIVATE), RETRY);
    }

    @Test
    void remoteTimeoutSurvivesReopenForTheSameEdition(@TempDir Path home) throws Exception {
        var failure = PublicPreprintFailureTest.failure(PublicPreprint.Failure.TIMEOUT);
        checkRecovery(Meaning.INCOMPLETE, false, home, failure, "R1 获取公开原文超时，请重试同一版本。");
    }

    private void checkRecovery(Meaning first, boolean playerChoice, Path home, IOException failure, String expected)
            throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        // The second attempt can seal the initial table. Do not dispatch a blind reader in this fixture.
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
                + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + PREPRINT);
        String revision = Stage.revisionOf(book, id);
        var run = AuditJourneyTest.afterProofSkip(id, revision, 2);
        while (run.status() == Status.READY) {
            run = run.dispatch(revision, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
        }
        run = book.saveRun(id, LegacySkip.skip(run));
        String question = "是否允许改用私人原件？";
        var calls = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            int downloads;

            @Override public boolean valid() { return true; }

            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> {
                    assertTrue(active.getAsBoolean());
                    assertEquals(PREPRINT, origin);
                    calls.add("fetch");
                    if (++downloads == 1) throw failure;
                    return Optional.of(PublicPreprint.verify(origin,
                            PublicPreprintTest.stamped("2401.12345v2", AuditJourneyTest.QUOTE + ".")));
                });
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(6, step);
                assertTrue(search);
                assertFalse(independent);
                var reopened = new Notebook(home, profile);
                var pending = reopened.run(id).orElseThrow();
                assertEquals(request, pending.pending().calls().coordinator());
                int turn = pending.pending().number();
                calls.add("main" + turn);
                if (turn == 2) {
                    assertReminder(message.input(), expected);
                    var context = new Stage.Context(reopened, home, profile, pending, 1, 70, revision);
                    assertReminder(new ReferenceStage().context(context), expected);
                    assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, id, 1, profile, PREPRINT));
                }
                Meaning status = turn == 1 ? first : Meaning.INCOMPLETE;
                String gap = playerChoice ? question : status == Meaning.BLOCKED
                        ? "暂未取得公开原文。" : "仍需独立盲核及对照。";
                String summary = (status == Meaning.BLOCKED ? "初核受阻，" : "本版全篇参考文献及引用初核已完成，") + gap;
                var reply = JSON.createObjectNode().put("status", status.name()).put("summary", summary).put("quote", summary);
                reply.putArray("gaps").add(gap);
                var audit = AuditJourneyTest.audit("核对树的连通性定义", PREPRINT);
                if (playerChoice) audit.put("playerDecision", "PRIVATE_SCOPE");
                reply.set("data", audit);
                return reply.toString();
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        List.of(PREPRINT + "/history"));
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            result = pilot.start(run, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
        var reopened = new Notebook(home, profile);
        assertEquals(result, reopened.run(id).orElseThrow());
        assertEquals(6, result.step());
        var attempts = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        var initial = attempts.getFirst();
        assertFalse(initial.gaps().toString().contains(PRIVATE));
        assertEquals(playerChoice, ResearchPilot.awaitingChoice(result));
        if (playerChoice) {
            assertEquals(Action.BLOCK, initial.action());
            assertEquals(Meaning.BLOCKED, initial.report().meaning());
            assertTrue(initial.gaps().contains(question));
            assertTrue(initial.report().receipts().isEmpty());
            assertTrue(reopened.store().readEvidence(id, ReferenceStageArchive.path(initial.attempt().id())).isEmpty());
            assertEquals(List.of("main1", "fetch"), calls);
            assertEquals(Status.BLOCKED, result.status());
            assertEquals(1, attempts.size());
            assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, id, 1, profile, PREPRINT));
            return;
        }
        assertEquals(Action.RETRY, initial.action(), initial.gaps()::toString);
        assertEquals(Meaning.INCOMPLETE, initial.report().meaning());
        assertEquals(List.of(Check.COMMIT), initial.report().receipts().stream().map(StepReport.Receipt::check).toList());
        var packet = ReferenceStageArchive.committed(reopened, id, initial);
        assertEquals(JSON.valueToTree(List.of(expected)), packet.path("sourceGaps"));
        assertFalse(packet.toString().contains(PRIVATE));
        assertFalse(packet.path("sealed").asBoolean());
        assertEquals(first == Meaning.BLOCKED ? List.of(expected, ResearchPilot.AUTO_RETRY) : List.of(expected),
                initial.report().localGaps());
        assertEquals(List.of("main1", "fetch", "main2", "fetch"), calls);
        assertEquals(Status.LIMIT, result.status(), result.gaps()::toString);
        assertEquals(2, attempts.size());
        var sealed = attempts.getLast();
        assertEquals(Action.RETRY, sealed.action());
        assertEquals(Meaning.INCOMPLETE, sealed.report().meaning());
        assertTrue(sealed.report().receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        var saved = ReferenceStageArchive.committed(reopened, id, sealed);
        assertTrue(saved.path("sealed").asBoolean());
        assertEquals(SourceDesk.matchQuote(reopened, id, 1, profile, PREPRINT, AuditJourneyTest.QUOTE, 1).orElseThrow(),
                saved.at("/sourcePages/C1").textValue());
    }
}
