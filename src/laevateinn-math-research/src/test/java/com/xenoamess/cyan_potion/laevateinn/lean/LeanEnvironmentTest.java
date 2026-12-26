package com.xenoamess.cyan_potion.laevateinn.lean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LeanEnvironmentTest {
    @TempDir Path root;

    private LeanEnvironment inventory() throws IOException {
        return LeanEnvironment.inspect(root, LeanToolchains.local("4.10.0", root.resolve("compiler")));
    }

    private void write(String relative, String text) throws IOException {
        var file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    @Test void installationCannotClaimAContradictoryVersion() throws IOException {
        LeanToolchains.lock(root, "4.10.0");
        var elan = Files.createDirectories(root.resolve("leanprover--lean4---v4.10.0-rc1"));
        var wrong = LeanToolchains.local("4.10.0", elan);
        assertThrows(IOException.class, () -> LeanEnvironment.inspect(root, wrong));
        write("compiler/lean-toolchain", "v4.9.0");
        assertThrows(IOException.class, this::inventory);
        assertEquals(Optional.of("leanprover/lean4:v4.10.0"), LeanToolchains.readLock(root));
    }

    @Test void separatelyReportedCompilerTagsMustBothBeExactAndMatch() throws IOException {
        var env = inventory();
        env.checkCompilerVersions("4.10.0", "leanprover/lean4:v4.10.0");
        assertThrows(IOException.class, () -> env.checkCompilerVersions("4.10.0-rc1", "4.10.0"));
        var mismatch = assertThrows(IOException.class, () -> env.checkCompilerVersions("4.10.0", "4.9.2"));
        assertTrue(mismatch.getMessage().contains("Lake"));
        assertTrue(mismatch.getMessage().contains("重新自检"));
        assertThrows(IOException.class, () -> env.checkCompilerVersions("stable", "4.10.0"));
        assertThrows(IOException.class, () -> env.checkCompilerVersions("4.10.0", null));
        assertTrue(env.description().contains("Comparator 未执行"));
    }

    @Test void effectiveMathlibPathOverridesStaleDefaultPinWithoutChangingPaper() throws IOException {
        LeanToolchains.lock(root, "4.10.0");
        write("lean/.lake/packages/mathlib/lean-toolchain", "v4.10.0");
        write("lean/vendor/mathlib/lean-toolchain", "v4.9.2");
        write("lean/lake-manifest.json", """
                {"packagesDir":"vendor","packages":[{"type":"git","name":"mathlib"}]}
                """);
        var env = inventory();
        assertTrue(env.manifestPresent());
        assertTrue(env.dependencyConflict());
        assertTrue(env.description().contains("副本"));
        assertThrows(IOException.class, () -> env.checkCompilerVersions("4.10.0", "4.10.0"));
        write("lean/lake-manifest.json", """
                {"packages":[{"type":"path","name":"mathlib","dir":"vendor/mathlib"}]}
                """);
        assertTrue(inventory().dependencyConflict());
        write("lean/vendor/mathlib/lean-toolchain", "4.10.0");
        assertFalse(inventory().dependencyConflict());
        assertTrue(inventory().description().contains("仍需核实"));
        assertEquals(Optional.of("leanprover/lean4:v4.10.0"), LeanToolchains.readLock(root));
    }

    @Test void externallyLinkedManifestOrDependencyCannotConfirmCompatibility() throws IOException {
        write("lean/lake-manifest.json", """
                {"packages":[{"type":"git","name":"mathlib"}]}
                """);
        write("lean/.lake/packages/mathlib/lean-toolchain", "4.10.0");
        Path manifest = root.resolve("lean/lake-manifest.json");
        Path pin = root.resolve("lean/.lake/packages/mathlib/lean-toolchain");
        Path alias = Files.createLink(root.resolve("other-manifest"), manifest);
        var linked = inventory();
        assertFalse(linked.manifestPresent());
        assertTrue(linked.mathlibToolchain().isEmpty());
        Files.delete(alias);
        Files.createLink(alias, pin);
        assertTrue(inventory().mathlibToolchain().isEmpty());
        Files.delete(alias);
        assertEquals(Optional.of("leanprover/lean4:v4.10.0"), inventory().mathlibToolchain());
    }

    @Test void unreadableAmbiguousOrExternalDependenciesStayUnverified() throws IOException {
        write("lean/.lake/packages/mathlib/lean-toolchain", "4.10.0");
        write("outside/lean-toolchain", "4.9.0");
        write("lean/lake-manifest.json", """
                {"packages":[{"type":"path","name":"mathlib","dir":"../outside"}]}
                """);
        assertTrue(inventory().mathlibToolchain().isEmpty());
        write("lean/lake-manifest.json", """
                {"packages":[{"name":"mathlib"},{"name":"mathlib"}]}
                """);
        assertFalse(inventory().manifestPresent());
        assertTrue(inventory().mathlibToolchain().isEmpty());
        write("lean/lake-manifest.json", "{\"packages\":[]} EXTRA");
        assertFalse(inventory().manifestPresent());
        assertTrue(inventory().mathlibToolchain().isEmpty());
        assertTrue(inventory().description().contains("恢复本篇依赖清单"));
    }
}
