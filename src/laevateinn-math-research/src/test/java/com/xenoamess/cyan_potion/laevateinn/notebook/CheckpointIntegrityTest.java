package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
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

    @Test void olderReportsAreUnattributedAndStillRequireEveryOriginalField() throws IOException {
        var book = new Notebook(home, home);
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "");
        var pending = book.run(paper.id()).orElseThrow().dispatch("draft", "rules");
        var report = new StepReport("draft", "有待核实", StepReport.Meaning.BLOCKED, "有待核实",
                List.of("模型反馈", "本机反馈"), List.of(), 1);
        var blocked = pending.finish(pending.pending().id(), report);
        book.saveRun(paper.id(), blocked);
        var reopened = new Notebook(home, home);
        var stored = reopened.run(paper.id()).orElseThrow().history().getLast().report();
        assertEquals(List.of("本机反馈"), stored.localGaps());
        var file = paper.directory().resolve("research/workflow/state.json");
        var tree = JSON.readTree(Files.readAllBytes(file));
        var past = (ObjectNode) tree.at("/run/history/1/report");
        past.remove("localGapCount");
        Files.write(file, JSON.writeValueAsBytes(tree));
        var legacy = reopened.run(paper.id()).orElseThrow().history().getLast().report();
        assertEquals(report.unresolved(), legacy.unresolved());
        assertEquals(List.of(), legacy.localGaps());
        past.put("localGapCount", 3);
        Files.write(file, JSON.writeValueAsBytes(tree));
        assertThrows(IOException.class, () -> reopened.run(paper.id()));
        past.remove("localGapCount");
        past.remove("quote");
        Files.write(file, JSON.writeValueAsBytes(tree));
        assertThrows(IOException.class, () -> reopened.run(paper.id()));
    }

    @Test void legitimateLateCompletionSurvivesRestartWithAnExplicitResume() throws IOException {
        var book = new Notebook(home, home);
        var card = book.topics().add("Leaves", "Is the tree finite?");
        String id = book.start(card.id(), "stable").id();
        book.saveDraft(id, 0, "Trees", "A finite tree.");
        var pending = ResearchRun.start(id, 7).dispatch(LessonBook.revision(book.store(), id), "rules");
        var paused = pending.pause().finish(pending.pending().id(), complete(book, pending));
        book.saveRun(id, paused);
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
        Files.move(book.store().open(id).directory().resolve(".local"), home.resolve("old-local"));
        var reopened = new Notebook(home, home);
        reopened.saveRun(id, reopened.run(id).orElseThrow().resume());
        assertEquals(Notebook.Kind.COMPLETED, new Notebook(home, home).kind(id));
    }

    @Test void resumingRepairsOnlyMissingSharedRowsFromTheOriginalLesson() throws IOException {
        var book = new Notebook(home, home);
        String id = book.start(book.topics().add("Leaves", "Is the tree finite?").id(), "").id();
        book.saveDraft(id, "Trees", "A finite tree.");
        var pending = ResearchRun.start(id, 7).dispatch(LessonBook.revision(book.store(), id), "rules");
        var paused = pending.pause().finish(pending.pending().id(), complete(book, pending));
        book.saveRun(id, paused);
        Path root = home.resolve("paper_lessons_learned");
        var article = root.resolve(id + ".md");
        byte[] saved = Files.readAllBytes(article);
        Files.writeString(root.resolve("README.md"), "- [other](other.md)\n");
        Files.writeString(root.resolve("paper_checklist.md"), "- [ ] 另篇记录\n");
        var reopened = new Notebook(home, home);
        var done = reopened.saveRun(id, reopened.run(id).orElseThrow().resume());
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        assertEquals(paused.used(), done.used());
        assertArrayEquals(saved, Files.readAllBytes(article));
        assertTrue(Files.readString(root.resolve("README.md")).startsWith("- [other](other.md)\n"));
        assertTrue(Files.readString(root.resolve("paper_checklist.md")).startsWith("- [ ] 另篇记录\n"));
        assertEquals(1, new LessonBook(home).select(List.of(id)).size());
    }

    @Test void manualNoteForTheSameEditionCannotReplaceAHeldRequest() throws IOException {
        var book = new Notebook(home, home);
        String id = book.start(book.topics().add("Leaves", "Is the tree finite?").id(), "").id();
        book.saveDraft(id, "Trees", "A finite tree.");
        String revision = LessonBook.revision(book.store(), id);
        var manual = new LessonBook(home);
        manual.saveManual(book.store(), id, 1, revision, new Lesson("假设", "发现", "定理一", "有限树", "核对条件"));
        Path file = home.resolve("paper_lessons_learned").resolve(id + ".md");
        byte[] before = Files.readAllBytes(file);
        var pending = ResearchRun.start(id, 7).dispatch(revision, "rules");
        var paused = pending.pause().finish(pending.pending().id(), complete(book, pending));
        book.saveRun(id, paused);
        byte[] after = Files.readAllBytes(file);
        Files.write(file, before);
        var reopened = new Notebook(home, home);
        assertThrows(IOException.class, () -> reopened.saveRun(id, paused.resume()));
        assertEquals(paused, reopened.run(id).orElseThrow());
        assertArrayEquals(before, Files.readAllBytes(file));
        Files.write(file, after);
        assertEquals(ResearchRun.Status.SHELVED, reopened.saveRun(id, paused.resume()).status());
    }

    private StepReport complete(Notebook book, ResearchRun pending) throws IOException {
        var checks = new LessonBook(home).save(book.store(), pending,
                new Lesson("假设", "发现", "定理一", "有限树", "核对条件"));
        return new StepReport(pending.pending().revision(), "整理完成", StepReport.Meaning.COMPLETE,
                "整理完成", List.of(), checks);
    }

    @Test void staleLessonsCannotShelveAnotherWindowsRevisionOrGrantAffection() throws IOException {
        var book = new Notebook(home, home);
        var writer = new Notebook(home, home);
        String id = book.start(book.topics().add("Trees", "How many leaves?").id(), "").id();
        book.saveDraft(id, 0, "Trees", "Theorem A.");
        var pending = ResearchRun.start(id, 7).dispatch(LessonBook.revision(book.store(), id), "rules");
        book.saveRun(id, pending);
        var report = complete(book, pending);
        var finalRun = pending.finish(pending.pending().id(), report);
        assertEquals(ResearchRun.Status.SHELVED, finalRun.status());
        writer.saveDraft(id, 1, "Trees", "Theorem B.");
        assertThrows(IOException.class, () -> book.saveRun(id, finalRun));
        var late = pending.pause().finish(pending.pending().id(), report);
        assertThrows(IOException.class, () -> book.saveRun(id, late));
        assertEquals(pending, writer.run(id).orElseThrow());
        assertEquals(Notebook.Kind.NOTES, writer.kind(id));
        assertEquals(0, new Career(home).refresh(writer).completed());
    }

    @Test void stalePauseCannotResumeOntoAnIdenticalButNewEdition() throws IOException {
        var book = new Notebook(home, home);
        String id = book.start(book.topics().add("Leaves", "How many?").id(), "").id();
        book.saveDraft(id, "Trees", "A star.");
        var pending = ResearchRun.start(id, 7).dispatch(LessonBook.revision(book.store(), id), "rules");
        var paused = pending.pause().finish(pending.pending().id(), complete(book, pending));
        book.saveRun(id, paused);
        var other = new Notebook(home, home);
        other.saveDraft(id, 1, "Trees", "A star.");
        assertEquals(other.store().readVersion(id, 1), other.store().readVersion(id, 2));
        assertThrows(IOException.class, () -> other.saveRun(id, other.run(id).orElseThrow().resume()));
        assertEquals(paused, book.run(id).orElseThrow());
        assertEquals(0, new Career(home).refresh(other).completed());
    }
}
