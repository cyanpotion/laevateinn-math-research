package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class GitWriteRecovery70Test {
    @Test void interruptedEvidenceInvalidatesAnEarlierCopyAndBlocksMigrationUntilRecovery(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("player");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "Which vertices are leaves?").id(), "stable");
        String id = paper.id();
        book.saveDraft(id, 0, "Trees", "Trees are connected.");
        String name = "research/notes.txt";
        byte[] previous = "first observation".getBytes(UTF_8);
        byte[] candidate = "second observation".getBytes(UTF_8);
        book.store().saveEvidence(id, name, previous);

        Path source = book.collection();
        Path oldCopy = home.resolve("before");
        var verified = CollectionMigration.preview(source, oldCopy, profile).copy();
        assertEquals(oldCopy, verified.verifyForSwitch(source));
        Path target = home.resolve("after");
        Path root = paper.directory();
        Path ref = root.resolve(".git/refs/heads/master");
        Path index = root.resolve(".git/index");
        String tip = Files.readString(ref).strip();
        byte[] cleanIndex = Files.readAllBytes(index);
        Path lock = Files.createFile(ref.resolveSibling("master.lock"));
        try {
            assertThrows(IOException.class, () -> book.store().saveEvidence(id, name, Optional.of(previous), candidate));
        } finally {
            Files.delete(lock);
        }

        var reopened = new PaperStore(source);
        Path marker = root.resolve(".local/evidence-pending.json");
        byte[] reservation = Files.readAllBytes(marker);
        byte[] staged = Files.readAllBytes(index);
        var report = CollectionRecovery.inspectPassive(source);
        assertTrue(report.findings().stream().anyMatch(f -> f.issue() == CollectionRecovery.Issue.UNFINISHED_EVIDENCE));
        assertArrayEquals(previous, reopened.readEvidence(id, name).orElseThrow());
        assertThrows(IOException.class, () -> reopened.readCommittedEvidence(id, name));
        assertThrows(IOException.class, () -> verified.verifyForSwitch(source));
        assertThrows(IOException.class, () -> CollectionMigration.preview(source, target, profile));
        assertTrue(Files.notExists(target));
        assertEquals(tip, Files.readString(ref).strip());
        assertArrayEquals(staged, Files.readAllBytes(index));
        assertArrayEquals(reservation, Files.readAllBytes(marker));
        assertArrayEquals(previous, Files.readAllBytes(root.resolve(".local/evidence-prior")));
        assertArrayEquals(candidate, Files.readAllBytes(root.resolve(name)));

        // Simulate explicit recovery in the disposable repository. A clean index alone cannot
        // clear the outstanding reservation or authorize migration.
        Path saved = Files.move(root.resolve(name), home.resolve("saved-candidate"));
        Files.write(root.resolve(name), previous);
        Files.write(index, cleanIndex);
        assertThrows(IOException.class, () -> CollectionMigration.preview(source, target, profile));
        assertArrayEquals(reservation, Files.readAllBytes(marker));
        reopened.saveEvidence(id, name, Optional.of(previous), Files.readAllBytes(saved));
        assertTrue(Files.notExists(marker));
        assertTrue(Files.notExists(root.resolve(".local/evidence-prior")));
        String next = Files.readString(ref).strip();
        assertNotEquals(tip, next);
        assertTrue(Files.readAllLines(root.resolve(".git/logs/refs/heads/master")).getLast()
                .startsWith(tip + " " + next + " "));
        var copy = CollectionMigration.preview(source, target, profile).copy();
        var migrated = new PaperStore(copy.verifyForSwitch(source));
        assertArrayEquals(candidate, migrated.readCommittedEvidence(id, name).orElseThrow());
        assertArrayEquals(previous, new PaperStore(oldCopy).readCommittedEvidence(id, name).orElseThrow());
        assertThrows(IOException.class, () -> verified.verifyForSwitch(source));
    }
}
