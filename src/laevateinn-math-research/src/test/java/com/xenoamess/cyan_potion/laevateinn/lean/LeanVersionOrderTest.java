package com.xenoamess.cyan_potion.laevateinn.lean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.*;
import static org.junit.jupiter.api.Assertions.*;

class LeanVersionOrderTest {
    @TempDir Path root;

    @Test void localChoicesListNewestReleasesBeforeExplicitPreviewsWithoutCertifyingThem() throws IOException {
        for (String version : List.of("v4.99.0-rc2", "nightly-2030-05-24", "v4.9.0", "v4.10.2", "v4.10.1",
                "v4.10.11", "v4.99.0-rc12", "v4.100.0-rc1", "nightly-2030-06-01", "stable", "v4.10.0-rc0")) {
            var bin = Files.createDirectories(root.resolve("toolchains/leanprover--lean4---" + version + "/bin"));
            var lean = Files.createFile(bin.resolve(File.separatorChar == '\\' ? "lean.exe" : "lean"));
            if (File.separatorChar != '\\') assertTrue(lean.toFile().setExecutable(true));
        }

        var choices = installed(root);
        assertEquals(List.of("v4.10.11", "v4.10.2", "v4.10.1", "v4.9.0", "v4.100.0-rc1", "v4.99.0-rc12",
                        "v4.99.0-rc2", "nightly-2030-06-01", "nightly-2030-05-24"),
                choices.stream().map(Selection::version).toList());
        assertTrue(choices.stream().limit(4).noneMatch(Selection::prerelease));
        assertTrue(choices.stream().skip(4).allMatch(Selection::prerelease));
        assertTrue(resolve(latest(), offline()).isEmpty());
    }

    @Test void offlineDependencyInventoryUsesTheExistingPaperPinWhenPreferenceIsStable() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> LeanEnvironment.workspaceMathlib(root, latest()));
        for (var tag : List.of("v4.9.0", "v4.99.0-rc2", "nightly-2030-06-01")) {
            var paper = root.resolve(tag);
            lock(paper, tag);
            var project = paper.resolve("lean");
            Files.writeString(project.resolve("lake-manifest.json"), """
                    {"packages":[{"type":"git","name":"mathlib"}]}
                    """);
            var dependency = Files.createDirectories(project.resolve(".lake/packages/mathlib"));
            Files.writeString(dependency.resolve("lean-toolchain"), tag);

            var pin = Optional.of("leanprover/lean4:" + tag);
            assertEquals(pin, LeanEnvironment.workspaceMathlib(paper, latest()));
            assertThrows(IOException.class, () -> LeanEnvironment.workspaceMathlib(paper, choose("4.10.11")));
            assertEquals(pin, readLock(paper));
        }
    }
}
