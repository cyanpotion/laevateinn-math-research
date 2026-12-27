package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;

import java.awt.Color;
import java.io.IOException;

/** One explicit desktop confirmation for one fixed, history-free Responses request. */
final class StudioPlanCheck {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487);
    private final Profile owner;
    private final int position;
    private final Advisor.Choice model;
    private boolean submitted;
    private boolean stopped;
    private String result = "";
    private String detail = "";

    private StudioPlanCheck(Profile owner, int position, Advisor.Choice model) {
        this.owner = owner;
        this.position = position;
        this.model = model;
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
            var rows = room.advisor.profiles();
            return new StudioPlanCheck(StudioConsent.previewAccount(rows), StudioAccounts.chatPosition(rows),
                    room.advisor.resolveChoice(null));
        } catch (Advisor.Notice | StudioConsent.Unavailable invalid) {
            room.message = invalid.getMessage();
            return null;
        }
    }

    String detail() { return detail; }

    boolean pending() { return submitted && result.isEmpty(); }

    void stop() {
        if (!pending()) throw new IllegalStateException();
        stopped = true;
    }

    void confirm(ResearchSession room) {
        if (submitted || room.researchInProgress()) throw new IllegalStateException();
        submitted = true;
        room.async("正在测试 ChatGPT 方案连接…", () -> {
            try {
                boolean correct = room.advisor.checkPlan(owner, model);
                return () -> finish("已收到完整回复", correct ? "例题核对通过，回答为 12。" : "返回内容与预期的整数 12 不符。");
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
        c.g.drawLine(290, 224, 826, 224);
        c.title(!submitted ? "用一道例题测试连接" : pending() ? stopped ? "正在停止…" : "等待完整回复…" : result,
                94, 298, 36, INK);
        String alias = StudioAccounts.accountAlias(owner, c.metrics(21));
        c.lines("第 " + position + " 位账号" + (alias.isEmpty() ? "" : "    /    " + alias),
                96, 343, 720, 21, 1, GOLD);
        c.lines("模型    " + model.slug() + "    ·    " + model.effort(), 96, 380, 720, 19, 1, INK);
        c.g.setColor(new Color(0xEEE3CB));
        c.g.fillRoundRect(96, 402, 730, 70, 14, 14);
        c.text(Advisor.CHECK_INPUT, 117, 446, 22, INK);
        if (!submitted) {
            c.text("仅发送这道例题，不附论文、研究规范或聊天记录。", 96, 516, 20, INK);
            c.text("确认后调用一次 Responses，可能消耗 ChatGPT 方案用量或额度。", 96, 555, 19, MUTED);
            c.button("account_test_send", "确认发送一次", 96, 613, 352, 54, true, true);
        } else if (pending()) {
            c.text("不会自动重试。停止等待后，已发送的请求仍可能计入用量。", 96, 516, 20, MUTED);
            if (!stopped) c.button("account_test_stop", "停止等待", 474, 613, 352, 54, false, true);
            return;
        } else {
            c.lines(detail(), 96, 505, 720, 20, 2, INK);
            // Keep both actions clear of the previous send and stop buttons on a double click.
            c.button("account_usage", "管理用量", 96, 551, 352, 54, false, true);
            c.text("仅检查 Responses 连接。实际用量以官方记录为准。", 96, 655, 18, MUTED);
        }
        c.button("account_test_back", "返回设置", 474, submitted ? 551 : 613, 352, 54, submitted, true);
    }
}
