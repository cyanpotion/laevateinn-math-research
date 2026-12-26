package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperGitTest {
    private static final String SOLUTION = "lean/drafts/v001/Solution.lean";
    private static final byte[] PROOF = "example : True := by trivial\n".getBytes(UTF_8);
    @TempDir Path temp;

    @Test
    void savesNestedProofWithoutAddingNeighboursOrRestoringAnExternalDeletion() throws IOException {
        var store = new PaperStore(temp);
        Path root = store.create("p", "First proof").directory();
        Path notes = Files.createDirectory(root.resolve("lean")).resolve("notes.lean");
        Files.writeString(notes, "private work");
        store.saveEvidence("p", SOLUTION, PROOF);
        Path solution = root.resolve(SOLUTION);
        assertArrayEquals(PROOF, Files.readAllBytes(solution));
        var git = new PaperGit(root);
        git.checkClean(List.of(SOLUTION));
        assertEquals("private work", Files.readString(notes));
        assertThrows(IOException.class, () -> git.checkClean(List.of("lean/notes.lean")));

        Files.delete(solution);
        Files.delete(solution.getParent());
        Files.delete(solution.getParent().getParent());
        assertThrows(IOException.class, () -> store.saveEvidence("p", SOLUTION, PROOF));
        assertFalse(Files.exists(solution.getParent()));
    }

    @Test
    void existingUntrackedIgnoredOrEditedProofCannotBeOverwritten() throws IOException {
        var store = new PaperStore(temp);
        Path root = store.create("p", "External proof").directory();
        Path solution = root.resolve(SOLUTION);
        Files.createDirectories(solution.getParent());
        Files.writeString(solution, "player draft");
        assertThrows(IOException.class, () -> store.saveEvidence("p", SOLUTION, PROOF));
        assertEquals("player draft", Files.readString(solution));

        Path exclude = Files.createDirectories(root.resolve(".git/info")).resolve("exclude");
        Files.writeString(exclude, "/" + SOLUTION + "\n");
        assertThrows(IOException.class, () -> store.saveEvidence("p", SOLUTION, PROOF));
        assertEquals("player draft", Files.readString(solution));

        Files.delete(exclude);
        Files.delete(solution);
        store.saveEvidence("p", SOLUTION, PROOF);
        Files.writeString(solution, "external edits");
        assertThrows(IOException.class, () -> store.saveEvidence("p", SOLUTION, PROOF));
        assertEquals("external edits", Files.readString(solution));
    }
}
