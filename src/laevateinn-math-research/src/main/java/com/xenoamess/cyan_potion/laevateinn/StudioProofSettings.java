package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Native-only editor. No tool discovery, installation, account access or proof execution. */
final class StudioProofSettings {
    static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String DISTRIBUTION = "WSL发行版=";
    private static final String ROOT = "工具链根目录=";
    private static final String FORMAT = "未保存。请保留 WSL发行版= 和 工具链根目录= 两行，按顺序填写。";
    static final String LINUX = """
            请先在「研究记录 → 固定 Lean」核对本篇版本。默认查找 Elan 中已安装的同版工具链。
            Linux 默认使用 /usr/bin/bwrap 隔离重放。没有 bubblewrap 或默认程序不可执行时，原生检查本版受限证明草案。
            可用启动属性 laevateinn.proof.nativeRoot 指定含 bin 和 lib 的绝对根目录，优先使用原生检查。
            原生运行没有沙箱，请只选择你信任且与论文目录分开的工具链。无需 WSL 设置。
            打开说明不会安装或启动工具。实际重放会记录隔离方式。盘点不出具回执，本机检查不代表 Palomar 官方核验。
            """;

    private StudioProofSettings() {}

    static void open(ResearchSession session, Path profile) {
        if (File.separatorChar == '\\') {
            editWindows(session, profile);
        } else if ("Linux".equals(System.getProperty("os.name"))) {
            session.reportFromHere(ReportText.display(session.language, () -> paperNotice(session) + reportText(LINUX)));
            session.reportTitle = "证明环境 · Linux";
            session.message = "重放时按本篇版本锁查找工具链。本页只提供说明，未运行核验。";
        } else {
            session.message = "本机证明环境支持 Windows 和 Linux。未运行核验。";
        }
    }

    static void editWindows(ResearchSession session, Path profile) {
        Optional<ProofEnvironment> previous;
        try {
            previous = ProofEnvironment.load(profile);
        } catch (IOException | RuntimeException invalid) {
            session.message = "未能安全读取证明环境。请核对本机档案和权限，原设置已保留。";
            return;
        }
        String title = session.language.caption("证明环境 · Windows · 可选 WSL 2 隔离 · 仅保存在本机，保存只检查格式");
        String initial = ReportText.display(session.language, () -> template(previous, paperNotice(session)));
        session.edit(title, initial, form -> session.message = ReportText.display(session.language,
                () -> session.researchInProgress()
                        ? reportText("未保存。研究任务已开始，请稍后重新打开「证明环境」。")
                        : save(profile, previous, form)));
    }

    private static String paperNotice(ResearchSession session) {
        var paper = session.paper;
        if (paper == null || session.run == null || !paper.id().equals(session.run.id())) return "";
        try {
            if (!paper.equals(session.notebook.store().open(paper.id()))) return "";
            var pin = LeanToolchains.readLock(paper.directory()).map(LeanToolchains::choose);
            if (pin.isEmpty()) return reportText("上次打开的论文尚未固定 Lean。\n");
            var choice = pin.get();
            return reportText("上次打开的论文已锁定 ") + choice.version() + (choice.prerelease() ? reportText("（预发布版）") : "") + reportText("。\n");
        } catch (IOException | SecurityException unavailable) {
            // A stale paper or uncertain lock must not supply a version or block profile editing.
            return "";
        }
    }

    private static String template(Optional<ProofEnvironment> previous, String paper) {
        String status = launchNotice(false);
        return (status.isEmpty() ? "" : "# " + status + "\n") + (paper.isEmpty() ? "" : "# " + paper) + reportText("""
                # 同一档案的所有论文共用这对 WSL 设置。换篇后请核对工具链是否与该篇版本锁一致。
                # Windows 默认用 Elan 中与本篇锁定版本相同的工具链，原生检查受限证明草案。
                # 原生运行没有沙箱，请只使用你信任的工具链。可用启动属性 laevateinn.proof.nativeRoot 指定绝对根目录。
                # 该属性优先于档案设置，不能与 laevateinn.proof.wsl 或 laevateinn.proof.toolchain 同时指定。
                # 如需隔离，成对填写下方 WSL 2 设置。选用隔离后若检查失败，不会自动切回原生。
                """) + reportText(DISTRIBUTION) + previous.map(ProofEnvironment::distribution).orElse("") + "\n"
                + reportText(ROOT) + previous.map(ProofEnvironment::toolchainRoot).orElse("") + "\n" + reportText("""
                # 两项一起填写，或一起留空清除本机设置。示例为 LeanProof 和 /opt/lean。
                # 发行版名最长 64 字符，以英文字母或数字开头，可另用点、下划线和连字符。
                # 根目录须在 /opt/ 或 /usr/local/ 下，末尾不加 /、/bin 或 /lib。请勿粘贴命令。
                # 路径最长 1024 字符。每段限 255 个英文字母、数字、下划线、加号、点或连字符，不能以点或连字符开头。
                # 选用 WSL 2 时，请在发行版内备好支持嵌套隔离的 bubblewrap 和与本篇版本锁一致的 Linux 工具链。
                # 保存不启动 WSL，不安装或检查程序，也不改变新论文默认版本或本篇版本锁。
                # 重放会记录实际隔离方式。Lean 与 Palomar Comparator 本机检查不代表 Palomar 官方核验。
                """);
    }

    private static String launchNotice(boolean saved) {
        if (System.getProperty(NATIVE_ROOT) != null) {
            return ProofEnvironment.overridden()
                    ? reportText("原生与 WSL 启动参数冲突，请保留一种方式后重启。")
                    : reportText("已指定原生工具链，本次优先使用启动参数，忽略档案中的 WSL 设置。");
        }
        if (!ProofEnvironment.overridden()) return "";
        return saved ? reportText("本次仍以启动参数为准。") : reportText("WSL 启动参数优先。缺项或无效时不会改用下方设置。");
    }

    private static String save(Path profile, Optional<ProofEnvironment> previous, String form) {
        if (form == null || form.length() > 4096) return reportText(FORMAT);
        String text = form.replace("\r\n", "\n");
        if (text.indexOf('\r') >= 0) return reportText(FORMAT);
        var lines = text.lines().filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        String distributionLabel = reportText(DISTRIBUTION);
        String rootLabel = reportText(ROOT);
        if (lines.size() != 2 || !lines.getFirst().startsWith(distributionLabel) || !lines.getLast().startsWith(rootLabel)) {
            return reportText(FORMAT);
        }
        String distribution = lines.getFirst().substring(distributionLabel.length());
        String root = lines.getLast().substring(rootLabel.length());
        boolean empty = distribution.matches(" *");
        if (empty != root.matches(" *")) return reportText("未保存。两项须同时填写，清除本机设置时请同时留空。");
        Optional<ProofEnvironment> next;
        try {
            next = empty ? Optional.empty() : Optional.of(new ProofEnvironment(distribution, root));
        } catch (IllegalArgumentException invalid) {
            // ProofEnvironment only returns fixed, field-specific advice. Never echo raw editor contents.
            return reportText("未保存。") + reportText(invalid.getMessage());
        }
        try {
            ProofEnvironment.save(profile, previous, next);
        } catch (IOException | RuntimeException conflict) {
            return reportText("未能确认保存。档案可能已变化或无法写入，请重新打开「证明环境」核对。");
        }
        String action = empty ? reportText("已清除档案中的 WSL 设置。") : reportText("已保存本机证明环境。");
        return action + launchNotice(true) + reportText("未启动 WSL，未运行核验。");
    }
}
