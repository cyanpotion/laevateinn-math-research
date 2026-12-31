package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceSourceChoiceTest {
    @TempDir Path home;
    private Path profile;
    private String revision;

    private ResearchRun prepare(int limit, boolean compiled) throws Exception {
        copyRules(home, 6);
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "How many edges?").id(), "", limit).id();
        String body = FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + PREPRINT;
        if (compiled) book.saveArticle(id, 0, "Trees", body);
        else book.saveDraft(id, 0, "Trees", body);
        revision = Stage.revisionOf(book, id);
        var run = afterProofSkip(id, revision, limit);
        while (run.status() == Status.READY) {
            run = run.dispatch(revision, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
        }
        return book.saveRun(id, run.skip());
    }

    private ResearchRun start(ResearchRun ready, ResearchPilot.Channel channel) throws Exception {
        var book = new Notebook(home, profile);
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
            assertEquals(result, new Notebook(home, profile).run(ready.id()).orElseThrow());
            return result;
        }
    }

    private static class NoSources implements ResearchPilot.Channel {
        int calls;
        @Override public boolean valid() { return true; }
        @Override public boolean continueVerification() { return true; }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            assertEquals(6, step);
            assertTrue(search);
            assertFalse(independent);
            assertTrue(++calls <= 3, "Unexpected automatic retry");
            throw Unavailable.accepted(calls == 2 ? Unavailable.Issue.SEARCH_PAGES_ONLY : Unavailable.Issue.NO_SOURCE);
        }
    }

    @ParameterizedTest @ValueSource(ints = {1, 6})
    void sameEditionStopsAcrossGroupsAndAnExplicitRetryTriesOnce(int limit) throws Exception {
        var channel = new NoSources();
        var result = start(prepare(limit, false), channel);
        assertEquals(3, channel.calls);
        assertEquals(limit == 1 ? Status.LIMIT : Status.BLOCKED, result.status());
        assertTrue(ResearchPilot.awaitingChoice(result));
        assertTrue(result.referenceChoiceReason().contains("3 次"));
        var attempts = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.RETRY, Action.BLOCK),
                attempts.stream().map(ResearchRun.Event::action).toList());
        assertTrue(attempts.stream().allMatch(ResearchPilot::missingSourceRetry));
        assertEquals(attempts.getFirst().report().reply(), attempts.getLast().report().reply());
        assertTrue(attempts.getLast().report().receipts().isEmpty());
        var retry = new Notebook(home, profile).saveRun(result.id(), result.retryReferences());
        assertFalse(ResearchPilot.awaitingChoice(retry));
        var next = new NoSources();
        var stopped = start(retry, next);
        assertEquals(1, next.calls);
        assertTrue(ResearchPilot.awaitingChoice(stopped));
        assertTrue(stopped.referenceChoiceReason().contains("1 次"));
        assertTrue(ResearchPilot.missingSourceRetry(stopped.history().getLast()));
    }

    @Test void anUnrelatedFailureAfterTwoMissingSourcesDoesNotOfferASkip() throws Exception {
        var channel = new NoSources() {
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (calls < 2) return super.send(request, message, search, independent, step);
                throw Unavailable.accepted(Unavailable.Issue.CONNECTION);
            }
        };
        var result = start(prepare(3, false), channel);
        assertEquals(2, channel.calls);
        assertEquals(Action.INTERRUPT, result.history().getLast().action());
        assertFalse(ResearchPilot.awaitingChoice(result));
        assertFalse(result.awaitingReferenceChoice());
    }

    private static ResearchPilot.Response initialAudit() {
        String reply = """
                {"status":"INCOMPLETE","summary":"仍需核对原文。","quote":"仍需核对原文",
                 "gaps":["仍需独立盲核及对照。"],"data":%s}
                """.formatted(audit("核对树的连通性定义", PREPRINT));
        return new ResearchPilot.Response(reply, List.of(PREPRINT + "/history"));
    }

    @Test void failedBlindSearchRetainsTheInitialSealAfterReopeningAndRetrying() throws Exception {
        assumeTrue(TexCompiler.available());
        var ready = prepare(6, true);
        var book = new Notebook(home, profile);
        registerSource(book, ready.id(), 1, home, profile, PREPRINT);
        var channel = new NoSources() {
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                assertTrue(search);
                assertEquals(6, step);
                if (++calls == 1) {
                    assertFalse(independent);
                    return initialAudit();
                }
                assertTrue(calls <= 5);
                assertTrue(independent, "The sealed initial audit must survive the source failure");
                throw Unavailable.accepted(Unavailable.Issue.NO_SOURCE);
            }
        };
        var result = start(ready, channel);
        assertEquals(4, channel.calls);
        assertTrue(ResearchPilot.awaitingChoice(result));
        assertTrue(ResearchPilot.missingSourceRetry(result.history().getLast()));
        var retry = book.saveRun(ready.id(), result.retryReferences());
        var stopped = start(retry, channel);
        assertEquals(5, channel.calls);
        assertTrue(stopped.referenceChoiceReason().contains("1 次"));
    }

    @Test void completedSearchAndUnsuccessfulPublicDownloadsShareTheStreakAndKeepTheArchive() throws Exception {
        assumeTrue(TexCompiler.available());
        var channel = new NoSources() {
            int downloads;
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> {
                    downloads++;
                    throw new IOException("PrivateDownloadDetail");
                });
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step)
                    throws IOException, InterruptedException {
                if (calls == 1) return super.sendObserved(request, message, search, independent, step);
                assertTrue(++calls <= 3);
                return initialAudit();
            }
        };
        var result = start(prepare(3, true), channel);
        assertEquals(3, channel.calls);
        assertEquals(2, channel.downloads);
        assertTrue(ResearchPilot.awaitingChoice(result));
        var blocked = result.history().getLast();
        assertFalse(ResearchPilot.missingSourceRetry(blocked));
        assertEquals(Action.BLOCK, blocked.action());
        assertEquals("仍需核对原文。", blocked.report().reply());
        assertFalse(blocked.gaps().toString().contains("PrivateDownloadDetail"));
        var packet = ReferenceStageArchive.committed(new Notebook(home, profile), result.id(), blocked);
        String gap = packet.at("/sourceGaps/0").textValue();
        assertTrue(ReferenceStageSources.automatic(gap));
        assertTrue(blocked.report().localGaps().contains(gap));
        assertFalse(packet.path("sealed").asBoolean());
    }
}
