package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;

import java.awt.Color;
import java.awt.FontMetrics;

/** Settings share four columns. Optional actions follow the controls that stay available. */
final class StudioSettingsPage {
    private static final int LEFT = 78, WIDTH = 181, GAP = 14, HEIGHT = 42;
    private static final int HALF = WIDTH * 2 + GAP, FULL = HALF * 2 + GAP;
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), FOIL = new Color(0xFFDD95);

    private StudioSettingsPage() { }

    static void draw(StudioCanvas c, ResearchSession s) {
        boolean ready = s.progress.isEmpty();
        boolean idle = ready && !s.researchInProgress();
        c.title("研究设置", LEFT, 155, 36, INK);
        action(c, 1, 120, "rule_library", "研究规范", false, false);
        action(c, 2, 120, "literature_watch", "文献跟踪", false, false);
        if (ready) action(c, 3, 120, "zenodo_settings", "Zenodo 令牌", false, true);

        section(c, "01", "本机档案", 195);
        if (ready) {
            action(c, 0, 209, "identity", "我的身份卡", true, true);
            action(c, 1, 209, "collection", "切换论文目录", false, true);
            action(c, 2, 209, "legacy_preview", "旧项目预检", false, true);
            if (idle) action(c, 3, 209, "copy_collection", "复制论文库", false, true);
        } else {
            c.text("当前操作结束后，可编辑身份卡或管理论文目录。", LEFT, 237, 18, MUTED);
        }
        c.text(fit(c.metrics(17), s.collection.toString(), FULL, true), LEFT, 278, 17, INK);

        section(c, "02", "研究环境", 319);
        if (ready) {
            action(c, 0, 333, "lean", "选择版本", false, true);
            action(c, 1, 333, "releases", "联网核对", false, true);
            action(c, 2, 333, "schedule", "研究调度", false, true);
            if (idle) action(c, 3, 333, "proof_settings", "证明环境", false, true);
        } else {
            c.lines(StudioResources.limits(s.schedule), LEFT, 361, FULL, 18, 1, MUTED);
        }
        String version = s.lean.version().equals("stable")
                ? "最新正式版 · " + s.releases.latestStable().orElse("待联网核对")
                : s.lean.version() + (s.lean.prerelease() ? " · 预发行" : "");
        c.lines("新论文的 Lean 版本    " + version, LEFT, 402, FULL, 18, 1, INK);

        section(c, "03", "ChatGPT 方案", 443);
        account(c, s, ready);
        c.lines("确认后才发送选中的资料。符合条件的请求会使用 ChatGPT 方案或额度。",
                LEFT, 639, FULL, 17, 1, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 654, LEFT + FULL, 654);
        c.lines("Codex " + CodexAppServer.REQUIRED_VERSION + "    ·    只读讨论    ·    Shell 关闭",
                LEFT, 695, HALF, 18, 1, GOLD);
        if (idle && StudioPlanCheck.available(s)) {
            action(c, 2, 666, "account_test", "测试方案连接", false, true);
        }
        if (ready) action(c, 3, 666, "verify_codex", "检查 Codex", false, true);
    }

    private static void account(StudioCanvas c, ResearchSession s, boolean ready) {
        var ai = s.advisor;
        boolean enabled = ai.planEnabled();
        boolean selectable = ready && !ai.listModels().isEmpty();
        action(c, 0, 457, "accounts", "账号管理", !enabled, false);
        action(c, 1, 457, "network", "网络代理", false, false);
        if (ready && enabled) {
            action(c, 2, 457, "models", "刷新模型", false, true);
            if (selectable) action(c, 3, 457, "step_models", "分步模型", false, true);
        }
        String status = StudioAccounts.settingsStatus(ai.profiles(), c.metrics(19));
        c.lines(status, LEFT, enabled ? 526 : 538, FULL, 19, 1, INK);
        if (enabled) c.lines(ai.usageHint(), LEFT, 551, FULL, 17, 1, MUTED);
        if (selectable) {
            preference(c, 0, "model", "模型", ai.model(), true);
            preference(c, 2, "effort", "推理", ai.effort(), false);
        } else {
            c.lines("模型偏好    " + ai.model(), LEFT, 593, HALF, 19, 1, INK);
            c.lines("推理强度    " + ai.effort(), LEFT + HALF + GAP, 593, HALF, 19, 1, INK);
        }
    }

    private static void preference(StudioCanvas c, int column, String id, String label, String value, boolean gold) {
        var metrics = c.metrics(17);
        String name = fit(metrics, value, HALF - 18 - metrics.stringWidth(label + "      ›"), false);
        c.button(id, label + "   " + name + "   ›", LEFT + column * (WIDTH + GAP), 564, HALF, HEIGHT, gold, false);
    }

    // Keep the directory name at the end of a long path and the leading part of a model choice.
    private static String fit(FontMetrics metrics, String value, int width, boolean tail) {
        if (metrics.stringWidth(value) <= width) return value;
        int index = tail ? value.length() : 0;
        String result = "…";
        while (tail ? index > 0 : index < value.length()) {
            index = value.offsetByCodePoints(index, tail ? -1 : 1);
            String next = tail ? "…" + value.substring(index) : value.substring(0, index) + "…";
            if (metrics.stringWidth(next) > width) break;
            result = next;
        }
        return result;
    }

    private static void action(StudioCanvas c, int column, int y, String id, String label, boolean gold, boolean nativeOnly) {
        c.button(id, label, LEFT + column * (WIDTH + GAP), y, WIDTH, HEIGHT, gold, nativeOnly);
    }

    private static void section(StudioCanvas c, String number, String title, int y) {
        c.g.setColor(INK);
        c.g.fillRoundRect(LEFT, y - 21, 42, 28, 9, 9);
        c.text(number, LEFT + 11, y - 1, 17, FOIL);
        c.title(title, LEFT + 55, y, 22, GOLD);
        int end = LEFT + FULL;
        c.g.setColor(RULE);
        c.g.drawLine(LEFT + 72 + c.g.getFontMetrics().stringWidth(title), y - 8, end - 5, y - 8);
        c.g.fillPolygon(new int[]{end - 10, end - 5, end, end - 5}, new int[]{y - 8, y - 13, y - 8, y - 3}, 4);
    }
}
