package com.xenoamess.cyan_potion.laevateinn.lean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LeanInstallationSelectionTest {
    private static final LeanToolchains.Selection PIN = LeanToolchains.choose("v4.88.1");
    @TempDir Path home;

    private Path tools(String name) throws IOException {
        var root = home.resolve("toolchains").resolve(name);
        Files.createDirectories(root.resolve("lib/lean"));
        var bin = Files.createDirectories(root.resolve("bin"));
        for (String tool : List.of("lean", "lake", "leanexport", "leanchecker")) {
            Files.writeString(bin.resolve(tool + ".exe"), "synthetic");
        }
        if (File.separatorChar != '\\') assertTrue(Files.createFile(bin.resolve("lean")).toFile().setExecutable(true));
        return root;
    }

    private void checkSelection(Path expected) {
        var report = NativeLeanInventory.discover(home.resolve("papers/article"), PIN, PIN, home, "");
        assertEquals(NativeLeanInventory.Version.LABEL_MATCH, report.version());
        assertTrue(report.filesPresent());
        var selected = LeanToolchains.installed(home).stream()
                .filter(choice -> choice.version().equals(PIN.version())).findFirst().orElseThrow();
        assertEquals(expected, Path.of(selected.localRoot()));
        assertEquals(report, NativeLeanInventory.inspect(Path.of(selected.localRoot()), PIN.version()));
    }

    @Test void canonicalElanFolderWinsEvenIfAnAliasHasAConflictingPin() throws IOException {
        var alias = tools("leanprover--lean4---4.88.1");
        Files.writeString(alias.resolve("lean-toolchain"), "v4.88.1-rc1");
        checkSelection(tools("leanprover--lean4---v4.88.1"));
    }

    @Test void anInstalledExactAliasIsVisibleWhenTheCanonicalFolderIsAbsent() throws IOException {
        tools("leanprover--lean4---v4.88.1-rc1");
        checkSelection(tools("leanprover--lean4---4.88.1"));
    }

    @Test void anEmptyCanonicalFolderDoesNotMaskTheInstalledAlias() throws IOException {
        Files.createDirectories(home.resolve("toolchains/leanprover--lean4---v4.88.1"));
        checkSelection(tools("leanprover--lean4---4.88.1"));
    }

    @Test void aConflictingCanonicalInstallationIsNotSilentlyReplaced() throws IOException {
        var canonical = tools("leanprover--lean4---v4.88.1");
        Files.writeString(canonical.resolve("lean-toolchain"), "v4.88.1-rc1");
        tools("leanprover--lean4---4.88.1");
        var report = NativeLeanInventory.discover(home.resolve("papers/article"), PIN, PIN, home, "");
        assertEquals(NativeLeanInventory.Version.CONFLICT, report.version());
        assertEquals(canonical, Path.of(LeanToolchains.installed(home).getFirst().localRoot()));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsDiscoveryAndSelectionAgreeOnTheElanDirectoryPrefix() throws IOException {
        checkSelection(tools("LEANPROVER--LEAN4---v4.88.1"));
    }
}
