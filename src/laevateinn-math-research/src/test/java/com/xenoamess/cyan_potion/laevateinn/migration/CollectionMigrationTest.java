package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

final class CollectionMigrationTest {
    @TempDir Path root;
    private Path source, target, profile, paper;
    private Notebook book;
    private String id;

    private void setup() throws IOException {
        source = root.resolve("researches");
        target = root.resolve("新副本");
        profile = root.resolve("player");
        book = new Notebook(root, profile);
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has no cycles.");
        paper = book.store().open(id).directory();
        Files.writeString(profile.resolve("collection.txt"), source.toString());
    }

    private CollectionMigration.Preview preview() throws IOException {
        return CollectionMigration.preview(source, target, profile);
    }

    @Test void copiesWorkingChangesUntrackedNotesAllEditionsImportAndIndependentHistory() throws Exception {
        setup();
        book.saveDraft(id, "Trees", "Every tree is connected.");
        var imported = book.importPdf(Files.write(root.resolve("sample.pdf"), PaperPdf.draft("Notes", "Example")));
        Files.writeString(paper.resolve("manuscript/main.tex"), "Uncommitted");
        Files.writeString(paper.resolve("review.md"), "Review");
        Files.writeString(Files.createDirectory(paper.resolve("private")).resolve("note.txt"), "Personal note");
        Path head = paper.resolve(".git/refs/heads/master");
        String revision = Files.readString(head);
        var plan = preview();
        assertFalse(Files.exists(target));
        assertTrue(plan.report().contains("2 篇，3 版"), plan.report());
        assertTrue(plan.report().contains("未跟踪的文件 2 项"), plan.report());
        var copy = plan.copy();
        assertThrows(IOException.class, plan::copy);
        assertEquals(target, copy.verifyForSwitch());
        assertEquals(source.toString(), Files.readString(profile.resolve("collection.txt")));
        var restored = new Notebook(root, profile, target);
        var folder = restored.store().open(id).directory();
        assertEquals(2, restored.store().open(id).versions().size());
        assertEquals(book.run(id), restored.run(id));
        assertEquals(Notebook.Kind.IMPORTED, restored.kind(imported.id()));
        assertEquals(revision, Files.readString(folder.resolve(".git/refs/heads/master")));
        assertEquals("Uncommitted", Files.readString(folder.resolve("manuscript/main.tex")));
        assertEquals("Review", Files.readString(folder.resolve("review.md")));
        assertEquals("Personal note", Files.readString(folder.resolve("private/note.txt")));
        assertFalse(Files.exists(target.resolve("collection.txt")));
        assertFalse(Files.exists(target.resolve("player")));
        Files.writeString(folder.resolve("review.md"), "Edited");
        assertThrows(IOException.class, copy::verifyForSwitch);
        assertEquals("Review", Files.readString(paper.resolve("review.md")));
        assertEquals(revision, Files.readString(head));
    }

    @Test void rejectsDeviceStemsInCollectionEntriesWithoutOpeningTheDevice() throws IOException {
        for (String name : List.of("CoM¹.tex", "LPT²", "lpt³.pdf", "nul .proof.tex", "ConIn$.txt",
                "conout$", "CLOCK$.txt", "COM0", "aux.tex")) {
            assertThrows(IOException.class, () -> CollectionFiles.name(name), name);
        }
        for (String name : List.of("COM10.tex", "COM1a.tex", "LPT20", ".git", "中文 æ.tex")) {
            CollectionFiles.name(name);
        }
    }

    @Test void invalidAndOccupiedDestinationsAreRejectedBeforeCreatingAnyDirectory() throws Exception {
        setup();
        Path other = Files.createDirectory(root.resolve("other"));
        for (Path invalid : List.of(Path.of("relative"), source, source.resolve("inside"), profile.resolve("target"),
                other, other.resolve("../target"), other.resolve("CON"), other.resolve(".git"), root.resolve("missing/new"))) {
            assertThrows(IOException.class, () -> CollectionMigration.preview(source, invalid, profile));
        }
        assertThrows(IOException.class, () -> CollectionMigration.preview(source, target, paper));
        assertFalse(Files.exists(root.resolve("missing")));
        var checked = preview();
        Files.createDirectory(target);
        Files.writeString(target.resolve("keep"), "unchanged");
        assertThrows(IOException.class, checked::copy);
        assertEquals("unchanged", Files.readString(target.resolve("keep")));
    }

    @Test void activeWriterChangedGitAndHardLinksCannotPass() throws Exception {
        setup();
        try (var channel = FileChannel.open(paper.resolve(".local/writer.lock"), WRITE); var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertTrue(assertThrows(IOException.class, this::preview).getMessage().contains("正在保存"));
        }
        Path outside = Files.writeString(root.resolve("keep.txt"), "outside");
        Path alias = Files.createLink(paper.resolve("linked.txt"), outside);
        assertThrows(IOException.class, this::preview);
        Files.delete(alias);
        assertEquals("outside", Files.readString(outside));
        Files.writeString(paper.resolve(".git/refs/heads/master"), "f".repeat(40) + "\n");
        assertTrue(assertThrows(IOException.class, this::preview).getMessage().contains("Git"));
        assertFalse(Files.exists(target));
    }

    @Test void aLaterEditInvalidatesThePreviewAndAnEarlierCopyBeforeActivation() throws Exception {
        setup();
        var stale = preview();
        Path note = Files.writeString(paper.resolve("extra.md"), "later edit");
        assertThrows(IOException.class, stale::copy);
        assertFalse(Files.exists(target));
        var checked = preview().copy();
        Files.writeString(note, "again");
        assertThrows(IOException.class, checked::verifyForSwitch);
        assertEquals(source.toString(), Files.readString(profile.resolve("collection.txt")));
    }

    @Test void rejectNestedAccountsCredentialBytesAndAnOldCredentialOnlyInGitHistory() throws Exception {
        setup();
        Path profileCopy = Files.createDirectory(paper.resolve("accounts"));
        assertTrue(assertThrows(IOException.class, this::preview).getMessage().contains("账号"));
        Files.delete(profileCopy);
        Path leaked = Files.writeString(paper.resolve("note.txt"), "x".repeat(65530) + "api_key=synthetic");
        var failure = assertThrows(IOException.class, this::preview);
        assertTrue(failure.getMessage().contains("令牌"));
        assertFalse(failure.getMessage().contains("synthetic"));
        Files.delete(leaked);
        book.store().saveEvidence(id, "research/test.txt", "access_token=synthetic".getBytes());
        book.store().saveEvidence(id, "research/test.txt", "fixed".getBytes());
        assertTrue(assertThrows(IOException.class, this::preview).getMessage().contains("令牌"));
        assertFalse(Files.exists(target));
    }

    @Test void externalGitDirectivesAndMismatchedEditionsStopBeforeAnyCopy() throws Exception {
        setup();
        Path config = paper.resolve(".git/config");
        String previous = Files.readString(config);
        Files.writeString(config, previous + "\n[include]\npath = ../external\n");
        assertThrows(IOException.class, this::preview);
        Files.writeString(config, previous);
        Files.writeString(paper.resolve("editions/v001/main.tex"), "changed");
        assertThrows(IOException.class, this::preview);
        assertFalse(Files.exists(target));
    }
}
