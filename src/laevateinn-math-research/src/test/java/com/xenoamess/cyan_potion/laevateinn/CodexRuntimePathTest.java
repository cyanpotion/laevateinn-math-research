package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CodexRuntimePathTest {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String BINARY = WINDOWS ? "codex.exe" : "codex";
    private static final String VERSION = CodexAppServer.REQUIRED_VERSION;
    @TempDir Path root;

    @Test void externalBinaryLinkedIntoPinnedDirectoryIsNotAnIndependentInstall() throws IOException {
        var runtime = new CodexRuntime(root);
        Path external = Files.writeString(Files.createDirectories(root.resolve("other/bin")).resolve(BINARY), "fixture");
        Path bin = Files.createDirectories(root.resolve("runtime/codex/" + VERSION + "/bin"));
        Path file = Files.createLink(bin.resolve(BINARY), external);
        assertFalse(runtime.installed());
        assertThrows(IOException.class, runtime::verified);
        Files.delete(file);
        Files.copy(external, file);
        assertTrue(runtime.installed());
        assertThrows(IOException.class, runtime::verified);
        assertEquals("fixture", Files.readString(external));
    }

    @Test void redirectedVersionDirectoryCannotMakeAPrereleaseLookInstalled() throws Exception {
        var runtime = new CodexRuntime(root);
        Path base = Files.createDirectories(root.resolve("runtime/codex"));
        Path prerelease = Files.createDirectory(base.resolve("preview"));
        Files.writeString(Files.createDirectory(prerelease.resolve("bin")).resolve(BINARY), "fixture");
        Path redirect = base.resolve(VERSION);
        if (WINDOWS) {
            var command = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", VERSION, "preview");
            assertEquals(0, command.directory(base.toFile()).start().waitFor());
        } else {
            Files.createSymbolicLink(redirect, prerelease);
        }
        try {
            assertTrue(Files.isSameFile(redirect, prerelease));
            assertFalse(runtime.installed());
            assertThrows(IOException.class, runtime::verified);
        } finally {
            Files.delete(redirect);
        }
    }
}
