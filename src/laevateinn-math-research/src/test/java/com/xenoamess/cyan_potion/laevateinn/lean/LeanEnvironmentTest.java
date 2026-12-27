package com.xenoamess.cyan_potion.laevateinn.lean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LeanEnvironmentTest {
    @TempDir Path root;

    @Test void isolationHelperAvailabilityIsNotAReplayReceiptOrAPrerequisiteForNativeDrafts() {
        for (var helper : LeanEnvironment.Sandbox.values()) {
            var report = new LeanEnvironment("v4.10.0", Optional.empty(), Optional.empty(), Optional.empty(),
                    false, Optional.empty(), helper).description();
            assertTrue(report.contains("Comparator 未执行") && report.contains("盘点不出具核验回执"));
            if (helper == LeanEnvironment.Sandbox.SELF_TEST_REQUIRED) {
                assertTrue(report.contains("仍需自检隔离能力"));
            } else {
                assertTrue(report.contains("原生检查受限草案"));
            }
        }
    }

    private LeanEnvironment inventory() throws IOException {
        return LeanEnvironment.inspect(root, LeanToolchains.local("4.10.0", root.resolve("compiler")));
    }

    private void write(String relative, String text) throws IOException {
        var file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    @Test void workspaceDependencyCheckIgnoresTheHostsUnrelatedInstallation() throws IOException {
        LeanToolchains.lock(root, "4.10.0");
        write("compiler/lean-toolchain", "4.11.0");
        write("lean/.lake/packages/mathlib/lean-toolchain", "4.9.0");
        var selected = LeanToolchains.local("4.10.0", root.resolve("compiler"));
        assertThrows(IOException.class, this::inventory);
        assertEquals(Optional.of("leanprover/lean4:v4.9.0"), LeanEnvironment.workspaceMathlib(root, selected));
        assertThrows(IOException.class, () -> LeanEnvironment.workspaceMathlib(root, LeanToolchains.choose("4.11.0")));
        assertEquals(Optional.of("leanprover/lean4:v4.10.0"), LeanToolchains.readLock(root));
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

    @Test void elanDirectoryCaseCannotHideAnExplicitPrerelease() throws IOException {
        for (String tag : List.of("v4.10.0-rc1", "nightly-2030-02-03")) {
            var installation = Files.createDirectories(root.resolve("LEANPROVER--LEAN4---" + tag));
            var selected = LeanToolchains.local("4.10.0", installation);
            assertThrows(IOException.class, () -> LeanEnvironment.inspect(root, selected));
            var explicit = LeanEnvironment.inspect(root, LeanToolchains.local(tag, installation));
            explicit.checkCompilerVersions(tag, "leanprover/lean4:" + tag);
            assertThrows(IOException.class, () -> explicit.checkCompilerVersions(tag, "4.10.0"));
        }
    }

    @Test void leftoverStablePinCannotConfirmMissingOrAmbiguousMathlib() throws IOException {
        write("lean/.lake/packages/mathlib/lean-toolchain", "4.10.0");
        assertTrue(inventory().mathlibToolchain().isEmpty());
        for (String packages : List.of("[]", "[{\"name\":\"Other\"}]",
                "[{\"name\":\"mathlib\",\"type\":\"unknown\",\"dir\":\"vendor/mathlib\"}]")) {
            write("lean/lake-manifest.json", "{\"packages\":" + packages + "}");
            assertTrue(inventory().mathlibToolchain().isEmpty(), packages);
        }
        write("lean/lake-manifest.json", """
                {"packages":[{"name":"mathlib","type":"path","dir":"vendor/mathlib"}]}
                """);
        write("lean/vendor/mathlib/lean-toolchain", "4.10.0-rc1");
        var changed = inventory();
        assertTrue(changed.dependencyConflict());
        assertThrows(IOException.class, () -> changed.checkCompilerVersions("4.10.0", "4.10.0"));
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
