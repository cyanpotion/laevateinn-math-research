package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperGitTest {
    private static final String SOLUTION = "lean/drafts/v001/Solution.lean";
    private static final byte[] PROOF = "example : True := by trivial\n".getBytes(UTF_8);
    @TempDir Path temp;

    @Test void aCleanScanDoesNotAuthorizeALinkedLooseBucketInTheNextWrite() throws Exception {
        Path root = Files.createDirectory(temp.resolve("paper"));
        var git = new PaperGit(root);
        git.init();
        var paths = List.of("note.tex");
        Path note = Files.writeString(root.resolve("note.tex"), "First draft");
        git.commit("First draft", paths);
        Path branch = root.resolve(".git/refs/heads/master");
        String original = Files.readString(branch);
        Path objects = root.resolve(".git/objects");
        Path bucket = null;
        for (int i = 0; i < 256; i++) {
            Path directory = objects.resolve("%02x".formatted(i));
            if (Files.notExists(directory)) bucket = Files.createDirectory(directory);
        }
        assertNotNull(bucket);
        git.checkClean(paths);

        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.delete(bucket);
        if (java.io.File.separatorChar == '\\') {
            var link = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    bucket.toString(), outside.toString()).start();
            assertEquals(0, link.waitFor());
        } else {
            Files.createSymbolicLink(bucket, outside);
        }
        try {
            assertThrows(IOException.class, () -> git.checkClean(paths));
            Files.writeString(note, "Second draft");
            assertThrows(IOException.class, () -> git.commit("Second draft", paths));
            assertEquals(original, Files.readString(branch));
            try (var files = Files.list(outside)) {
                assertTrue(files.findAny().isEmpty());
            }
        } finally {
            Files.delete(bucket);
        }
        git.commit("Second draft", paths);
        git.checkClean(paths);
        assertNotEquals(original, Files.readString(branch));
    }

    @ParameterizedTest @ValueSource(strings = {"paper", ".git", "objects"})
    void replacingADirectoryDuringEnumerationInvalidatesTheScan(String name) throws IOException {
        Path root = temp.resolve("paper");
        Path git = root.resolve(".git");
        Path objects = Files.createDirectories(git.resolve("objects"));
        Path bucket = Files.createDirectory(objects.resolve("0a"));
        var scan = new PaperStore.DirectoryScan(root, ".git/objects");
        scan.check(bucket);
        // Keep the listed directory itself when replacing its parent, and preserve the
        // timestamp when replacing the directory. A matching final pathname is insufficient.
        var time = Files.getLastModifiedTime(objects);
        Path replaced = name.equals("paper") ? root : name.equals(".git") ? git : objects;
        Path old = Files.move(replaced, temp.resolve("previous"));
        Files.createDirectory(replaced);
        if (replaced.equals(objects)) {
            Files.createDirectory(bucket);
            Files.setLastModifiedTime(objects, time);
        } else {
            String child = replaced.equals(root) ? ".git" : "objects";
            Files.move(old.resolve(child), replaced.resolve(child));
        }
        assertThrows(IOException.class, scan::close);
        try (var next = new PaperStore.DirectoryScan(root, ".git/objects")) {
            next.check(bucket);
        }
    }

    @Test void aDirectoryScanOnlyAcceptsExistingDirectChildrenOfItsOwnParent() throws IOException {
        Path root = temp.resolve("paper");
        Path objects = Files.createDirectories(root.resolve(".git/objects"));
        Path bucket = Files.createDirectory(objects.resolve("0a"));
        Path nested = Files.createDirectory(bucket.resolve("nested"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        assertThrows(IOException.class, () -> new PaperStore.DirectoryScan(root, "../outside"));
        assertThrows(IOException.class, () -> new PaperStore.DirectoryScan(root, objects.toString()));
        try (var scan = new PaperStore.DirectoryScan(root, ".git/objects")) {
            scan.check(bucket);
            for (Path invalid : List.of(outside, nested, objects.resolve("missing"), bucket.resolve(".."))) {
                assertThrows(IOException.class, () -> scan.check(invalid));
            }
        }
    }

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
