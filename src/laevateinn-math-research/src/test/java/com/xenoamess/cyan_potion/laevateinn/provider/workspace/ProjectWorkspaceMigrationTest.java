package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.reproduce.ProjectFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class ProjectWorkspaceMigrationTest {
    private static final String ID = "b85fa2f9-3bc2-4155-ba77-13605b31e52a";
    @TempDir Path temp;
    private Path legacy;
    private Path parent;
    private Path destination;

    @BeforeEach void setup() throws IOException {
        legacy = Files.createDirectory(temp.resolve("paper-" + ID));
        parent = Files.createDirectories(temp.resolve("论文/private"));
        destination = parent.resolve("workspace");
    }

    private Path write(String name) throws IOException {
        Path file = legacy.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "合成资料 " + name);
    }

    @Test void copiesPrivateStateManuscriptAndEvidenceWithoutTransientFiles() throws IOException {
        var retained = Set.of(".workspace-state/revision", ".workspace-state/notes/local",
                ".workspace-state/submissions/" + ID + "/submission.pdf", "request.txt",
                "manuscript/main.tex", "previous/参考.md", "history/main-old.tex",
                "history/commands/step-4/run/output.log", "history/commands/step-4/run/exit.txt",
                "history/search/step-6/results.json", "lean/Solution.lean", "experiments/check.py",
                "patch-notes/0.old", "scripts/uv.lock", "refs/原件.pdf");
        var excluded = List.of(".author-tmp/build/out", "lean/.lake/build/test", ".cache/q",
                "tools/__pycache__/main.pyc", "manuscript/writing-883.tmp", "patch-8374/0.new",
                "patch-8374/1.old", ".workspace-state/preprints/" + ID + ".tmp", "scripts/.git/config");
        for (String name : retained) write(name);
        for (String name : excluded) write(name);
        Path lock = Files.createFile(legacy.resolve(".workspace-state/.paper.lock"));
        try (var channel = FileChannel.open(lock, WRITE); var held = channel.lock()) {
            ProjectWorkspaceMigration.importLegacy(legacy, destination, ID);
            assertTrue(held.isValid());
        }
        assertEquals(retained, ProjectFiles.scan(destination, name -> true).keySet());
        for (String name : retained) {
            assertFalse(Files.isSameFile(legacy.resolve(name), destination.resolve(name)), name);
            assertEquals(-1L, Files.mismatch(legacy.resolve(name), destination.resolve(name)), name);
        }
        for (String name : excluded) assertEquals("合成资料 " + name, Files.readString(legacy.resolve(name)));
        assertTrue(Files.exists(lock));
        assertEquals(List.of(destination), siblings());
    }

    @Test void anExistingWorkspaceIsNeverMergedOverOrReset() throws IOException {
        write("manuscript/main.tex");
        ProjectWorkspaceMigration.importLegacy(legacy, destination, ID);
        Path current = Files.writeString(destination.resolve("manuscript/main.tex"), "新版");
        write("history/late");
        write(".workspace-state/submissions/history.json");
        ProjectWorkspaceMigration.importLegacy(legacy, destination, ID);
        assertEquals("新版", Files.readString(current));
        assertTrue(Files.notExists(destination.resolve("history")));
        assertEquals(List.of(destination), siblings());
    }

    @Test void invalidBindingCannotPublishOrRemoveAnotherStagingDirectory() throws IOException {
        Path other = Files.createDirectory(parent.resolve(".workspace-import-prior"));
        Path keep = Files.writeString(other.resolve("keep"), "unchanged");
        Path history = write(".workspace-state/submissions/history.json");
        Path manuscript = write("manuscript/main.tex");
        assertThrows(IOException.class, () -> ProjectWorkspaceMigration.importLegacy(legacy, destination, ID));
        assertEquals(List.of(other), siblings());
        assertEquals("unchanged", Files.readString(keep));
        assertEquals("合成资料 .workspace-state/submissions/history.json", Files.readString(history));
        assertEquals("合成资料 manuscript/main.tex", Files.readString(manuscript));
    }

    @Test void evenAnExcludedCacheMayNotAliasAnOutsideFile() throws IOException {
        Path outside = Files.writeString(temp.resolve("outside"), "untouched");
        Path link = Files.createLink(Files.createDirectory(legacy.resolve(".cache")).resolve("item"), outside);
        assertThrows(IOException.class, () -> ProjectWorkspaceMigration.importLegacy(legacy, destination, ID));
        assertTrue(siblings().isEmpty());
        assertTrue(Files.isSameFile(link, outside));
        assertEquals("untouched", Files.readString(outside));
    }

    @Test void sourceOverlapAndConflictingDestinationsNeverModifyEitherSide() throws IOException {
        assertThrows(IOException.class, () ->
                ProjectWorkspaceMigration.importLegacy(legacy, legacy.resolve("nested"), ID));
        assertTrue(Files.notExists(legacy.resolve("nested")));
        Files.writeString(destination, "occupied");
        assertThrows(IOException.class, () -> ProjectWorkspaceMigration.importLegacy(legacy, destination, ID));
        assertEquals("occupied", Files.readString(destination));
        assertEquals(List.of(destination), siblings());
    }

    private List<Path> siblings() throws IOException {
        try (var files = Files.list(parent)) {
            return files.toList();
        }
    }
}
