package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class WorkspaceRelocationTest {
    @Test void restoringTheInstallationKeepsTwoWorkingDraftsOfTheSameEditionSeparate(@TempDir Path root)
            throws Exception {
        Path home = Files.createDirectory(root.resolve("original"));
        Path profile = root.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Paths", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Paths", "A path on three vertices has two edges.");
        String revision = LessonBook.revision(book.store(), id);
        Path shelf = book.collection();
        try (var work = open(home, shelf, id, revision)) {
            work.restoreManuscript("Unsubmitted counting argument.");
        }
        var journal = SubmissionHistory.append(home, shelf, id, null, 1, "PLAYER", "Default journal notes.");
        var preprint = SubmissionHistory.appendPreprint(home, shelf, id, null, 1, "PLAYER", "Default preprint notes.");

        // Library copy retains both the paper ID and revision. Its external path selects a new workspace.
        Path external = root.resolve("外置 副本");
        assertEquals(external, CollectionMigration.preview(shelf, external, profile).copy().verifyForSwitch());
        var other = new Notebook(home, profile, external);
        assertEquals(revision, LessonBook.revision(other.store(), id));
        try (var work = open(home, external, id, revision)) {
            assertFalse(work.hasManuscript());
            work.restoreManuscript("Unsubmitted induction argument.");
        }
        var otherJournal = SubmissionHistory.append(home, external, id, null, 1, "PLAYER", "External journal notes.");
        var otherPreprint = SubmissionHistory.appendPreprint(home, external, id, null, 1, "PLAYER", "External preprint notes.");

        // Copy the closed installation including hidden state and lock files. The external shelf stays put.
        Path restored = root.resolve("恢复 安装");
        try (var paths = Files.walk(home)) {
            for (Path path : paths.toList()) Files.copy(path, restored.resolve(home.relativize(path)));
        }
        Files.move(home, root.resolve("offline"));
        var resumed = new Notebook(restored, profile);
        Path local = resumed.collection();
        assertEquals(revision, LessonBook.revision(resumed.store(), id));
        try (var work = open(restored, local, id, revision)) {
            work.restoreManuscript(resumed.draft(id).orElseThrow().body());
            assertEquals("Unsubmitted counting argument.", work.manuscript().orElseThrow());
        }
        assertEquals(preprint.entries(), SubmissionHistory.readPreprints(restored, local, id).entries());
        var continued = SubmissionHistory.append(restored, local, id, journal.head(), 1, "PLAYER", "After restore.");
        assertEquals(2, continued.size());
        assertEquals(journal.entries().getFirst(), continued.entries().getFirst());

        resumed.saveDraft(id, 1, "Paths", "A path on four vertices has three edges.");
        String next = LessonBook.revision(resumed.store(), id);
        try (var work = open(restored, local, id, next)) {
            assertFalse(work.hasManuscript());
            work.restoreManuscript(resumed.draft(id).orElseThrow().body());
            assertEquals("A path on four vertices has three edges.", work.manuscript().orElseThrow());
        }
        assertEquals(continued, SubmissionHistory.read(restored, local, id));
        Path history = restored.resolve("research-workspaces/paper-" + id + "/history");
        try (var drafts = Files.list(history)) {
            var copies = drafts.toList();
            assertEquals(1, copies.size());
            assertEquals("Unsubmitted counting argument.", Files.readString(copies.getFirst()));
        }
        var unchanged = new Notebook(restored, profile, external);
        assertEquals(revision, LessonBook.revision(unchanged.store(), id));
        try (var work = open(restored, external, id, revision)) {
            assertEquals("Unsubmitted induction argument.", work.manuscript().orElseThrow());
        }
        assertEquals(otherJournal.entries(), SubmissionHistory.read(restored, external, id).entries());
        assertEquals(otherPreprint.entries(), SubmissionHistory.readPreprints(restored, external, id).entries());
        assertTrue(Files.notExists(home));
    }

    private static PaperWorkspace open(Path home, Path shelf, String id, String revision) throws Exception {
        return PaperWorkspace.author(home, shelf, id, revision, "Local test", "", () -> true, null);
    }
}
