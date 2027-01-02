package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Windows Codex can stage a full 393 MiB executable in each private home, even for a denied read. */
final class CodexSandboxCopy implements AutoCloseable {
    private final Path executable;
    private final RecoveryFiles.Entry original;
    private final Path home;
    private final Object homeKey;
    private Path candidate;

    private CodexSandboxCopy(Path home, Path executable, Path candidate) throws IOException {
        this.home = home;
        this.homeKey = RecoveryFiles.fileKey(home);
        this.executable = executable;
        this.original = RecoveryFiles.inspect(executable);
        this.candidate = candidate;
    }

    /** Start before any sandbox use. Never claim an existing copy or follow an alias. */
    static CodexSandboxCopy watch(Path home, Path executable) {
        if (home == null || executable == null || !executable.endsWith("codex.exe")) return null;
        try {
            var candidate = home.resolve(".sandbox-bin/codex.exe");
            return Files.notExists(candidate, NOFOLLOW_LINKS) ? new CodexSandboxCopy(home, executable, candidate) : null;
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    /** Run once, after the process has stopped. Preserve unrelated files and all session history. */
    @Override public synchronized void close() {
        if (candidate == null) return;
        var copy = candidate;
        candidate = null;
        try {
            if (!homeKey.equals(RecoveryFiles.fileKey(home))) return;
            var staged = RecoveryFiles.inspect(copy);
            if (!staged.attributes().isRegularFile() || !original.attributes().isRegularFile()
                    || staged.key().equals(original.key()) || staged.attributes().size() != original.attributes().size())
                return;
            RecoveryFiles.verifyPath(executable, List.of(original));
            if (Files.mismatch(executable, copy) != -1) return;
            RecoveryFiles.verifyPath(executable, List.of(original));
            RecoveryFiles.verifyPath(copy, List.of(staged));
            Files.delete(copy);
        } catch (IOException | SecurityException unavailable) {
            // Many calls need no helper at all. Leave unknown, busy or changed files alone.
        }
    }
}
