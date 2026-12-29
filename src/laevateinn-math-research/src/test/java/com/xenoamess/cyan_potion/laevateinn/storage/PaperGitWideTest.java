package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperGitWideTest {
    @TempDir Path root;

    // Each ASCII entry occupies exactly width bytes in Git's "H <path>\n" output.
    private String proofs(int count, int width) throws IOException {
        Files.createDirectory(root.resolve("lean"));
        String last = null;
        for (int i = 0; i < count; i++) {
            String prefix = String.format(Locale.ROOT, "lean/%03d-", i);
            last = prefix + "x".repeat(width - prefix.length() - ".lean".length() - 3) + ".lean";
            Files.writeString(root.resolve(last), "draft");
        }
        return last;
    }

    @ParameterizedTest @ValueSource(strings = {"assume-unchanged", "skip-worktree"})
    void hiddenEditInTheLastEntryIsRejectedEvenWhenStatusLooksClean(String flag) throws Exception {
        var git = new PaperGit(root);
        git.init();
        String last = proofs(96, 96);
        var paths = List.of("lean");
        git.commit("Proofs", paths);
        git.checkClean(paths);
        command("update-index", "--" + flag, last);
        Files.writeString(root.resolve(last), "local edit");
        assertEquals("", command("status", "--porcelain", "--", "lean"));
        assertTrue(command("ls-files", "-v", "--", "lean").indexOf(last) > 4096);
        var error = assertThrows(IOException.class, () -> git.checkClean(paths));
        assertTrue(error.getMessage().contains("索引标记"), error.getMessage());
        assertEquals("local edit", Files.readString(root.resolve(last)));
    }

    @ParameterizedTest @ValueSource(ints = {44, 96})
    void missingReadOnlyHistoryMarkerAcrossOrBeyondThePrefixBlocksTheBatch(int count) throws IOException {
        var git = new PaperGit(root);
        git.init();
        proofs(count, 93); // 44 * 93 puts the beginning of the marker at byte offset 4092.
        Path history = root.resolve(PaperStore.HISTORY_INDEX);
        Files.createDirectories(history.getParent());
        Files.writeString(history, "{}");
        git.commit("Imported history", List.of("lean", PaperStore.HISTORY_INDEX));
        var paths = List.of("lean");
        git.checkClean(paths);
        Files.delete(history);
        var error = assertThrows(IOException.class, () -> git.checkClean(paths));
        assertTrue(error.getMessage().contains("旧项目历史清单缺失"), error.getMessage());
        assertTrue(Files.notExists(history));
    }

    @Test void truncationBetweenACleanFlagAndItsSpaceCannotInventAHiddenEdit() throws IOException {
        var git = new PaperGit(root);
        git.init();
        proofs(40, 105); // 39 * 105 = 4095 bytes before the final H.
        var paths = List.of("lean");
        git.commit("Clean proofs", paths);
        git.checkClean(paths);
    }

    @Test void aLongerFilenameIsNotTheReadOnlyHistoryMarker() throws IOException {
        var git = new PaperGit(root);
        git.init();
        proofs(38, 107);
        assertEquals(4096, 38 * 107 + ("H " + PaperStore.HISTORY_INDEX).length());
        Path backup = root.resolve(PaperStore.HISTORY_INDEX + ".bak");
        Files.createDirectories(backup.getParent());
        Files.writeString(backup, "{}");
        var paths = List.of("lean", "research/legacy");
        git.commit("Proofs and backup", paths);
        git.checkClean(paths);
    }

    private String command(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "core.hooksPath=/dev/null"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String result = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), result);
        return result;
    }
}
