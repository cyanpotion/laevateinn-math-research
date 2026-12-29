package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.Selection;
import com.xenoamess.cyan_potion.laevateinn.lean.NativeLeanInventory;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Redacted, read-only snapshot of the current paper workspace. Never confers workflow credit. */
final class StudioLean {
    static final String AUTOMATIC_PROOF = "自动研究在第 4 步整理全文结论并生成证明。Lean 和 Comparator 在本机逐项核验，"
            + "再由独立模型复核全文和执行记录。通常无需手改文件。";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private StudioLean() { }

    static String report(Notebook notebook, String paperId, Selection preference) throws IOException {
        return report(notebook, paperId, preference, null);
    }

    static String report(Notebook notebook, String paperId, Selection preference, Path profile) throws IOException {
        return report(notebook, paperId, preference, profile, null);
    }

    static String report(Notebook notebook, String paperId, Selection preference, Path profile, Path home)
            throws IOException {
        Path paper;
        int latest;
        try {
            var snapshot = notebook.store().open(paperId);
            paper = snapshot.directory();
            latest = snapshot.versions().size();
        } catch (IOException e) {
            throw new IOException("请先在书架选择可读取的论文。");
        }
        var text = new StringBuilder("Lean 与 Palomar  ·  本篇当前工作区，只读盘点");
        var receipt = currentReceipt(notebook, paperId, latest, profile, home);
        if (latest > 0 && home != null) {
            text.append("\n第 ").append(latest).append(" 版 · 本机回执  ·  ")
                    .append(receipt.orElse("暂无可核实的同版结果。"));
        }
        text.append('\n').append(AUTOMATIC_PROOF)
                .append("\n如需人工接管，可在「研究助手 → 数学结论 → 整理结论」保存标注。只想查看时直接关闭。");
        text.append("\n新论文偏好  ·  ");
        if (preference.version().equals("stable")) {
            text.append("stable 跟随最新正式版，排除 RC 和 nightly。本次盘点未联网核对发行版本。");
        } else {
            text.append(label(preference)).append("，手动指定。版本号仅表示选择，安装情况需另行确认。");
        }
        text.append("更改偏好不会改写本篇版本锁。");
        String nativeRoot = System.getProperty(StudioProofSettings.NATIVE_ROOT);
        if (nativeRoot != null && ProofEnvironment.overridden()) {
            text.append("\n原生与 WSL 启动参数冲突，请保留一种方式后重启。");
        } else if (nativeRoot != null) {
            text.append("\n本机重放  ·  已用启动属性 laevateinn.proof.nativeRoot 指定原生工具链，优先于档案设置。");
        } else if (File.separatorChar == '\\') {
            windows(text, ProofEnvironment.status(profile, paper));
        } else if ("Linux".equals(System.getProperty("os.name"))) {
            text.append("\nLinux 本机重放  ·  ").append(Files.isExecutable(Path.of("/usr/bin/bwrap"))
                    ? "系统默认 bubblewrap 可执行，计划隔离重放。隔离能力仍待自检。"
                    : "系统默认 bubblewrap 不可用，计划原生检查受限证明草案。");
        }
        text.append("\n原生运行没有沙箱，仅限本版受限证明草案。请使用你信任且与本篇锁一致的工具链。");
        if (File.separatorChar == '\\') text.append("\n比较隔离  ·  未启动 WSL，未探测发行版内的程序。");
        environment(text, paper, preference, nativeRoot);
        if (receipt.isPresent()) return text.append("\n本次只回读本版已有结果，未启动工具，未重新签发回执。").toString();
        draft(text, paper, latest);
        materials(text, paper, pendingCount(notebook, paperId, latest, profile));
        return text.append("\n本次盘点不出具核验回执。是否隔离按实际重放记录。")
                .append("\n本次未运行程序。Lean 证明未重放，Palomar 本机 Comparator 未执行。")
                .append("\n全文覆盖、公理和同版证明的核验进度见「研究历程」。官方核验未执行。").toString();
    }

    // Show only revalidated coverage, never infer it from the current settings or display process output.
    private static Optional<String> currentReceipt(Notebook notebook, String id, int latest, Path profile, Path home) {
        if (home == null || profile == null || latest < 1) return Optional.empty();
        try {
            var run = notebook.run(id);
            if (run.isEmpty()) return Optional.empty();
            var context = new Stage.Context(notebook, home, profile, run.get(), latest,
                    StudioGoal.target(profile, id), Stage.revisionOf(notebook, id));
            return ProofStage.currentSummary(context);
        } catch (IOException | IllegalArgumentException unavailable) {
            return Optional.empty();
        }
    }

    private static String label(Selection choice) {
        return choice.version() + (choice.prerelease() ? "（预发布版）" : "");
    }

    private static void windows(StringBuilder text, ProofEnvironment.Status status) {
        text.append("\nWindows 本机重放  ·  ").append(switch (status) {
            case UNSET -> "默认使用 Elan 中的同版工具链原生检查。可在「研究设置 → 证明环境」选用 WSL 2 隔离。";
            case SAVED -> "档案已保存 WSL 2 隔离设置。仅确认配置格式。";
            case OVERRIDE -> "WSL 2 已成对指定，本次优先使用启动参数。仅确认配置格式。";
            case PARTIAL_OVERRIDE -> "启动参数缺一项。请补齐或移除两项后重启，不会回退到档案设置。";
            case INVALID_OVERRIDE -> "启动参数格式无效。请修正或移除两项后重启，不会回退到档案设置。";
            case UNREADABLE -> "无法安全读取档案设置。请核对「研究设置 → 证明环境」及本机档案权限。";
        });
        if (status != ProofEnvironment.Status.UNSET) {
            text.append("选用 WSL 后需在发行版内准备同版工具链和 bubblewrap，检查失败不会自动切回原生。");
        }
    }

    private static void mathlib(StringBuilder text, Selection locked, Optional<String> pin) {
        text.append("\nMathlib  ·  ");
        if (pin.isEmpty()) {
            text.append("若本篇需要 Mathlib，请核对依赖中的版本锁。");
        } else {
            Selection required = LeanToolchains.choose(pin.get());
            if (required.version().equals(locked.version())) text.append("版本锁相同，依赖待核实。");
            else text.append("版本冲突，要求 ").append(label(required))
                    .append("。先保留本篇锁，在副本中选择兼容的 Mathlib 修订并重放。");
        }
    }

    private static void environment(StringBuilder text, Path paper, Selection preference, String nativeRoot) {
        Selection locked;
        try {
            locked = LeanToolchains.readLock(paper).map(LeanToolchains::choose).orElse(null);
        } catch (IOException e) {
            text.append("\n本篇版本锁  ·  无法确认。请对照本篇 Git 记录检查 lean-toolchain，恢复原有确切版本后再盘点。");
            return;
        }
        if (locked == null) {
            text.append("\n本篇版本锁  ·  待配置。请打开最新可编辑稿的「研究记录 → 固定 Lean」，填写确切版本。");
            if (preference.version().equals("stable")) {
                text.append("若选 stable，启动时会自动核对最新正式版，可在「研究设置」查看结果。离线时可直接指定确切版本。");
            }
            return;
        }
        text.append("\n本篇已锁定  ·  ").append(label(locked)).append("。重放沿用本篇版本。");
        if (!preference.version().equals("stable") && !preference.version().equals(locked.version())) {
            text.append("新论文偏好与本篇版本锁不同，本篇沿用锁定版本。");
        }
        var host = inspectTools(text, paper, preference, locked, nativeRoot);
        // The paper can still report a dependency conflict when the host cannot be inspected.
        try {
            mathlib(text, locked, host.isPresent() ? host.get().mathlibToolchain()
                    : LeanEnvironment.workspaceMathlib(paper, locked));
        } catch (IOException | IllegalArgumentException unavailable) {
            text.append("\n本篇依赖  ·  未能读取，请复核本篇版本锁及依赖清单。");
        }
    }

    private static Optional<LeanEnvironment> inspectTools(StringBuilder text, Path paper, Selection preference,
                                                          Selection locked, String nativeRoot) {
        Selection selected = preference.version().equals(locked.version()) ? preference : locked;
        if (nativeRoot != null) {
            if (ProofEnvironment.overridden()) return Optional.empty();
            Path root = ResearchTools.searchDirectory(nativeRoot);
            Path collection = paper.getParent();
            if (root == null || root.startsWith(collection) || collection.startsWith(root)) {
                text.append("\n原生工具链根目录无效，请指定与论文集合分开的本机绝对目录。不会回退。");
                return Optional.empty();
            }
            selected = LeanToolchains.local(locked.version(), root);
        }
        if (File.separatorChar == '\\') {
            text.append("\nWindows 原生编译文件盘点  ·  ").append(NativeLeanInventory.discover(paper, selected, locked).summary());
            if (nativeRoot == null) text.append("搜索路径中的文件不决定重放使用的工具链。");
            return Optional.empty();
        }
        String location = selected.localRoot().isEmpty() ? System.getenv("ELAN_HOME") : selected.localRoot();
        if (location == null || location.isBlank()) location = System.getProperty("user.home", "");
        if (location.startsWith("\\\\") || location.startsWith("//")) {
            text.append("\n本机环境  ·  已跳过网络位置，请指定本机工具链。");
            return Optional.empty();
        }
        try {
            var env = LeanEnvironment.inspect(paper, selected);
            text.append("\n本机工具  ·  Lean ").append(env.lean().isPresent() ? "已发现" : "未找到")
                    .append("，Lake ").append(env.lake().isPresent() ? "已发现" : "未找到")
                    .append("，leanexport ").append(env.leanExport().isPresent() ? "已发现" : "未找到")
                    .append("。仅检查文件，版本和运行环境待核实。");
            if (env.lean().isEmpty() || env.lake().isEmpty()) {
                text.append("请补齐与本篇版本锁一致的 Lean 和 Lake，核对两者使用的编译器。");
            }
            if (env.leanExport().isEmpty()) text.append("比较前请补齐同版 leanexport。");
            text.append("\n比较隔离  ·  搜索路径盘点，").append(env.sandbox().description()).append("。");
            return Optional.of(env);
        } catch (IOException | IllegalArgumentException e) {
            text.append("\n本机环境  ·  未能读取，请复核本篇锁与本机工具链。");
            return Optional.empty();
        }
    }

    // A scratch file lives next to proof modules, but never substitutes for Solution or replay evidence.
    private static void draft(StringBuilder text, Path root, int edition) {
        if (edition == 0) {
            text.append("\nLean 草稿  ·  保存英文稿后，可在「研究助手」编辑本版草稿。");
            return;
        }
        text.append("\n第 ").append(edition).append(" 版 Lean 草稿  ·  ");
        Path path = root.resolve("lean").resolve(String.format(Locale.ROOT, "DraftV%03d.lean", edition));
        try {
            var attrs = RecoveryFiles.attributes(path);
            RecoveryFiles.fileKey(path);
            if (!attrs.isRegularFile() || attrs.size() == 0) throw new IOException();
            text.append("已发现草稿文件，尚无重放结论。可在「研究助手 → Lean 草稿」查看保存时的版本锁、")
                    .append("待补标记和公理依赖。");
        } catch (NoSuchFileException missing) {
            text.append("尚未发现。可在「研究助手」记录本版草稿，或直接核对下方已有证明模块。");
        } catch (IOException invalid) {
            text.append("文件异常，请保留原件并核对文件类型、内容和权限。");
        }
    }

    private static int pendingCount(Notebook notebook, String id, int latest, Path profile) {
        if (profile == null || latest < 1) return 0;
        try {
            return ClaimDesk.pendingCount(notebook, id, latest, profile);
        } catch (IOException | IllegalArgumentException unavailable) {
            // Missing, unreadable or stale annotations cannot establish an excerpt count.
            return 0;
        }
    }

    private static void materials(StringBuilder text, Path root, int pending) {
        if (pending > 0) {
            text.append("\n待审候选  ·  本版有 ").append(pending)
                    .append(" 项正文摘录，尚未核定，未附 Lean 证明草案。可由自动研究继续补齐证明。");
        }
        var registered = new HashSet<String>();
        text.append("\n结论清单  ·  ");
        boolean known = false;
        try {
            var claims = json(root, "research/claims.json").path("claims");
            if (!claims.isArray()) throw new IOException();
            var ids = new HashSet<String>();
            for (var claim : claims) {
                addName(ids, claim.path("id"));
                addName(registered, claim.path("target"));
            }
            known = !registered.isEmpty();
            text.append(known ? "已登记 " + registered.size() + " 项，覆盖范围待核" : "清单为空");
        } catch (NoSuchFileException missing) {
            text.append("尚未登记。自动研究会在本机重放时登记清单。");
        } catch (IOException e) {
            text.append("无法读取 claims.json。请核对编号和目标是否唯一。");
        }

        String challenge = "Challenge";
        String solution = "Solution";
        text.append("\nComparator 配置  ·  ");
        try {
            var config = json(root, "lean/comparator.json");
            String declaration = module(config.path("challenge_module"));
            String proof = module(config.path("solution_module"));
            if (declaration.equalsIgnoreCase(proof)) throw new IOException();
            challenge = declaration;
            solution = proof;
            var targets = new HashSet<String>();
            addNames(targets, config.path("theorem_names"));
            if (config.has("definition_names")) addNames(targets, config.path("definition_names"));
            text.append(targets.size()).append(" 项目标");
            if (targets.isEmpty()) text.append("，请补齐映射");
            else if (known) text.append(targets.equals(registered) ? "，目标名与清单一致" : "，目标名与清单不一致");
            else text.append("，映射待核");
        } catch (NoSuchFileException missing) {
            text.append("尚未发现。自动研究可生成配置，已有文件请核对 comparator.json 的大小写。");
        } catch (IOException e) {
            text.append("请核对 comparator.json");
        }
        text.append("\n独立声明 Challenge  ·  ").append(source(root, challenge));
        text.append("\n证明 Solution  ·  ").append(source(root, solution));
        text.append("\n依赖清单  ·  ");
        try {
            var packages = json(root, "lean/lake-manifest.json").path("packages");
            if (!packages.isArray()) throw new IOException();
            var dependencies = new HashSet<String>();
            for (var item : packages) addName(dependencies, item.path("name"));
            if (dependencies.isEmpty()) text.append("清单为空，未列外部依赖。");
            else text.append("已列 ").append(dependencies.size()).append(" 项，请逐项核对固定修订与本地副本。");
        } catch (NoSuchFileException missing) {
            text.append("尚未发现。自动研究可生成依赖清单。");
        } catch (IOException e) {
            text.append("请补齐或核对 lake-manifest.json，检查依赖名称缺失或重复，并恢复锁定的依赖版本。");
        }
    }

    private static void addName(Set<String> names, JsonNode name) throws IOException {
        if (!name.isTextual() || name.textValue().isBlank() || !names.add(name.textValue())) throw new IOException();
    }

    private static void addNames(Set<String> names, JsonNode entries) throws IOException {
        if (!entries.isArray()) throw new IOException();
        for (var entry : entries) addName(names, entry);
    }

    private static String module(JsonNode name) throws IOException {
        if (!name.isTextual() || name.textValue().length() > 256
                || !name.textValue().matches("[\\p{L}_][\\p{L}\\p{N}_']*(\\.[\\p{L}_][\\p{L}\\p{N}_']*)*")) {
            throw new IOException();
        }
        return name.textValue();
    }

    private static String source(Path root, String module) {
        try {
            String relative = "lean/" + module.replace('.', '/') + ".lean";
            Path file = root.resolve(relative);
            var attrs = RecoveryFiles.attributes(file);
            RecoveryFiles.fileKey(file);
            if (!attrs.isRegularFile()) throw new IOException();
            if (!exactSpelling(root, file, relative)) return "模块文件名或目录大小写不符，请对照比较器配置修正";
            return attrs.size() > 0 ? "已发现源码，内容待核" : "源码为空";
        } catch (NoSuchFileException absent) {
            return "未找到可读源码，已有文件请核对模块文件名和目录大小写";
        } catch (IOException e) {
            return "未找到可读源码";
        }
    }

    // On Windows Path.equals ignores case. Compare the actual spelling after rejecting
    // links, just as the local proof verifier does before a Linux replay.
    private static boolean exactSpelling(Path root, Path file, String relative) throws IOException {
        return root.toRealPath().relativize(file.toRealPath()).toString().replace('\\', '/').equals(relative);
    }

    private static JsonNode json(Path root, String name) throws IOException {
        Path file = root.resolve(name);
        var node = JSON.readTree(RecoveryFiles.read(file, Formalization.readBudget()));
        if (node == null || !node.isObject() || !exactSpelling(root, file, name)) throw new IOException();
        return node;
    }
}
