package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Native-only editor. No tool discovery, installation, account access or proof execution. */
final class StudioProofSettings {
    private static final String DISTRIBUTION = "WSL发行版=";
    private static final String ROOT = "工具链根目录=";
    private static final String FORMAT = "未保存。请保留 WSL发行版= 和 工具链根目录= 两行，按顺序填写。";
    private static final String LINUX = """
            Linux 使用 Elan 已安装的工具链。请先在「研究记录 → 固定 Lean」核对本篇版本。
            工具链默认位于 ~/.elan/toolchains。自定义安装可在启动游戏前设置绝对路径 ELAN_HOME。
            请使用与论文目录分开的实际目录，备齐 bin、lib 和支持嵌套隔离的 bubblewrap。
            这里无需 WSL 设置。打开说明不会安装、启动工具或修改版本。
            只在本机进行 Lean 与 Palomar Comparator 检查，不代表 Palomar 官方核验。
            """;

    private StudioProofSettings() {}

    static void open(ResearchSession session, Path profile) {
        if (File.separatorChar == '\\') {
            editWindows(session, profile);
        } else if ("Linux".equals(System.getProperty("os.name"))) {
            session.reportFromHere(LINUX);
            session.reportTitle = "证明环境 · Linux";
            session.message = "重放时按本篇版本锁查找工具链。本页只提供说明，未运行核验。";
        } else {
            session.message = "本机证明环境支持 Windows 的专用 WSL 2 和原生 Linux。未运行核验。";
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
        session.edit("证明环境 · Windows / WSL 2 · 仅保存在本机，保存只检查格式",
                template(previous), form -> session.message = session.researchInProgress()
                        ? "未保存。研究任务已开始，请稍后重新打开「证明环境」。"
                        : save(profile, previous, form));
    }

    private static String template(Optional<ProofEnvironment> previous) {
        String status = ProofEnvironment.overridden()
                ? """
                  # 启动参数优先。缺项或无效时不会改用下方设置。
                  # 要使用下方设置，请移除 laevateinn.proof.wsl 和 laevateinn.proof.toolchain 启动属性后重启。
                  """
                : "# 请填写可信的专用 WSL 2 发行版和其中的工具链根目录。\n";
        return status + DISTRIBUTION + previous.map(ProofEnvironment::distribution).orElse("") + "\n"
                + ROOT + previous.map(ProofEnvironment::toolchainRoot).orElse("") + "\n" + """
                # 两项一起填写，或一起留空清除本机设置。示例为 LeanProof 和 /opt/lean。
                # 发行版名最长 64 字符，以英文字母或数字开头，可另用点、下划线和连字符。
                # 根目录须在 /opt/ 或 /usr/local/ 下，末尾不加 /、/bin 或 /lib。请勿粘贴命令。
                # 路径最长 1024 字符。每段限 255 个英文字母、数字、下划线、加号、点或连字符，不能以点或连字符开头。
                # 请预先备好支持嵌套隔离的 bubblewrap 和与本篇版本锁一致的 Linux 工具链。
                # 保存不启动 WSL，不安装或检查程序，也不改变新论文默认版本或本篇版本锁。
                # 后续仅在本机运行 Lean 与 Palomar Comparator，不代表 Palomar 官方核验。
                """;
    }

    private static String save(Path profile, Optional<ProofEnvironment> previous, String form) {
        if (form == null || form.length() > 4096) return FORMAT;
        String text = form.replace("\r\n", "\n");
        if (text.indexOf('\r') >= 0) return FORMAT;
        var lines = text.lines().filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        if (lines.size() != 2 || !lines.getFirst().startsWith(DISTRIBUTION) || !lines.getLast().startsWith(ROOT)) {
            return FORMAT;
        }
        String distribution = lines.getFirst().substring(DISTRIBUTION.length());
        String root = lines.getLast().substring(ROOT.length());
        boolean empty = distribution.matches(" *");
        if (empty != root.matches(" *")) return "未保存。两项须同时填写，清除本机设置时请同时留空。";
        Optional<ProofEnvironment> next;
        try {
            next = empty ? Optional.empty() : Optional.of(new ProofEnvironment(distribution, root));
        } catch (IllegalArgumentException invalid) {
            // ProofEnvironment only returns fixed, field-specific advice. Never echo raw editor contents.
            return "未保存。" + invalid.getMessage();
        }
        try {
            ProofEnvironment.save(profile, previous, next);
        } catch (IOException | RuntimeException conflict) {
            return "未能确认保存。档案可能已变化或无法写入，请重新打开「证明环境」核对。";
        }
        String action = empty ? "已清除档案中的 WSL 设置。" : "已保存本机证明环境。";
        return action + (ProofEnvironment.overridden() ? "本次仍以启动参数为准。" : "") + "未启动 WSL，未运行核验。";
    }
}
