package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** The open paper and its research journal share a desk, including for read-only editions. */
final class StudioDesk {
    private static final Color INK = new Color(0x143e37);
    private static final Color GOLD = new Color(0xa76e27);
    private static final Color MUTED = new Color(0x52665c);
    private static final Color RULE = new Color(0xd0bd95);
    private static final String[] STEPS = {"选题", "开题与初稿", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架"};

    private StudioDesk() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        boolean latest = s.edition == s.paper.versions().size();
        boolean editable = latest && s.kind == Notebook.Kind.NOTES && s.run != null;
        readingPane(c, s, editable);
        c.g.setColor(RULE);
        c.g.drawLine(730, 128, 730, 710);

        String category = switch (s.kind) {
            case NOTES -> "研究笔记";
            case IMPORTED -> "导入的 PDF";
            case COMPLETED -> "已上架论文";
        };
        String edition = !latest ? "旧版只读" : editable ? "本机草稿" : "只读";
        c.text(category, 764, 139, 17, GOLD);
        c.text(edition, 764, 163, 16, MUTED);
        c.button("paper_tools", "工具", 908, 121, 98, 45, false, false);
        if (s.edition > 1) c.button("diff", "对比前版", 1205, 213, 153, 42, false, false);
        c.button("folder", "打开目录", 1220, 121, 138, 45, false, true);
        c.lines(s.paper.title(), 762, 199, 596, 28, s.edition > 1 ? 1 : 2, INK);
        c.g.setColor(RULE);
        c.g.drawLine(764, 266, 1358, 266);

        if (s.kind == Notebook.Kind.IMPORTED) {
            imported(c, s);
            return;
        }
        c.title("研究问题", 764, 303, 23, GOLD);
        c.lines(s.question.isBlank() ? "本篇没有关联题卡。" : s.question, 764, 342, 594, 20, 3, INK);
        c.g.setColor(RULE);
        c.g.drawLine(764, 421, 1358, 421);
        c.title("研究进展", 764, 461, 23, GOLD);
        if (s.run == null) {
            c.lines("缺少开题记录。请打开论文目录，核对本机文件。", 764, 505, 594, 19, 2, MUTED);
            return;
        }

        ResearchRun run = s.run;
        var status = run.status();
        c.text("第 " + run.step() + " 步   " + STEPS[run.step()] + "   ·   " + label(status), 764, 501, 21, INK);
        c.text("第 " + run.group() + " 组     " + run.used() + " / " + run.limit()
                + " 次请求      本地指令 " + run.instructions().size() + " 条", 764, 537, 17, MUTED);
        if (!editable) {
            String hint = latest ? "已上架的论文仅供阅读。仍需核对结论和引用。"
                    : "正在阅读旧版。翻到最新版本后，可继续处理本篇。";
            c.lines(hint, 764, 617, 594, 19, 2, MUTED);
            return;
        }
        if (status == ResearchRun.Status.READY) {
            c.button("pause", "暂停研究", 1220, 458, 138, 45, false, false);
        } else if (status == ResearchRun.Status.PAUSED) {
            c.button("resume", "恢复研究", 1220, 458, 138, 45, false, false);
        }
        c.button("edit", s.edition == 0 ? "写英文草稿" : "编辑草稿", 764, 578, 180, 52, true, true);
        if (status != ResearchRun.Status.FAILED) {
            c.button("note", "留下指令", 959, 578, 166, 52, false, true);
        }
        if (status == ResearchRun.Status.READY && s.progress.isEmpty()) {
            c.button("discuss", "请博士提建议", 1140, 578, 218, 52, false, true);
            c.button("codex", "Codex 讨论", 1179, 643, 179, 45, false, true);
        }
        c.text("草稿在本机生成纯文本预览，未编译 TeX。", 764, 672, 17, MUTED);
        c.text("Codex 只读讨论可插话，不检索、不改稿。", 764, 703, 17, MUTED);
    }

    private static void readingPane(StudioCanvas c, ResearchSession s, boolean editable) {
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.setColor(new Color(0xe9e0ca));
            g.fillRoundRect(74, 120, 628, 536, 14, 14);
            int w = 372, h = 514;
            if (s.pdf != null) {
                double scale = Math.min(604.0 / s.pdf.getWidth(), 514.0 / s.pdf.getHeight());
                w = Math.max(1, (int) Math.round(s.pdf.getWidth() * scale));
                h = Math.max(1, (int) Math.round(s.pdf.getHeight() * scale));
            }
            int x = 388 - w / 2, y = 388 - h / 2;
            g.setColor(new Color(0x273e271e, true));
            g.fillRect(x + 3, y + 4, w, h);
            if (s.pdf != null) {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(s.pdf, x, y, w, h, null);
            } else {
                g.setColor(new Color(0xfffcf0));
                g.fillRect(x, y, w, h);
                g.setColor(INK);
                g.fillPolygon(new int[]{234, 264, 264, 249, 234}, new int[]{131, 131, 202, 190, 202}, 5);
                g.setColor(RULE);
                for (int line = 402; line < 610; line += 34) g.drawLine(236, line, 540, line);
                c.title(editable ? "第一份草稿" : "暂无书页", 236, 266, 29, INK);
                c.lines(editable ? "点右侧的「写英文草稿」，首行写标题，换行后写正文。"
                        : "可打开目录查看本机保存的资料。", 236, 321, 302, 19, 3, MUTED);
            }
        } finally {
            g.dispose();
        }
        if (s.pages > 0) {
            c.area("reader_page", 74, 120, 628, 536, false);
            c.button("reader", "放大阅读", 1018, 121, 174, 45, true, false);
            if (s.page > 0) c.button("previous", "上一页", 74, 670, 96, 44, false, false);
            if (s.page + 1 < s.pages) c.button("next", "下一页", 268, 670, 96, 44, false, false);
            String page = (s.page + 1) + " / " + s.pages;
            c.text(page, 219 - 4 * page.length(), 698, 16, INK);
        }
        int versions = s.paper.versions().size();
        if (versions > 0) {
            if (s.edition > 1) c.button("older", "上一版", 412, 670, 96, 44, false, false);
            if (s.edition < versions) c.button("newer", "下一版", 606, 670, 96, 44, false, false);
            String version = "第 " + s.edition + " 版";
            c.text(version, 549 - 4 * version.length(), 698, 16, GOLD);
        }
    }

    private static void imported(StudioCanvas c, ResearchSession s) {
        c.title("本机阅读", 764, 321, 26, INK);
        c.text("第 " + (s.page + 1) + " 页，共 " + s.pages + " 页", 764, 364, 20, MUTED);
        c.g.setColor(RULE);
        c.g.fillRect(764, 394, 594, 3);
        c.g.setColor(GOLD);
        c.g.fillRect(764, 394, Math.round(594f * (s.page + 1) / Math.max(1, s.pages)), 3);
        c.lines("这里展示的是本机保存的 PDF 副本。原件仍在导入时的位置，导入不会启动研究。", 764, 459,
                594, 20, 3, INK);
        if (s.pages > 1) c.text("按左右方向键翻页。", 764, 554, 18, MUTED);
    }

    private static String label(ResearchRun.Status status) {
        return switch (status) {
            case READY -> "就绪";
            case PENDING -> "等待回复";
            case UNKNOWN -> "等待核对";
            case BLOCKED -> "等待处理";
            case PAUSED -> "已暂停";
            case STOPPED -> "已停止";
            case LIMIT -> "达到本组上限";
            case COLLISION -> "发现撞题";
            case SHELVED -> "已上架";
            case POOL -> "已收入思维池";
            case FAILED -> "已终止";
        };
    }
}
