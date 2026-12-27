package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class CollectionGitTransferTest {
    @TempDir Path root;

    @Test void disconnectedCopyKeepsEachHistoryAndStagingAreaIndependent() throws Exception {
        Path profile = root.resolve("玩家");
        Path source = root.resolve("原始 论文");
        Path target = root.resolve("新库 Læ");
        var book = new Notebook(root, profile, source);
        var trees = book.start(book.topics().add("Trees", "How many edges?").id(), "stable");
        book.saveDraft(trees.id(), 0, "Trees", "Trees are acyclic.");
        git(trees.directory(), "tag", "first-draft");
        book.saveDraft(trees.id(), 1, "Trees", "Trees are connected and acyclic.");
        String treeHistory = git(trees.directory(), "rev-list", "HEAD");
        String first = book.store().readVersion(trees.id(), 1);
        String second = book.store().readVersion(trees.id(), 2);

        var paths = book.start(book.topics().add("Paths", "How many endpoints?").id(), "stable");
        book.saveDraft(paths.id(), 0, "Paths", "A path has two endpoints.");
        String pathHistory = git(paths.directory(), "rev-list", "HEAD");
        Path note = Files.writeString(paths.directory().resolve("review.md"), "Staged comment.");
        git(paths.directory(), "add", "--", "review.md");
        Files.writeString(note, "Later work in progress.");

        var copy = CollectionMigration.preview(source, target, profile).copy();
        assertEquals(target, copy.verifyForSwitch());
        Path offline = Files.move(source, root.resolve("原库离线"));
        var moved = new Notebook(root, profile, target);
        Path movedTrees = moved.store().open(trees.id()).directory();
        Path movedPaths = moved.store().open(paths.id()).directory();
        assertEquals(treeHistory, git(movedTrees, "rev-list", "HEAD"));
        assertEquals(first, git(movedTrees, "cat-file", "blob", "first-draft:manuscript/main.tex"));
        assertEquals(second, git(movedTrees, "cat-file", "blob", "HEAD:manuscript/main.tex"));

        var blocked = assertThrows(IOException.class,
                () -> moved.saveDraft(paths.id(), 1, "Paths", "An unrelated edit."));
        assertTrue(blocked.getMessage().contains("暂存"), blocked.getMessage());
        moved.saveDraft(trees.id(), 2, "Trees", "A tree on n vertices has n minus one edges.");
        var reopened = new Notebook(root, profile, target);
        assertEquals(treeHistory, git(movedTrees, "rev-list", "HEAD^"));
        assertEquals(reopened.store().readVersion(trees.id(), 3),
                git(movedTrees, "cat-file", "blob", "HEAD:editions/v003/main.tex"));
        assertEquals("", git(movedTrees, "status", "--porcelain"));
        for (Path repo : List.of(movedPaths, offline.resolve(paths.directory().getFileName()))) {
            assertEquals(pathHistory, git(repo, "rev-list", "HEAD"));
            assertEquals("AM review.md", git(repo, "status", "--porcelain").strip());
            assertEquals("Staged comment.", git(repo, "cat-file", "blob", ":review.md"));
            assertEquals("Later work in progress.", Files.readString(repo.resolve("review.md")));
        }
        Path oldTrees = offline.resolve(trees.directory().getFileName());
        assertEquals(treeHistory, git(oldTrees, "rev-list", "HEAD"));
        assertEquals("", git(oldTrees, "status", "--porcelain"));
        assertTrue(Files.notExists(source));
    }

    private String git(Path repo, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "--no-optional-locks", "--git-dir=.git", "--work-tree=.",
                "-c", "core.hooksPath=/dev/null", "-c", "core.longpaths=true"));
        command.addAll(List.of(args));
        Path output = root.resolve("git-output");
        var builder = new ProcessBuilder(command).directory(repo.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), command::toString);
            String text = Files.readString(output);
            assertEquals(0, process.exitValue(), text);
            return text;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
