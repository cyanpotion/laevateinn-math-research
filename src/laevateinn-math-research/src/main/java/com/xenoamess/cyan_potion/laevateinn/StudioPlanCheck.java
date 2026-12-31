package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Path;

/** One fixed example, bound to the account, model and connection selected on the desktop. */
final class StudioPlanCheck {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487);
    private final Profile owner;
    private final int position;
    private final Advisor.Choice model;
    private final boolean codexInstalled;
    private final StudioExecution reviewedSettings;
    private boolean codex;
    private boolean submitted;
    private boolean stopped;
    private String result = "";
    private String detail = "";

    private StudioPlanCheck(Profile owner, int position, Advisor.Choice model, boolean codexInstalled,
                            StudioExecution settings) {
        this.owner = owner;
        this.position = position;
        this.model = model;
        this.codexInstalled = codexInstalled;
        reviewedSettings = settings;
        codex = settings.codex(StudioExecution.Feature.TEST);
    }

    static boolean available(ResearchSession room) {
        var rows = room.advisor.profiles();
        int position = StudioAccounts.chatPosition(rows);
        return position > 0 && rows.get(position - 1).selected() && !room.advisor.listModels().isEmpty();
    }

    static StudioPlanCheck preview(ResearchSession room) {
        if (room.researchInProgress() || !available(room)) {
            room.message = "请先等当前任务结束，并在账号管理中核对首选账号。";
            return null;
        }
        try {
            // Keep the exact settings in case they change while the notice or route picker is open.
            var settings = new StudioExecution(room.profile);
            if (settings.damaged() || !room.execution.current()) {
                room.message = "推理设置已变化或损坏。请重新打开游戏后核对。未发送测试。";
                return null;
            }
            var rows = room.advisor.profiles();
            return new StudioPlanCheck(StudioConsent.previewAccount(rows), StudioAccounts.chatPosition(rows),
                    room.advisor.resolveChoice(null), room.codex.installed(), settings);
        } catch (Advisor.Notice | StudioConsent.Unavailable invalid) {
            room.message = invalid.getMessage();
            return null;
        }
    }

    private boolean canChooseRoute() {
        return reviewedSettings.debugEnabled() && (codexInstalled || codex);
    }

    boolean needsPanel() {
        return codex && !codexInstalled || canChooseRoute();
    }

    void chooseCodex(boolean enabled) {
        if (!reviewedSettings.debugEnabled()) throw new IllegalArgumentException();
        if (submitted || enabled && !codexInstalled) throw new IllegalStateException();
        codex = enabled;
    }

    String detail() { return detail; }

    boolean pending() { return submitted && result.isEmpty(); }

    void stop() {
        if (!pending()) throw new IllegalStateException();
        stopped = true;
    }

    void confirm(ResearchSession room) {
        if (submitted || room.researchInProgress() || codex && !codexInstalled) throw new IllegalStateException();
        submitted = true;
        room.async(codex ? "正在通过原版 Codex 测试连接…" : "正在测试 ChatGPT 方案连接…", () -> {
            try {
                Path executable = null;
                if (codex) {
                    // Hashing the bundled executable and starting the native process both belong off the UI thread.
                    try {
                        executable = room.codex.verified();
                    } catch (IOException missing) {
                        return () -> finish("未启动 Codex", "原版 Codex 文件未通过校验。请返回设置点「检查 Codex」，本次未发送。");
                    }
                }
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!reviewedSettings.current() || !codex && !room.execution.debugEnabled()) {
                    return () -> finish("未发送测试", "推理设置已变化或无法读取。请重新打开游戏后再测试。");
                }
                boolean correct = codex ? room.advisor.checkCodexPlan(owner, model, executable,
                        room.profile.resolve("codex-checks"), room.network) : room.advisor.checkPlan(owner, model);
                return () -> finish("已收到完整回复", correct ? "例题核对通过，回答为 12。" : "返回内容与预期的整数 12 不符。");
            } catch (ResearchAgent.RoundFailure failure) {
                String message = failure.usageLimited() ? "已达到用量上限。请在「管理用量」核对原账号。"
                        : failure.rateLimited() ? "Codex 请求受限。请先等待或核对用量，当前无法确认余额。"
                        : failure.delivery() == ResearchAgent.Delivery.UNKNOWN
                        ? "无法确认请求是否已送达。请先核对用量，再决定是否重新测试。"
                        : "未收到完整的 Codex 回复。请核对模型、账号授权和网络。";
                return () -> finish("测试未完成", message);
            } catch (Advisor.Notice notice) {
                return () -> finish("测试未完成", notice.getMessage());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return () -> finish("测试已中断", "未确认本次结果。");
            } catch (IOException | RuntimeException failure) {
                return () -> finish("测试未完成", "请核对授权、模型和网络连接。");
            }
        });
    }

    private void finish(String title, String explanation) {
        result = stopped ? "已停止等待" : title;
        detail = stopped ? "服务可能已收到请求。请在「管理用量」中核对。" : explanation;
    }

    void paint(StudioCanvas c) {
        c.accountPanel();
        c.text("ChatGPT  方案连接", 96, 231, 19, GOLD);
        c.g.setColor(RULE);
        if (!submitted && canChooseRoute()) {
            c.text("仅本次", 340, 231, 17, MUTED);
            method(c, 428, "直连 Responses", "account_test_responses", !codex);
            method(c, 636, "原版 Codex", "account_test_codex", codex);
        } else {
            c.g.drawLine(290, 224, 581, 224);
            String route = codex ? "原版 Codex " + CodexAppServer.REQUIRED_VERSION : "直连 Responses";
            c.text(route, 826 - c.width(route, 20), 231, 20, GOLD);
        }
        boolean missing = codex && !codexInstalled;
        c.title(missing ? "未找到原版 Codex" : !submitted ? "用一道例题测试连接"
                        : pending() ? stopped ? "正在停止…" : "等待完整回复…" : result,
                94, 298, 36, INK);
        String alias = StudioAccounts.accountAlias(owner, c.metrics(21));
        c.lines("第 " + position + " 位账号" + (alias.isEmpty() ? "" : "    /    " + alias),
                96, 343, 720, 21, 1, GOLD);
        c.lines("模型    " + model.slug() + "    ·    " + model.effort(), 96, 380, 720, 19, 1, INK);
        c.g.setColor(new Color(0xEEE3CB));
        c.g.fillRoundRect(96, 402, 730, 70, 14, 14);
        c.text(Advisor.CHECK_INPUT, 117, 446, 22, INK);
        if (missing) {
            c.text("请返回「研究设置」点「检查 Codex」。", 96, 516, 20, INK);
            c.text("尚未发送例题。若文件缺失，请重新解压完整发行包。", 96, 555, 19, MUTED);
            c.disabledButton("Codex 不可用", 96, 613, 352, 54);
        } else if (!submitted) {
            if (codex) {
                c.text("附加指令    " + Advisor.CODEX_CHECK_INSTRUCTIONS, 96, 509, 20, INK);
                c.text("只读会话，不附论文、规范或聊天记录。不开启搜索和 Shell。", 96, 542, 19, MUTED);
                c.text("游戏只启动一轮。Codex 可能在本轮内重试，额外消耗 ChatGPT 方案用量。", 96, 574, 19, MUTED);
            } else {
                c.text("仅发送这道例题，不附论文、研究规范或聊天记录。", 96, 516, 20, INK);
                c.text("本次只调用一次 Responses，可能消耗 ChatGPT 方案用量或额度。", 96, 555, 19, MUTED);
            }
            c.button("account_test_send", "测试所选通道", 96, 613, 352, 54, true, true);
        } else if (pending()) {
            c.text(codex ? "Codex 本轮可能重试。停止等待后，已发送的请求仍可能计入用量。"
                    : "不会自动重试。停止等待后，已发送的请求仍可能计入用量。", 96, 516, 20, MUTED);
            if (!stopped) c.button("account_test_stop", "停止等待", 474, 613, 352, 54, false, true);
            return;
        } else {
            c.lines(detail(), 96, 505, 720, 20, 2, INK);
            // Keep both actions clear of the previous send and stop buttons on a double click.
            c.button("account_usage", "管理用量", 96, 551, 352, 54, false, true);
            c.text(codex ? "只测试原版 Codex 的一次只读推理。实际用量以官方记录为准。"
                    : "仅检查 Responses 连接。实际用量以官方记录为准。", 96, 655, 18, MUTED);
        }
        c.button("account_test_back", "返回设置", 474, submitted ? 551 : 613, 352, 54, submitted, true);
    }

    private static void method(StudioCanvas c, int x, String name, String id, boolean selected) {
        if (!selected) {
            c.button(id, name, x, 202, 190, 44, false, true);
            return;
        }
        c.g.setColor(new Color(0xF6DB9E));
        c.g.fillRoundRect(x, 202, 190, 44, 14, 14);
        c.g.setColor(RULE);
        c.g.drawRoundRect(x, 202, 189, 43, 14, 14);
        c.text(name, x + (190 - c.width(name, 22)) / 2, 232, 22, INK);
    }
}
