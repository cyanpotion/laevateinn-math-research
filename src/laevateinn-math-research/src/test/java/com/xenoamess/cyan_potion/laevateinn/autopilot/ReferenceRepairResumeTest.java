package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceRepairResumeTest {
    private static final String BODY = "Every tree is connected [1].\n# References\n"
            + "[1] A. Example. Trees. 2025. https://example.invalid/trees";

    @Test void unchangedProposalKeepsItsFindingsThroughAnInterruptedAutomaticRetry(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", 3).id();
        book.saveDraft(id, 0, "Trees", BODY);
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, 3);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        var prompts = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(6, step);
                assertTrue(search);
                assertFalse(independent);
                prompts.add(message.input());
                if (prompts.size() == 2) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.UNKNOWN);
                return """
                        {"status":"INCOMPLETE","summary":"引文仍待修订。","quote":"引文仍待修订","gaps":[],
                         "data":{"mode":"revise","title":"Trees","body":%s,"reason":"引文须注明定义的位置。",
                         "issues":["C1"],"pending":["R1","R99"]}}
                        """.formatted(new JsonMapper().writeValueAsString(BODY));
            }
        };
        var interrupted = start(book, profile, book.saveRun(id, run), channel);
        assertEquals(ResearchRun.Status.UNKNOWN, interrupted.status(), interrupted.gaps()::toString);
        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(interrupted, saved);
        var ready = saved.interrupted(saved.pending().id(), "已确认本次答复丢失").recover();
        var result = start(reopened, profile, reopened.saveRun(id, ready), channel);

        assertEquals(3, prompts.size());
        for (String retry : prompts.subList(1, 3)) {
            assertTrue(retry.contains("修订稿未采纳"));
            assertTrue(retry.contains("I1-C1-EDIT"));
            assertTrue(retry.contains("I1-R1-PENDING"));
            assertFalse(retry.contains("I1-R99-PENDING"));
        }
        assertEquals(revision, Stage.revisionOf(reopened, id));
        var rejected = result.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, rejected.action());
        var packet = ReferenceStageArchive.committed(reopened, id, rejected);
        assertEquals(Set.of("I1-C1-EDIT", "I1-R1-PENDING"), ReferenceStageIssues.stored(packet.path("issues")));
        assertFalse(packet.at("/coordinator/data").has("body"));
    }

    private static ResearchRun start(Notebook book, Path profile, ResearchRun ready, ResearchPilot.Channel channel)
            throws Exception {
        try (var pilot = new ResearchPilot(book, Path.of("").toAbsolutePath(), profile, 1,
                Map.of(6, new ReferenceStage()), ignored -> {})) {
            return pilot.start(ready, 70, Stage.revisionOf(book, ready.id()), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
    }
}
