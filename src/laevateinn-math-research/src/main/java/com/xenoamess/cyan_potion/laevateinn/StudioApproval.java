package com.xenoamess.cyan_potion.laevateinn;

import java.util.function.Consumer;

/** Desktop-only confirmation of a fixed payload. The callback may itself open a new approval. */
final class StudioApproval implements ResearchSession.Prompt {
    static String researchLimits(int firstStep) {
        return researchLimits(firstStep, false);
    }

    static String researchLimits(int firstStep, boolean unlimited) {
        String rounds = unlimited ? """
                每步轮次不限。博士会带上进度继续修订和核验，直至通过。每次请求都可能消耗订阅用量。
                第 5、6 步修稿后，必要时自动回第 4 步补验，通过后返回原步骤。
                """ : firstStep == 7 ? "第 7 步达到本组轮次上限会停下。\n" : """
                本次委托中，第 4、6 步未通过且可修复时，本组轮次用尽后自动续组，直至通过。
                第 5 步已保存独立审稿表，还需同版复审或处理意见时，也会自动续组。
                独审已完成网页操作但缺少检索或来源时，自动续组重新检索，仍消耗本篇额度。
                第 5、6 步正式改稿后，必要时自动回第 4 步补验，通过后返回原步骤。若本轮用完组内次数，也会为补验续组。
                其他步骤达到本组轮次上限会停下。续组不增加预算，也不扩大授权范围。
                """;
        return rounds + """
                预算不足、权限变化、撞题、遇到无法继续的阻碍或你暂停时会停下。
                暂停后恢复或重启游戏须再次授权。""";
    }

    private final Consumer<Runnable> onGameThread;
    private ResearchSession.Prompt input;
    private StudioApprovalPanel panel;
    private Runnable submit;

    StudioApproval(Consumer<Runnable> onGameThread) {
        this.onGameThread = onGameThread;
    }

    void bind(ResearchSession.Prompt editor) { input = editor; }

    @Override public void request(String title, String initial, Consumer<String> accept) {
        input.request(title, initial, accept);
    }

    @Override public void proof(String title, String initial, Consumer<String> accept) {
        input.proof(title, initial, accept);
    }

    @Override public void review(String heading, String title, String payload, boolean rebind, Consumer<String> accept) {
        if (showing()) throw new IllegalStateException();
        panel = new StudioApprovalPanel(heading, title, payload, rebind);
        submit = () -> accept.accept(payload);
    }

    boolean showing() { return panel != null; }

    void paint(StudioCanvas c) { panel.paint(c, onGameThread); }

    void clear() {
        if (panel != null) panel.cancel();
        panel = null;
        submit = null;
    }

    void press(ResearchSession room, String id) {
        if (!showing()) throw new IllegalStateException();
        switch (id) {
            case "approval_back" -> panel.turn(-1);
            case "approval_next" -> panel.turn(1);
            case "approval_cancel" -> {
                clear();
                room.message = "已取消本次授权，未发送。";
            }
            case "approval_confirm" -> {
                if (!panel.presented()) return;
                Runnable confirmed = submit;
                clear();
                confirmed.run();
            }
            default -> throw new IllegalStateException();
        }
    }
}
