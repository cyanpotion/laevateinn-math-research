package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
    void realGitFailuresRetainTheirDiagnosticsAndNeverRepeatACommit() throws IOException {
        var git = new PaperGit(temp);
        git.init();
        var paths = List.of("note.tex");
        Files.writeString(temp.resolve("note.tex"), "First draft");
        Path branch = temp.resolve(".git/refs/heads/master");
        Path lock = Files.createFile(branch.resolveSibling("master.lock"));
        var blocked = assertThrows(IOException.class, () -> git.commit("First draft", paths));
        assertTrue(blocked.getMessage().contains("master.lock"), blocked.getMessage());
        assertFalse(Files.exists(branch));
        Files.delete(lock);

        git.commit("First draft", paths);
        git.checkClean(paths);
        String tip = Files.readString(branch);
        // A no-op commit generally explains the failure on stdout instead of stderr.
        var unchanged = assertThrows(IOException.class, () -> git.commit("No changes", paths));
        assertTrue(unchanged.getCause().getMessage().matches("(?s)本地 Git 操作失败 .+"), unchanged.getMessage());
        assertEquals(tip, Files.readString(branch));
        assertEquals(1, Files.readAllLines(temp.resolve(".git/logs/HEAD")).size());
    }

    @Test
    void verboseStatusAndIgnoredPathErrorsDrainBeyondTheDiagnosticLimit() throws IOException {
        var git = new PaperGit(temp);
        git.init();
        Path notes = Files.createDirectory(temp.resolve("notes"));
        var paths = new ArrayList<String>();
        for (int i = 0; i < 120; i++) {
            String name = "draft-" + i + "-" + "x".repeat(90) + ".tex";
            Files.createFile(notes.resolve(name));
            paths.add("notes/" + name);
        }
        var dirty = assertThrows(IOException.class, () -> git.checkClean(List.of("notes")));
        assertTrue(dirty.getMessage().contains("目标文件有外部修改"), dirty.getMessage());
        Files.writeString(Files.createDirectories(temp.resolve(".git/info")).resolve("exclude"), "/notes/*.tex\n");
        var rejected = assertThrows(IOException.class, () -> git.commit("Ignored files", paths));
        String detail = rejected.getCause().getMessage();
        assertTrue(detail.contains("draft-"), detail);
        assertTrue(detail.getBytes(UTF_8).length <= "本地 Git 操作失败 ".getBytes(UTF_8).length + 4096);
        assertFalse(Files.exists(temp.resolve(".git/refs/heads/master")));
    }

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
