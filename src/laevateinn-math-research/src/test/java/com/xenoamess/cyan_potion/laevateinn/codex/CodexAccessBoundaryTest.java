package com.xenoamess.cyan_potion.laevateinn.codex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Inspect launch descriptions only. The placeholder executable is an empty file. */
final class CodexAccessBoundaryTest {
    @TempDir Path root;
    private Path executable, state;

    @BeforeEach void prepare() throws IOException {
        executable = Files.createFile(root.resolve("codex.exe"));
        assertTrue(executable.toFile().setExecutable(true));
        state = Files.createDirectory(root.resolve("request")).toRealPath();
    }

    @Test void serverAndVersionCheckConfineAllProfileAndTemporaryPathsToTheRequest() throws IOException {
        var server = CodexProcess.prepare(executable, state, "synthetic-grant");
        var probe = CodexProcess.diagnosticCommand(server, "--version");
        for (var process : List.of(server, probe)) {
            var env = process.environment();
            var allowed = new HashSet<>(List.of("CODEX_HOME", "NO_PROXY"));
            if (env.containsKey("SystemRoot")) allowed.add("SystemRoot");
            if (process == server) allowed.add("ACCESS_TOKEN");
            for (String name : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME")) {
                allowed.add(name);
                assertTrue(state.resolve("profile").toString().equals(env.get(name)), name);
            }
            for (String name : List.of("TEMP", "TMP", "TMPDIR")) {
                allowed.add(name);
                assertTrue(state.resolve("tmp").toString().equals(env.get(name)), name);
            }
            // A new inherited credential must fail this test without logging any environment values.
            assertEquals(allowed, env.keySet());
        }
    }

    @Test void refusesRedirectedProbeParentBeforeCreatingAnyExternalState() throws Exception {
        Path external = Files.createDirectory(root.resolve("personal"));
        Path probes = state.resolve("probes");
        if (java.io.File.separatorChar == '\\') {
            var command = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", "request\\probes", "personal");
            assertEquals(0, command.directory(root.toFile()).start().waitFor());
        } else {
            Files.createSymbolicLink(probes, external);
        }
        try {
            assertTrue(Files.isSameFile(probes, external));
            assertThrows(IOException.class, () -> CodexProcess.prepare(executable,
                    probes.resolve("new-request"), "synthetic-grant"));
            try (var files = Files.list(external)) {
                assertTrue(files.findAny().isEmpty());
            }
        } finally {
            Files.delete(probes);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"auth.json", "AGENTS.md", "AGENTS.override.md", "hooks.json"})
    void refusesExistingLoginInstructionsOrHooksWithoutModifyingThem(String name) throws IOException {
        var file = Files.createDirectory(state.resolve("codex-home")).resolve(name);
        String marker = "synthetic-private-profile";
        Files.writeString(file, marker);
        var failure = assertThrows(IOException.class,
                () -> CodexProcess.prepare(executable, state, "synthetic-grant"));
        assertFalse(failure.getMessage().contains(marker));
        assertEquals(marker, Files.readString(file));
    }
}
