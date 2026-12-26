package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CheckpointIntegrityTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path home;

    @Test void damagedCheckpointsCannotBePromotedOrRewrittenAsSuccessful() throws IOException {
        var book = new Notebook(home, home);
        var card = book.topics().add("Trees", "How many edges?");
        var paper = book.start(card.id(), "stable");
        var state = paper.directory().resolve("research/workflow/state.json");
        var saved = Files.readAllBytes(state);
        var original = book.run(paper.id()).orElseThrow();
        var nodes = (ObjectNode) JSON.readTree(saved);
        var run = (ObjectNode) nodes.get("run");
        for (var malformed : List.of(
                run.deepCopy().put("phase", ResearchRun.Status.SHELVED.ordinal()),
                run.deepCopy().put("phase", "SHELVED"),
                run.deepCopy().put("phase", "SHELVED").put("step", 7),
                run.deepCopy().put("phase", "POOL"),
                run.deepCopy().put("step", 1.9),
                run.deepCopy().put("hold", 0))) {
            nodes.set("run", malformed);
            byte[] bytes = JSON.writeValueAsBytes(nodes);
            Files.write(state, bytes);
            assertThrows(IOException.class, () -> book.run(paper.id()));
            assertThrows(IOException.class, () -> book.start(card.id(), "stable"));
            assertThrows(IOException.class, () -> book.saveRun(paper.id(), original.pause()));
            assertArrayEquals(bytes, Files.readAllBytes(state));
            var local = book.localTopics(1).getFirst();
            assertTrue(local.incomplete());
            assertEquals("", local.question());
        }
        Files.write(state, saved);
        assertEquals(original, book.run(paper.id()).orElseThrow());
    }

    @Test void legitimateLateCompletionSurvivesRestartWithAnExplicitResume() throws IOException {
        var book = new Notebook(home, home);
        var card = book.topics().add("Leaves", "Is the tree finite?");
        String id = book.start(card.id(), "stable").id();
        var pending = ResearchRun.start(id, 7).dispatch("v1", "rules").pause();
        var receipts = StepReport.required(7).stream().map(check ->
                new StepReport.Receipt(check, "v1", "synthetic", check.name())).toList();
        var report = new StepReport("v1", "整理完成", StepReport.Meaning.COMPLETE, "整理完成", List.of(), receipts);
        var paused = pending.finish(pending.pending().id(), report);
        book.saveRun(id, paused);
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
        book.saveRun(id, paused.resume());
        assertEquals(Notebook.Kind.COMPLETED, new Notebook(home, home).kind(id));
    }
}
