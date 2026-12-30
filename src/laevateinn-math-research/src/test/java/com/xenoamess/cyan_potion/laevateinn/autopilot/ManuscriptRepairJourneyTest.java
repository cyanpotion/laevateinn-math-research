package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class ManuscriptRepairJourneyTest {
    private static final String MARKER = "@manuscript/main.tex";

    private static String reply(String body) {
        var data = ManuscriptJourneyTest.opening().put("body", body);
        // COMPLETE exercises the submission validator. The unresolved argument keeps the result a local draft.
        data.putObject("selfCheck").put("novelty", true).put("argument", false).put("citations", true);
        return """
                {"status":"COMPLETE","summary":"初稿已写完，论证仍需核对。","quote":"初稿已写完","gaps":[],"data":%s}
                """.formatted(data);
    }

    @Test void repairsTheSelectedWorkspaceFormulaInlineAndReopensOnlyTheCorrectedDraft(@TempDir Path profile)
            throws Exception {
        var home = Path.of(".");
        var shelf = profile.resolve("collection");
        var book = new Notebook(home, profile, shelf);
        var topic = book.topics().add(ManuscriptJourneyTest.TITLE, ManuscriptJourneyTest.QUESTION);
        var id = book.start(topic.id(), "stable", 1).id();
        var selected = ManuscriptJourneyTest.opening().path("body").textValue()
                .replace("# Introduction\n", "# Introduction\nSum: $\\badcommand{n}$.\n");
        var corrected = selected.replace("\\badcommand{n}", "2(n-1)");
        var corrections = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                                String revision, boolean proofFiles) {
                assertEquals(1, step);
                assertTrue(search);
                assertTrue(message.instructions().contains(MARKER));
                return new ResearchPilot.Response(reply(MARKER), List.of(), null, selected);
            }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                assertEquals(1, step);
                assertFalse(search);
                assertFalse(blind);
                corrections.add(message);
                return reply(corrected);
            }
        };
        ResearchRun run;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        assertEquals(1, corrections.size(), run.gaps()::toString);
        var message = corrections.getFirst();
        assertTrue(message.input().contains(selected));
        assertTrue(message.instructions().contains("data.body 第 5 行第 7 列"));
        assertTrue(message.instructions().contains("直接在 data.body 内联提交"));

        assertEquals(List.of(ResearchRun.Action.DISPATCH, ResearchRun.Action.RETRY),
                run.history().stream().map(ResearchRun.Event::action).toList());
        assertTrue(run.gaps().stream().anyMatch(gap -> gap.contains("论证")), run.gaps()::toString);
        var reopened = new Notebook(home, profile, shelf);
        assertEquals(run, reopened.run(id).orElseThrow());
        var draft = OpeningDraft.read(reopened, run, 1).orElseThrow();
        assertEquals(ManuscriptJourneyTest.TITLE, draft.title());
        assertEquals(corrected, draft.body());
        assertTrue(reopened.store().open(id).versions().isEmpty());
    }
}
