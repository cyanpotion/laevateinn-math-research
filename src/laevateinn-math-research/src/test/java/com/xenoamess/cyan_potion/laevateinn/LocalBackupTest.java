package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Offline restore rehearsal for the three independent locations in manual/storage-map.md. */
final class LocalBackupTest {
    @TempDir Path root;

    @Test void copiedPreferenceStillSelectsTheOldShelfUntilRetargeted() throws IOException {
        Path home = Files.createDirectory(root.resolve("game"));
        Path player = Files.createDirectory(root.resolve("player"));
        Path shelf = Files.createDirectory(root.resolve("external papers"));
        Files.writeString(player.resolve("collection.txt"), shelf.toString());
        var original = new Notebook(home, player, shelf);
        var topic = original.topics().add("Paths", "How many edges?");
        String id = original.start(topic.id(), "stable").id();
        original.saveDraft(id, "Paths", "One edge.");
        var paper = original.saveDraft(id, "Paths", "Two edges.");
        var gitRef = Path.of(".git", "refs", "heads", "master");
        String head = Files.readString(paper.directory().resolve(gitRef));

        Path movedHome = Files.createDirectory(root.resolve("new game"));
        Path movedShelf = copy(shelf, root.resolve("restored papers"));
        var shelfOnly = new Notebook(movedHome, root.resolve("blank profile"), movedShelf);
        assertEquals(original.run(id), shelfOnly.run(id));
        assertEquals(original.origin(id), shelfOnly.origin(id));
        assertTrue(shelfOnly.topics().cards().isEmpty());

        Path movedPlayer = copy(player, root.resolve("restored player"));
        try (var room = new ResearchSession(movedHome, movedPlayer, false)) {
            assertEquals(shelf, room.collection);
            assertEquals(paper.directory(), room.notebook.store().open(id).directory());
        }
        DesktopPaths.checkCollection(movedHome, movedPlayer, movedShelf);
        Files.writeString(movedPlayer.resolve("collection.txt"), movedShelf.toString());
        try (var room = new ResearchSession(movedHome, movedPlayer, false)) {
            assertEquals(id, room.cards.getFirst().paperId());
            var restored = room.notebook;
            var opened = restored.start(topic.id(), "stable");
            assertEquals(movedShelf, opened.directory().getParent());
            assertEquals(head, Files.readString(opened.directory().resolve(gitRef)));
            for (int edition : List.of(1, 2)) {
                assertEquals(original.draft(id, edition), restored.draft(id, edition));
                assertEquals(-1L, Files.mismatch(original.store().pdf(id, edition).orElseThrow(),
                        restored.store().pdf(id, edition).orElseThrow()));
            }
            restored.saveDraft(id, 2, "Paths", "Three edges.");
            assertEquals(3, restored.store().open(id).versions().size());
            assertNotEquals(head, Files.readString(opened.directory().resolve(gitRef)));
        }
        assertEquals(2, original.store().open(id).versions().size());
        assertEquals(head, Files.readString(paper.directory().resolve(gitRef)));
        assertEquals(shelf.toString(), Files.readString(player.resolve("collection.txt")));
    }

    @Test void editionMetadataMovesButLessonDraftAndSharedBookHaveDifferentRecoveryRules() throws IOException {
        Path home = Files.createDirectory(root.resolve("game"));
        Path profile = Files.createDirectory(root.resolve("player"));
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Sets", "Does a minimum exist?").id(), "stable").id();
        book.saveDraft(id, "Sets", "Consider the empty set.");
        var form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("英文题名=", "英文题名=Separate metadata");
        assertTrue(PreprintDesk.save(book, id, 1, home, profile, form).startsWith("已保存"));
        String editor = PreprintDesk.template(book, id, 1, home, profile);
        var notes = LessonDraft.open(book, id, 1, home, profile);
        var fields = List.of("检查空集", "", "", "", "");
        notes.save(notes.version(), fields);
        var lesson = new Lesson("假设非空", "空集没有最小元", "反例一", "讨论最小元时", "先核对非空条件");
        var request = ResearchRun.start(id, 7).dispatch(LessonBook.revision(book.store(), id), "rules");
        new LessonBook(home).save(book.store(), request, lesson);

        Path restoredHome = Files.createDirectory(root.resolve("new game"));
        copy(home.resolve("researches"), restoredHome.resolve("researches"));
        Path restoredProfile = copy(profile, root.resolve("new player"));
        var restored = new Notebook(restoredHome, restoredProfile);
        assertTrue(PreprintDesk.template(restored, id, 1, restoredHome, restoredProfile)
                .contains("英文题名=Separate metadata"));
        assertTrue(PreprintDesk.save(restored, id, 1, restoredHome, restoredProfile, editor).startsWith("未保存"));
        assertTrue(LessonDraft.open(restored, id, 1, restoredHome, restoredProfile).fields().isEmpty());
        assertEquals(fields, LessonDraft.open(book, id, 1, home, profile).fields());

        var library = new LessonBook(restoredHome);
        assertThrows(IOException.class, () -> library.select(List.of(id)));
        copy(home.resolve("paper_lessons_learned"), restoredHome.resolve("paper_lessons_learned"));
        assertEquals(List.of(lesson), library.select(List.of(id)));
        assertEquals(book.run(id), restored.run(id));
    }

    private static Path copy(Path source, Path target) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) Files.copy(path, target.resolve(source.relativize(path)));
        }
        return target;
    }
}
