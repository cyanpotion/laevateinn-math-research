package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Path;
import java.util.TreeMap;

/** Private paths, names and excerpts belong only in the desktop editor, never in a room report. */
final class StudioRuleLibrary {
    private static final Color INK = new Color(0x143E37), MUTED = new Color(0x51645B),
            BRASS = new Color(0x93602C), RULE = new Color(0xD5C297);
    private static final String BUSY = "请等当前任务结束，再打开规范设置。";

    private StudioRuleLibrary() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.title(c.tr("ui.ruleLibrary.researchSpecificationsDatabase"), 80, 160, 35, INK);
        c.button("rule_back", c.tr("caption.keymap.settings"), 662, 118, 157, 46, false, false);
        boolean idle = !s.researchInProgress();
        c.text(idle ? c.tr("ui.ruleLibrary.theBuiltInSpecificationsAre") : BUSY, 82, 202, 19, MUTED);
        row(c, 246, "01", c.tr("caption.form.privateSpecificationDirectory"), c.tr("ui.ruleLibrary.reSelectingTheDirectoryWill"),
                "rule_choose", c.tr("caption.pathPicker.selectTheDirectory"), idle);
        row(c, 338, "02", c.tr("ui.ruleLibrary.approvalStepByStep"), c.tr("ui.ruleLibrary.previewByRowOnlyThose"),
                "rule_preview", c.tr("ui.ruleLibrary.previewExcerpt"), idle);
        row(c, 430, "03", c.tr("ui.ruleLibrary.currentSettings"), c.tr("ui.ruleLibrary.inTheLocalWindowYou"),
                "rule_status", c.tr("ui.ruleLibrary.viewSettings"), idle);
        row(c, 522, "04", c.tr("ui.ruleLibrary.revokeApproval"), c.tr("ui.ruleLibrary.revokedAllApprovalsForThe"),
                "rule_revoke", c.tr("ui.ruleLibrary.revokeApproval"), idle);
        row(c, 614, "05", c.tr("ui.ruleLibrary.returnToBuiltInSpecifications"), c.tr("ui.ruleLibrary.clearThePrivateDirectoryOption"),
                "rule_bundled", c.tr("ui.ruleLibrary.restoreBuiltInSettings"), idle);
        c.lines(c.tr("ui.ruleLibrary.theSettingItselfDoesNot"), 84, 707, 733, 17, 1, BRASS);
    }

    private static void row(StudioCanvas c, int y, String number, String title, String hint,
                            String id, String button, boolean idle) {
        c.g.setColor(RULE);
        c.g.drawLine(82, y - 20, 818, y - 20);
        c.text(number, 84, y + 9, 17, BRASS);
        c.title(title, 132, y + 10, 23, INK);
        c.lines(hint, 132, y + 43, 503, 18, 1, MUTED);
        if (idle) c.button(id, button, 655, y - 3, 164, 48, id.equals("rule_preview"), true);
    }

    private static boolean ready(ResearchSession s) {
        if (s.screen != ResearchSession.Screen.RULE_LIBRARY || s.editor == null
                || DesktopPaths.automated(s.profile) || s.quitting()) return false;
        if (!s.researchInProgress()) return true;
        s.message = BUSY;
        return false;
    }

    static void handle(ResearchSession s, Path home, String id) {
        if (!ready(s)) return;
        var selection = new RuleSelection(home, s.profile);
        switch (id) {
            case "rule_choose" -> s.editDirectory("选择私人规范目录  ·  选定后替换来源并清除已有核准。",
                    "", false, value -> local(s, "请选择可读取的独立本机目录。", () -> {
                        selection.choosePrivate(Path.of(value.strip()));
                        return () -> s.message = "已选择私人规范目录。请逐个文件预览并核准所需段落。";
                    }));
            case "rule_preview" -> s.edit("预览摘录  ·  首行填规范文件相对路径，目录用 / 分隔。第二行填从 1 开始的行号，如 2,4-6。请保留未选段落。",
                    "", value -> local(s, "无法预览。请核对私人目录、相对路径和行号，避免选取全文或私人资料。", () -> {
                        var lines = value.strip().lines().toList();
                        if (lines.size() != 2) return () -> s.message = "请分两行填写相对路径和行号。";
                        var preview = selection.preview(lines.getFirst(), lines.getLast());
                        return () -> confirm(s, selection, preview);
                    }));
            case "rule_status" -> local(s, "无法读取规范设置。请检查本机档案，或明确选择恢复内置。", () -> {
                String shown = status(selection.status());
                return () -> s.edit("规范设置  ·  仅供本机查看，修改不会保存", shown, ignored -> {});
            });
            case "rule_revoke" -> s.edit("撤销核准  ·  填写已核准的文件相对路径。确认后撤销该文件的全部段落。",
                    "", value -> local(s, "未能撤销。请在「查看设置」核对文件相对路径。", () -> {
                        selection.revoke(value.strip());
                        return () -> s.message = "已撤销该文件的核准。其他文件保持原有设置。";
                    }));
            case "rule_bundled" -> s.edit("恢复内置  ·  清除私人规范目录选择和全部核准。确认请填写「恢复内置」。",
                    "", value -> {
                        if (!"恢复内置".equals(value.strip())) {
                            s.message = "保留原有规范设置。";
                            return;
                        }
                        local(s, "无法恢复内置规范，请核对本机档案权限。", () -> {
                            selection.useBundled();
                            return () -> s.message = "已恢复内置规范，原有私人规范文件保留。";
                        });
                    });
            default -> throw new IllegalArgumentException();
        }
    }

    private static String status(RuleSelection.Status status) {
        if (!status.isPrivate()) return "当前使用内置规范。";
        var text = new StringBuilder("私人规范目录\n").append(status.root())
                .append("\n\n已核准的文件及行号  ·  使用前会重新核对文件\n");
        if (status.approvals().isEmpty()) text.append("尚未核准任何段落。");
        for (var item : new TreeMap<>(status.approvals()).entrySet()) {
            text.append(item.getKey()).append("    ").append(item.getValue()).append('\n');
        }
        return text.toString();
    }

    private static void confirm(ResearchSession s, RuleSelection selection, RuleSelection.Preview preview) {
        String shown = "文件  " + preview.file() + "\n行号  " + preview.ranges() + "\n\n" + preview.text();
        s.edit("核对摘录  ·  允许后续研究请求使用以下段落，会替换该文件的旧核准。保留全文，在末尾另起一行填写「核准」。",
                shown, value -> {
            if (!value.replace("\r\n", "\n").equals(shown + "\n核准")) {
                s.message = "未核准。请保留预览原文，在末尾另起一行填写「核准」。";
                return;
            }
            local(s, "未能保存核准。规范文件或设置可能已变化，请重新预览。", () -> {
                selection.approve(preview);
                return () -> s.message = "已保存本次摘录核准，尚未发送研究请求。";
            });
        });
    }

    private static void local(ResearchSession s, String failure, ResearchSession.Job operation) {
        if (!ready(s)) return;
        s.async("正在本机核对规范设置…", () -> {
            Runnable result;
            try {
                result = operation.execute();
            } catch (IOException | RuntimeException invalid) {
                // A filesystem or parser diagnostic may contain a private path or document.
                result = () -> s.message = failure;
            }
            Runnable done = result;
            return () -> {
                if (ready(s)) done.run();
            };
        });
    }
}
