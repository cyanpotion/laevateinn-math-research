package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ResearchPilotPauseBeforeSendTest {
    private enum Cause { PAUSE, LOCAL_FAILURE, REFUSAL, UNKNOWN }

    @ParameterizedTest
    @EnumSource(Cause.class)
    void onlyAnUnsentPauseResumesWithoutResolvingABlocker(Cause cause, @TempDir Path profile) throws Exception {
        Path home = Path.of(".");
        Path collection = profile.resolve("collection");
        var book = new Notebook(home, profile, collection);
        String id = book.start(book.topics().add("Trees", "How many leaves?").id(), "", 1).id();
        book.saveDraft(id, 0, "Trees", "Every tree is connected [1].\n# References\n"
                + "[1] A. Author. Trees. 2020. https://example.org/trees");
        String revision = Stage.revisionOf(book, id);
        var review = ResearchRun.start(id, 5, 1).dispatch(revision, "fixture");
        var initial = review.finish(review.pending().id(), StepReport.unverified(revision, "未审阅")).skip()
                .dispatch(revision, "fixture", ResearchRun.CallIds.random());
        // Group two requires a complete journal replay when the notebook is opened again.
        var ready = book.saveRun(id, initial.finish(initial.pending().id(),
                StepReport.unverified(revision, "需核对原文")).extend());
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            var channel = new ResearchPilot.Channel() {
                int calls;
                @Override public boolean valid() { return true; }
                @Override public String previousAttempts(int step) throws IOException {
                    assertEquals(6, step);
                    if (cause == Cause.PAUSE || cause == Cause.LOCAL_FAILURE) {
                        pilot.change(id, ResearchRun::pause);
                        if (cause == Cause.LOCAL_FAILURE) throw new IOException("history unavailable");
                    }
                    return "";
                }
                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException {
                    assertEquals(1, ++calls);
                    pilot.change(id, ResearchRun::pause);
                    if (cause == Cause.UNKNOWN) throw new IOException("no delivery receipt");
                    throw ResearchPilot.Unavailable.rejected(ResearchPilot.Unavailable.Issue.REQUEST_REJECTED);
                }
            };
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(cause == Cause.PAUSE || cause == Cause.LOCAL_FAILURE ? 0 : 1, channel.calls);
        }
        assertEquals(Status.PAUSED, result.status());
        assertEquals(ready.total(), result.total());
        assertEquals(ready.used(), result.used());
        assertEquals(ready.group(), result.group());
        assertEquals(cause == Cause.UNKNOWN, result.pending() != null);
        var reopened = new Notebook(home, profile, collection);
        assertEquals(result, reopened.run(id).orElseThrow());
        var resumed = reopened.saveRun(id, result.resume());
        assertEquals(switch (cause) {
            case PAUSE -> Status.READY;
            case LOCAL_FAILURE, REFUSAL -> Status.BLOCKED;
            case UNKNOWN -> Status.UNKNOWN;
        }, resumed.status());
        if (cause == Cause.PAUSE) {
            assertEquals(ready.gaps(), resumed.gaps());
            var fresh = resumed.dispatch(revision, "fixture", ResearchRun.CallIds.random());
            reopened.saveRun(id, fresh);
            assertEquals(fresh, new Notebook(home, profile, collection).run(id).orElseThrow());
        }
    }
}
