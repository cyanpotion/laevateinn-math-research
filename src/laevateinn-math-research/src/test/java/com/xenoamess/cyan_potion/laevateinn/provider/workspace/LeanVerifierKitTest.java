package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class LeanVerifierKitTest {
    private static final Set<String> VERIFIER = Set.of("lean.exe", "leanchecker.exe", "leanexport.exe", "lake.exe",
            "libLake_shared.dll", "libInit_shared.dll", "libleanshared.dll", "libleanshared_1.dll",
            "libleanshared_2.dll", "libleanshared_3.dll");
    @TempDir Path temp;

    private Path installation() throws IOException {
        Path root = Files.createDirectory(temp.resolve("trusted installation"));
        Path bin = Files.createDirectory(root.resolve("bin"));
        for (String name : VERIFIER) Files.writeString(bin.resolve(name), "MZ synthetic " + name);
        Path lib = Files.createDirectories(root.resolve("lib/lean"));
        Files.createDirectory(lib.resolve("Init"));
        for (String name : List.of("Init", "Init/Prelude"))
            for (String suffix : List.of(".olean", ".olean.server", ".olean.private", ".ir"))
                Files.writeString(lib.resolve(name + suffix), "olean\004\0014.37.1\0" + name + suffix);
        return root;
    }

    @Test void verifierCopiesOnlyItsExecutablesLibrariesAndMatchingModules() throws Exception {
        var source = installation();
        for (String other : List.of("comparator.json", "Challenge.olean", "bin/extra.dll", "bin/elan.toml",
                "lib/lean/Init/Local.ir", "lib/lean/Init/Prelude.lean"))
            Files.writeString(source.resolve(other), "unrelated");
        var work = Files.createDirectory(temp.resolve("verifier"));
        LeanWorkspaceKit.installVerifier(work, source);
        var tools = work.resolve("tools");
        try (var files = Files.list(tools.resolve("bin"))) {
            assertEquals(VERIFIER, files.map(path -> path.getFileName().toString()).collect(Collectors.toSet()));
        }
        try (var files = Files.walk(tools)) {
            var copies = files.filter(Files::isRegularFile).toList();
            assertEquals(VERIFIER.size() + 8, copies.size());
            for (var copy : copies) {
                Path original = source.resolve(tools.relativize(copy));
                assertFalse(Files.isSameFile(original, copy));
                assertEquals(-1L, Files.mismatch(original, copy));
            }
        }
        Files.writeString(tools.resolve("bin/lake.exe"), "changed");
        assertEquals("MZ synthetic lake.exe", Files.readString(source.resolve("bin/lake.exe")));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, source));
        assertEquals("changed", Files.readString(tools.resolve("bin/lake.exe")));
    }

    @Test void missingVerifierToolsOrLinkedProgramsLeaveNoPartialInstall() throws Exception {
        var source = installation();
        var work = Files.createDirectory(temp.resolve("verifier"));
        Path checker = source.resolve("bin/leanchecker.exe");
        Files.delete(checker);
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, source));
        assertTrue(Files.notExists(work.resolve("tools")));
        Files.createLink(checker, source.resolve("bin/leanexport.exe"));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, source));
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @Test void aDifferentVersionOfModuleCodeCannotAccompanyTheCompiledInterface() throws Exception {
        var source = installation();
        var work = Files.createDirectory(temp.resolve("verifier"));
        Files.writeString(source.resolve("lib/lean/Init/Prelude.ir"), "olean\004\0014.37.0\0old");
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, source));
        assertTrue(Files.notExists(work.resolve("tools")));
    }
}
