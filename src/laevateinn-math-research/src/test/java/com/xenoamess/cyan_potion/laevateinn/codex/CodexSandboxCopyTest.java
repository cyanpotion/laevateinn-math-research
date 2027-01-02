package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class CodexSandboxCopyTest {
    @TempDir Path root;

    @Test void onlyAnIdenticalNewSandboxCopyCanBeRemoved() throws Exception {
        var executable = Files.writeString(root.resolve("codex.exe"), "pinned");
        var home = Files.createDirectory(root.resolve("codex-home"));
        var helper = Files.createDirectories(home.resolve(".sandbox-bin")).resolve("codex.exe");
        var history = Files.writeString(home.resolve("history"), "keep");
        try (var copy = CodexSandboxCopy.watch(home, executable)) {
            assertNotNull(copy);
            Files.copy(executable, helper);
        }
        assertFalse(Files.exists(helper));
        assertEquals("keep", Files.readString(history));
        try (var copy = CodexSandboxCopy.watch(home, executable)) {
            assertNotNull(copy);
            Files.writeString(helper, "edited");
        }
        assertEquals("edited", Files.readString(helper));
        Files.writeString(helper, "pinned");
        assertNull(CodexSandboxCopy.watch(home, executable));
        assertEquals("pinned", Files.readString(helper));
        assertEquals("pinned", Files.readString(executable));
    }

    @Test void aReplacedExecutableOrReusedHandleCannotAuthorizeCleanup() throws Exception {
        var executable = Files.writeString(root.resolve("codex.exe"), "pinned");
        var home = Files.createDirectory(root.resolve("codex-home"));
        var helper = Files.createDirectories(home.resolve(".sandbox-bin")).resolve("codex.exe");
        var watch = CodexSandboxCopy.watch(home, executable);
        assertNotNull(watch);
        Files.move(executable, root.resolve("old.exe"));
        Files.writeString(executable, "pinned");
        Files.copy(executable, helper);
        watch.close();
        assertEquals("pinned", Files.readString(helper));
        Files.writeString(helper, "edited");
        watch.close();
        assertEquals("edited", Files.readString(helper));
    }
}
