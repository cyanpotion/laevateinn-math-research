package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

final class CollectionIntegrityTest {
    @TempDir Path root;
    private Path sourcePaper, target, copiedPaper;
    private CollectionMigration.Preview preview;

    @BeforeEach void previewPaper() throws IOException {
        var profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "stable");
        book.saveDraft(paper.id(), "Trees", "Every tree is connected.");
        sourcePaper = paper.directory();
        target = root.resolve("copy");
        copiedPaper = target.resolve(sourcePaper.getFileName());
        preview = CollectionMigration.preview(book.collection(), target, profile);
    }

    @Test void writerOnCopyBlocksSwitchAndSameSizeRefDamageRemainsVisibleAfterUnlock() throws IOException {
        var copy = preview.copy();
        Path writer = copiedPaper.resolve(".local/writer.lock");
        Path ref = copiedPaper.resolve(".git/refs/heads/master");
        String original = Files.readString(ref);
        String damaged = (original.startsWith("0") ? "1" : "0") + original.substring(1);
        try (var channel = FileChannel.open(writer, CREATE_NEW, WRITE); var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertEquals(CollectionMigration.BUSY, assertThrows(IOException.class, copy::verifyForSwitch).getMessage());
            Files.writeString(ref, damaged);
        }
        Files.delete(writer);
        assertEquals(CollectionMigration.CHANGED, assertThrows(IOException.class, copy::verifyForSwitch).getMessage());
        assertEquals(damaged, Files.readString(ref));
        assertEquals(original, Files.readString(sourcePaper.resolve(".git/refs/heads/master")));
        Files.writeString(ref, original);
        assertEquals(target, copy.verifyForSwitch());
    }

    private Path renameCase(Path path, String name) throws IOException {
        // Use two moves so even a case-insensitive file system performs the rename.
        Path renamed = Files.move(Files.move(path, root.resolve("temporary")), path.resolveSibling(name));
        assertEquals(name, renamed.toRealPath().getFileName().toString());
        return renamed;
    }

    @Test void changingOnlyTheCaseOfASourceFileInvalidatesThePreview() throws IOException {
        renameCase(sourcePaper.resolve("manuscript/main.tex"), "Main.tex");
        assertTrue(assertThrows(IOException.class, preview::copy).getMessage().startsWith(CollectionMigration.CHANGED));
        assertFalse(Files.exists(target));
    }

    @Test void changingOnlyTheCaseOfACopiedDirectoryInvalidatesTheSwitch() throws IOException {
        var copy = preview.copy();
        Path renamed = renameCase(copiedPaper.resolve("manuscript"), "Manuscript");
        assertEquals(CollectionMigration.CHANGED, assertThrows(IOException.class, copy::verifyForSwitch).getMessage());
        assertEquals(Files.readString(sourcePaper.resolve("manuscript/main.tex")),
                Files.readString(renamed.resolve("main.tex")));
    }
}
