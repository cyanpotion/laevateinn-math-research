package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class StudioLeanVersionTest {
    @TempDir Path home;

    @Test void invalidNativeRootCannotHidePaperDependencyConflict() throws IOException {
        String report = inspect("PRIVATE-relative", "v4.85.0-rc2");
        assertTrue(report.contains("原生工具链根目录无效") && report.contains("不会回退"), report);
        assertTrue(report.contains("版本冲突，要求 v4.85.0-rc2（预发布版）"), report);
    }

    @Test void missingInstallationStillShowsNightlyRequirementWithoutChangingThePaperLock() throws IOException {
        Path missing = home.resolve("PRIVATE-uninstalled");
        String report = inspect(missing.toString(), "nightly-2026-01-02");
        assertTrue(report.contains("未定位到独立的原生工具链") || report.contains("Lean 未找到"), report);
        assertTrue(report.contains("版本冲突，要求 nightly-2026-01-02（预发布版）"), report);
        assertFalse(Files.exists(missing));
    }

    private String inspect(String nativeRoot, String required) throws IOException {
        var notebook = new Notebook(home, home.resolve("profile"));
        Path paper = Files.createDirectories(home.resolve("researches/PRIVATE-paper"));
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"test","title":"PRIVATE","versions":[]}
                """);
        Path lean = Files.createDirectory(paper.resolve("lean"));
        Path lock = Files.writeString(lean.resolve("lean-toolchain"), "v4.84.0");
        Files.writeString(lean.resolve("lake-manifest.json"), """
                {"packages":[{"name":"mathlib","type":"git"}]}
                """);
        Path dependency = Files.createDirectories(lean.resolve(".lake/packages/mathlib"));
        Files.writeString(dependency.resolve("lean-toolchain"), required);

        String key = StudioProofSettings.NATIVE_ROOT;
        String previous = System.setProperty(key, nativeRoot);
        try {
            String report = StudioLean.report(notebook, "test", LeanToolchains.latest());
            assertTrue(report.contains("本篇已锁定  ·  v4.84.0"), report);
            assertEquals("v4.84.0", Files.readString(lock));
            assertTrue(report.contains("Lean 证明未重放"), report);
            assertFalse(report.contains("PRIVATE") || report.contains(home.toString()), report);
            return report;
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }
}
