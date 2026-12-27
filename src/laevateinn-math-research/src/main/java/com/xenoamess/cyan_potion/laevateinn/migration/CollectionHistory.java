package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Read-only checks for the game's own independent Git repositories. Never used on a legacy workspace. */
final class CollectionHistory {
    private static final String CONFIG = """
            [core]
            \trepositoryformatversion = 0
            \tbare = false
            \tfilemode = false
            \tlogallrefupdates = true
            \tautocrlf = false
            """;
    private static final Set<String> DIRECTORIES = Set.of(".git", ".git/objects", ".git/objects/pack",
            ".git/objects/info", ".git/logs", ".git/refs", ".git/info", ".git/branches");
    private static final Set<String> CONTROL = Set.of(".git/HEAD", ".git/index", ".git/config", ".git/COMMIT_EDITMSG",
            ".git/ORIG_HEAD", ".git/logs/HEAD", ".git/info/exclude", ".git/packed-refs",
            ".git/objects/info/commit-graph", ".git/objects/info/packs", ".git/objects/pack/multi-pack-index");
    private static final Pattern OBJECT = Pattern.compile(
            "\\.git/objects/(?:[0-9a-f]{2}/[0-9a-f]{38}|pack/pack-[0-9a-f]{40}\\.(?:idx|pack|rev|bitmap|mtimes))");
    private static final Pattern REF = Pattern.compile("\\.git/(?:logs/)?refs(?:/(?:heads|tags)(?:/[\\p{L}\\p{N}_.-]+)*|/stash)?");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)\\b(?:sk-[a-z\\d_-]{12,}|github_pat_|ghp_[a-z\\d]+|bearer\\s+[a-z\\d_.-]{8,})"
                    + "|-----BEGIN [A-Z ]*PRIVATE KEY|(?:token|authorization|api[_ -]?key|"
                    + "password|client[_ -]?secret|令牌|密钥|密码)[\"']?\\s*[:=]");

    private CollectionHistory() {}

    static void allow(String relative, boolean directory) throws IOException {
        require(!relative.endsWith(".lock"), BUSY);
        if (REF.matcher(relative).matches()) return;
        require(directory ? DIRECTORIES.contains(relative) || relative.matches("\\.git/objects/[0-9a-f]{2}")
                : CONTROL.contains(relative) || OBJECT.matcher(relative).matches(), HISTORY);
    }

    // Inspect both local bytes and inflated Git object contents, retaining only a short block overlap.
    static final class CredentialCheck {
        // Keep at least 512 characters as bytes. A read may split a UTF-8 character in a Chinese label.
        private static final int OVERLAP = 512 * 4;
        private byte[] previous = new byte[0];

        void accept(byte[] bytes, int length) throws IOException {
            byte[] block = Arrays.copyOf(previous, previous.length + length);
            System.arraycopy(bytes, 0, block, previous.length, length);
            String input = new String(block, UTF_8);
            require(!CREDENTIAL.matcher(input).find() && !ProfileRecords.contains(input), PRIVATE);
            previous = Arrays.copyOfRange(block, Math.max(0, block.length - OVERLAP), block.length);
        }
    }

    static int check(Path paper) throws IOException {
        var git = paper.resolve(".git");
        require(CONFIG.equals(new String(RecoveryFiles.read(git.resolve("config"), 1024), UTF_8)), HISTORY);
        run(paper, "fsck", "--full", "--strict", "--no-dangling");
        run(paper, "cat-file", "--batch", "--batch-all-objects", "--unordered");
        return run(paper, "status", "--porcelain=v1", "-z", "--no-renames", "--untracked-files=all");
    }

    private static int run(Path paper, String... args) throws IOException {
        var command = new ArrayList<>(List.of("git", "--no-optional-locks", "--no-replace-objects",
                "--git-dir=.git", "--work-tree=.", "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false",
                "-c", "gc.auto=0", "-c", "core.attributesFile=/dev/null", "-c", "core.excludesFile=/dev/null"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(paper.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_ATTR_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_ALLOW_PROTOCOL", "");
        env.put("GIT_NO_LAZY_FETCH", "1");
        env.put("GIT_OPTIONAL_LOCKS", "0");
        Process process;
        try {
            process = builder.start();
        } catch (IOException unavailable) {
            throw new Problem(HISTORY);
        }
        try {
            process.getOutputStream().close();
            var reader = new FutureTask<Integer>(() -> {
                try (var output = process.getInputStream()) {
                    int count = 0;
                    byte[] bytes = new byte[64 * 1024];
                    var scanner = new CredentialCheck();
                    for (int n; (n = output.read(bytes)) >= 0;) {
                        if (args[0].equals("cat-file")) scanner.accept(bytes, n);
                        if (args[0].equals("status")) {
                            for (int i = 0; i < n; i++) if (bytes[i] == 0) count++;
                        }
                    }
                    return count;
                }
            });
            Thread.startVirtualThread(reader);
            int result = reader.get(120, TimeUnit.SECONDS);
            require(process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0, HISTORY);
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Problem(BUSY);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof Problem problem) throw problem;
            throw new Problem(HISTORY);
        } catch (TimeoutException timeout) {
            throw new Problem(HISTORY);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
