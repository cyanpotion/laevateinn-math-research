package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.leandesk.LeanDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

final class StudioLeanTest {
    @TempDir Path home;
    private Notebook notebook;
    private Path paper;

    @BeforeEach void syntheticShelf() throws IOException {
        notebook = new Notebook(home, home.resolve("profile"));
        paper = Files.createDirectories(home.resolve("researches/PRIVATE-paper"));
        write("paper.json", """
                {"schema":1,"paper_id":"test","title":"PRIVATE manuscript","versions":[]}
                """);
    }

    private void write(String relative, String text) throws IOException {
        Path path = paper.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private String inspect(LeanToolchains.Selection preference) throws IOException {
        return inspect(preference, null);
    }

    private String inspect(LeanToolchains.Selection preference, Path profile) throws IOException {
        String text = profile == null ? StudioLean.report(notebook, "test", preference)
                : StudioLean.report(notebook, "test", preference, profile);
        for (String secret : new String[]{"PRIVATE", "/", "\\", "通过", home.toString()}) {
            assertFalse(text.contains(secret), text);
        }
        assertTrue(text.contains("Lean 证明未重放"));
        assertTrue(text.contains("Palomar 本机 Comparator 未执行"));
        assertTrue(text.contains("官方核验未执行"));
        return text;
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void windowsReportUsesEffectiveProfileOrLaunchPairWithoutProbingOrPrintingEither() throws IOException {
        String name = "laevateinn.proof.wsl";
        String tools = "laevateinn.proof.toolchain";
        String oldName = System.clearProperty(name);
        String oldTools = System.clearProperty(tools);
        String oldNative = System.clearProperty(StudioProofSettings.NATIVE_ROOT);
        Path profile = home.resolve("profile");
        var preference = LeanToolchains.latest();
        try {
            var missing = inspect(preference, profile);
            assertTrue(missing.contains("默认使用 Elan") && missing.contains("原生检查"));
            assertTrue(missing.contains("可在") && missing.contains("选用 WSL 2 隔离"));
            assertTrue(missing.contains("研究设置 → 证明环境"));
            assertFalse(Files.exists(profile.resolve("proof-machine")));
            var pair = new ProofEnvironment("PRIVATE-WSL", "/opt/PRIVATE-tools");
            ProofEnvironment.save(profile, Optional.empty(), Optional.of(pair));
            var unlocked = inspect(preference, profile);
            assertTrue(unlocked.contains("档案已保存") && unlocked.contains("固定 Lean"));
            write("lean/lean-toolchain", "4.10.0");
            var saved = inspect(preference, profile);
            assertTrue(saved.contains("档案已保存") && saved.contains("仅确认配置格式"));
            assertTrue(saved.contains("检查失败不会自动切回原生"));
            assertTrue(saved.contains("未启动 WSL") && saved.contains("未探测发行版"));
            assertFalse(saved.contains("补齐与本篇版本锁一致的 Lean 和 Lake"));
            assertFalse(saved.contains("本机工具  ·  Lean"));
            System.setProperty(name, "PRIVATE-Launch");
            assertTrue(inspect(preference, profile).contains("启动参数缺一项"));
            System.setProperty(tools, "PRIVATE-invalid");
            var invalid = inspect(preference, profile);
            assertTrue(invalid.contains("启动参数格式无效") && invalid.contains("不会回退"));
            assertFalse(invalid.contains("档案已保存"));
            System.setProperty(tools, "/opt/PRIVATE-launch");
            assertTrue(inspect(preference, profile).contains("优先使用启动参数"));
            System.setProperty(StudioProofSettings.NATIVE_ROOT, home.resolve("PRIVATE-Native").toString());
            assertTrue(inspect(preference, profile).contains("原生与 WSL 启动参数冲突"));
            assertEquals(Optional.of(pair), ProofEnvironment.load(profile));
            System.clearProperty(name);
            System.clearProperty(tools);
            var nativeOnly = inspect(preference, profile);
            assertTrue(nativeOnly.contains("指定原生工具链，优先于档案设置"));
            assertFalse(nativeOnly.contains("档案已保存"));
            System.clearProperty(StudioProofSettings.NATIVE_ROOT);
            Files.writeString(profile.resolve("proof-machine/wsl.json"), "PRIVATE data");
            assertTrue(inspect(preference, profile).contains("无法安全读取档案设置"));
            assertEquals("4.10.0", Files.readString(paper.resolve("lean/lean-toolchain")));
        } finally {
            if (oldName == null) System.clearProperty(name);
            else System.setProperty(name, oldName);
            if (oldNative == null) System.clearProperty(StudioProofSettings.NATIVE_ROOT);
            else System.setProperty(StudioProofSettings.NATIVE_ROOT, oldNative);
            if (oldTools == null) System.clearProperty(tools);
            else System.setProperty(tools, oldTools);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void nativeWindowsFilesNeverStandInForAnActualReplay() throws IOException {
        Path tools = home.resolve("PRIVATE-tools");
        var choice = LeanToolchains.local("4.88.1", tools);
        String unlocked = inspect(choice);
        assertTrue(unlocked.contains("原生运行没有沙箱") && unlocked.contains("受限证明草案"));
        assertFalse(unlocked.contains("版本标记与本篇锁一致"));
        write("lean/lean-toolchain", "4.88.1");
        var missing = inspect(choice);
        assertTrue(missing.contains("Windows 原生编译"));
        assertTrue(missing.contains("lean.exe") && missing.contains("leanchecker.exe"));
        assertFalse(Files.exists(tools));
        Files.createDirectories(tools.resolve("lib"));
        Files.createDirectories(tools.resolve("bin"));
        for (var name : new String[]{"lean", "lake", "leanexport", "leanchecker"}) {
            Files.writeString(tools.resolve("bin/" + name + ".exe"), "inert file");
        }
        Files.writeString(tools.resolve("lean-toolchain"), "4.88.1");
        var complete = inspect(choice);
        assertTrue(complete.contains("版本标记与本篇锁一致"));
        assertTrue(complete.contains("实际版本和编译能力未核实"));
        assertFalse(complete.contains("仍需专用 WSL"));
        assertTrue(complete.contains("未启动 WSL") && complete.contains("不出具核验回执"));
        Files.writeString(tools.resolve("lean-toolchain"), "4.88.1-rc1");
        assertTrue(inspect(choice).contains("版本标记与本篇锁冲突"));
        assertEquals("4.88.1", Files.readString(paper.resolve("lean/lean-toolchain")));
    }

    @Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeOverrideInspectsOnlyTheChosenFilesAndNeverEchoesThePath() throws IOException {
        write("lean/lean-toolchain", "4.88.1");
        var root = Files.createDirectories(home.resolve("PRIVATE-override"));
        Files.writeString(root.resolve("lean-toolchain"), "4.88.1");
        String key = StudioProofSettings.NATIVE_ROOT;
        String previous = System.setProperty(key, root.toString());
        try {
            var source = inspect(LeanToolchains.latest());
            assertTrue(source.contains("指定原生工具链"));
            assertTrue(source.contains("不出具核验回执"));
            if (File.separatorChar == '\\') assertTrue(source.contains("版本标记与本篇锁一致"));
            for (String invalid : new String[]{"", "relative", paper.toString(), home.toString()}) {
                System.setProperty(key, invalid);
                var invalidReport = inspect(LeanToolchains.latest());
                assertTrue(invalidReport.contains("原生工具链根目录无效") && invalidReport.contains("不会回退"));
                assertFalse(invalidReport.contains("版本标记与本篇锁一致"));
            }
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test void noGlobalChoiceWritesOrSubstitutesForAMissingLock() throws IOException {
        String stable = inspect(LeanToolchains.latest());
        assertTrue(stable.contains("stable 跟随最新正式版"));
        assertTrue(stable.contains("待配置"));
        assertTrue(stable.contains("固定 Lean") && stable.contains("联网核对"));
        assertTrue(inspect(LeanToolchains.choose("4.10.0")).contains("待配置"));
        assertFalse(Files.exists(paper.resolve("lean")));
        assertFalse(Files.exists(paper.resolve("research")));
    }

    @Test void automaticProofPreparationExplainsOptionalTakeoverWithoutRequiringHandwrittenInputs() throws IOException {
        String report = inspect(LeanToolchains.latest());
        for (String detail : new String[]{"第 4 步", "自动研究", "Lean 和 Comparator", "独立模型复核全文",
                "无需手改文件", "人工接管", "整理结论", "只想查看时直接关闭", "尚未登记"}) {
            assertTrue(report.contains(detail), report);
        }
        assertFalse(report.contains("请补齐") || report.contains("完成全文核定后"), report);
        assertFalse(Files.exists(paper.resolve("lean")));
        assertFalse(Files.exists(paper.resolve("research")));
    }

    @Test void localPreferenceCannotUpgradeOrConcealAnExistingPrereleasePin() throws IOException {
        write("lean/lean-toolchain", "leanprover/lean4:v4.9.0-rc2\n");
        String report = inspect(LeanToolchains.local("4.11.0", home.resolve("PRIVATE-local")));
        assertTrue(report.contains("本篇已锁定  ·  v4.9.0-rc2（预发布版）"));
        assertTrue(report.contains("新论文偏好  ·  v4.11.0"));
        assertFalse(report.contains("最新正式版"));
        assertTrue(report.contains("与本篇版本锁不同"));
        assertTrue(inspect(LeanToolchains.latest()).contains("重放沿用本篇版本"));
        assertEquals("leanprover/lean4:v4.9.0-rc2\n", Files.readString(paper.resolve("lean/lean-toolchain")));
    }

    @Test void manualChoiceAndAFailedStableRefreshCannotClaimACurrentInstallation() throws IOException {
        var previous = new LeanToolchains.Catalog(java.util.List.of("v4.15.0"), java.time.Instant.EPOCH, true);
        var failed = LeanToolchains.offline(previous);
        assertTrue(LeanToolchains.resolve(LeanToolchains.latest(), failed).isEmpty());
        String offline = inspect(LeanToolchains.latest());
        assertTrue(offline.contains("本次盘点未联网核对"));
        assertFalse(offline.contains("v4.15.0"));
        var manual = LeanToolchains.local("4.17.0-rc1", home.resolve("PRIVATE-manual"));
        String selected = inspect(manual);
        assertTrue(selected.contains("v4.17.0-rc1（预发布版）"));
        assertTrue(selected.contains("手动指定"));
        assertFalse(selected.contains("最新正式版"));
        assertFalse(selected.contains("已锁定"));

        write("lean/lean-toolchain", "4.17.0-rc1");
        Files.createDirectories(home.resolve("PRIVATE-manual"));
        Files.writeString(home.resolve("PRIVATE-manual/lean-toolchain"), "4.17.0");
        String mismatch = inspect(manual);
        if (File.separatorChar == '\\') {
            assertTrue(mismatch.contains("未启动 WSL"));
            assertFalse(mismatch.contains("本机工具  ·  Lean"));
        } else {
            assertTrue(mismatch.contains("未能读取"));
        }
        assertFalse(mismatch.contains("已发现"));
        assertFalse(mismatch.contains("工具可用"));
    }

    @Test void reportsTheLastTargetEvenWhenBothLocalIndexesExceedOneMiB() throws IOException {
        var claims = new StringBuilder("{\"claims\":[");
        var config = new StringBuilder("{\"challenge_module\":\"Challenge\",\"solution_module\":\"Solution\",\"theorem_names\":[");
        String prefix = "PRIVATE." + "t".repeat(100);
        for (int i = 1; i <= 10_001; i++) {
            if (i > 1) {
                claims.append(',');
                config.append(',');
            }
            claims.append("{\"id\":\"C").append(i).append("\",\"target\":\"").append(prefix).append(i).append("\"}");
            config.append('"').append(prefix).append(i).append('"');
        }
        write("research/claims.json", claims.append("]}").toString());
        write("lean/comparator.json", config.append("]}").toString());
        var report = inspect(LeanToolchains.latest());
        assertTrue(report.contains("已登记 10001 项"), report);
        assertTrue(report.contains("10001 项目标，目标名与清单一致"), report);
        write("lean/comparator.json", config.toString().replace("10001\"", "10002\""));
        assertTrue(inspect(LeanToolchains.latest()).contains("目标名与清单不一致"));
    }

    @Test void materialNamesCountsAndConflictsAreDistinguishedFromActualCoverage() throws IOException {
        write("lean/lean-toolchain", "4.10.0");
        write("lean/lake-manifest.json", "{\"packages\":[]}");
        write("lean/.lake/packages/mathlib/lean-toolchain", "4.9.2");
        write("research/claims.json", """
                {"claims":[{"id":"PRIVATE-01","target":"PRIVATE.a"},{"id":"PRIVATE-02","target":"PRIVATE.b"}]}
                """);
        write("lean/comparator.json", """
                {"challenge_module":"PRIVATE.A","solution_module":"PRIVATE.B",
                 "theorem_names":["PRIVATE.a"],"definition_names":["PRIVATE.b"],"permitted_axioms":[]}
                """);
        write("lean/PRIVATE/A.lean", "-- PRIVATE independent statement");
        write("lean/PRIVATE/B.lean", "-- PRIVATE placeholder");
        var selected = LeanToolchains.local("4.10.0", home.resolve("PRIVATE-tools"));
        String report = inspect(selected);
        assertTrue(report.contains("版本冲突，要求 v4.9.2"));
        assertTrue(report.contains("比较隔离"));
        assertTrue(report.contains("保留本篇锁"));
        assertEquals(File.separatorChar != '\\', report.contains("补齐与本篇版本锁一致的 Lean 和 Lake"));
        assertTrue(report.contains("清单为空"));
        assertTrue(report.contains("已登记 2 项"));
        assertTrue(report.contains("目标名与清单一致"));
        assertTrue(report.contains("Challenge  ·  已发现源码"));
        assertTrue(report.contains("Solution  ·  已发现源码"));
        write("lean/comparator.json", """
                {"challenge_module":"PRIVATE.A","solution_module":"PRIVATE.B",
                 "theorem_names":["PRIVATE.a","PRIVATE.c"]}
                """);
        assertTrue(inspect(selected).contains("目标名与清单不一致"));
    }

    @Test void linuxReplayRequiresExactSpellingForNestedModulesAndConfigurationEvenOnWindows() throws IOException {
        String config = """
                {"challenge_module":"PRIVATE.A","solution_module":"Solution","theorem_names":["PRIVATE.a"]}
                """;
        write("lean/comparator.json", config);
        write("lean/private/A.lean", "-- declaration");
        write("lean/solution.lean", "-- proof");
        var result = inspect(LeanToolchains.latest());
        for (String role : new String[]{"Challenge", "Solution"}) {
            var line = result.lines().filter(row -> row.contains(role + "  ·  ")).findFirst().orElseThrow();
            assertTrue(line.contains("大小写"), line);
            assertFalse(line.contains("已发现源码"), line);
            if (Files.exists(paper.resolve("lean/Solution.lean"))) assertTrue(line.contains("大小写不符"), line);
        }

        Files.delete(paper.resolve("lean/comparator.json"));
        write("lean/Comparator.json", config);
        var renamed = inspect(LeanToolchains.latest());
        assertTrue(renamed.contains("核对 comparator.json"));
        assertFalse(renamed.contains("1 项目标"));
    }

    @Test void brokenInputsAndModelAssertionsNeverBecomeStatusOrExposeContent() throws IOException {
        write("lean/lean-toolchain", "stable");
        write("research/claims.json", """
                {"claims":[{"id":"PRIVATE","target":"a"},{"id":"PRIVATE","target":"b"}],"passed":true}
                """);
        write("lean/comparator.json", """
                {"challenge_module":"../PRIVATE","solution_module":"Anything","theorem_names":["a","b"]}
                """);
        write("lean/lake-manifest.json", "PRIVATE broken input");
        write("lean/Solution.lean", "");
        write("research/replay.json", "{\"passed\":true,\"message\":\"PRIVATE 通过\"}");
        String report = inspect(LeanToolchains.latest());
        assertTrue(report.contains("无法确认"));
        assertTrue(report.contains("核对编号"));
        assertTrue(report.contains("核对 comparator.json"));
        assertTrue(report.contains("核对 lake-manifest.json"));
        assertTrue(report.contains("源码为空"));
        write("lean/lean-toolchain", "PRIVATE" + home);
        assertTrue(inspect(LeanToolchains.latest()).contains("无法确认"));
    }

    @Test void scratchFileNeverSuppliesProofAndOnlyTheLatestEditionCounts() throws IOException {
        var store = notebook.store();
        store.create("new", "Sample");
        store.saveDraft("new", "A draft.", null);
        Path profile = home.resolve("profile");
        String form = LeanDesk.template(notebook, "new", 1, home, profile);
        LeanDesk.save(notebook, "new", 1, home, profile, form + "\ntheorem PRIVATE : True := by sorry");
        String report = StudioLean.report(notebook, "new", LeanToolchains.latest());
        assertTrue(report.contains("第 1 版 Lean 草稿  ·  已发现草稿文件"));
        assertTrue(report.contains("待补标记") && report.contains("Lean 证明未重放"));
        assertTrue(report.contains("Solution  ·  未找到可读源码"));
        assertFalse(report.contains("PRIVATE"));
        store.saveDraft("new", "Changed text.", null);
        String current = StudioLean.report(notebook, "new", LeanToolchains.latest());
        assertTrue(current.contains("第 2 版 Lean 草稿  ·  尚未发现"));
    }

    @Test void missingOrRepeatedDependencyNamesRequireManifestRepair() throws IOException {
        for (String entries : new String[]{"{}", "{\"name\":\"x\"},{\"name\":\"x\"}"}) {
            write("lean/lake-manifest.json", "{\"packages\":[" + entries + "]}");
            assertTrue(inspect(LeanToolchains.latest()).contains("检查依赖名称缺失或重复"));
        }
        write("lean/lake-manifest.json", "{\"packages\":[{\"name\":\"PRIVATE\"}]}");
        assertTrue(inspect(LeanToolchains.latest()).contains("已列 1 项"));
    }

    @Test void invalidSelectionDoesNotExposeRawStorageErrors() {
        var failure = assertThrows(IOException.class,
                () -> StudioLean.report(notebook, "PRIVATE", LeanToolchains.latest()));
        assertFalse(failure.getMessage().contains("PRIVATE"));
        assertFalse(failure.getMessage().contains(home.toString()));
    }
}
